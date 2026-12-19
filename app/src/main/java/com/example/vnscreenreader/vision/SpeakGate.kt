package com.example.vnscreenreader.vision

import java.util.Locale

/**
 * Cổng chống đọc lặp khi camera quét liên tục: văn bản chỉ được nói khi (1) đủ dài, (2) xuất hiện ổn định qua [stableFrames]
 * khung liên tiếp (tránh đọc kết quả nhấp nháy), (3) khác đủ nhiều so với câu vừa nói, (4) đã qua [cooldownMs] từ lần nói trước.
 * "Giống nhau" tính bằng hệ số Dice trên cặp ký tự liền nhau (O(n)), nên vài chữ nhận sai giữa các khung không làm đọc lại cả trang.
 * Thread-safe (bộ phân tích chạy trên luồng riêng, nút "đọc lại" chạy trên luồng chính).
 */
class SpeakGate(
    private val minChars: Int = 4,
    private val stableFrames: Int = 2,
    private val cooldownMs: Long = 2_500,
    private val sameThreshold: Double = 0.8,
) {
    private var candidateNorm = ""
    private var candidateRaw = ""
    private var candidateCount = 0
    private var spokenNorm = ""
    private var spokenAt: Long? = null

    /** Câu đã nói gần nhất (cho nút "đọc lại"). */
    @get:Synchronized
    var lastSpoken: String? = null
        private set

    /** @return văn bản cần nói bây giờ, hoặc null nếu chưa nên nói. */
    @Synchronized
    fun offer(text: String, nowMs: Long): String? {
        val raw = text.trim()
        val norm = normalize(raw)
        if (norm.length < minChars) {
            candidateNorm = ""
            candidateRaw = ""
            candidateCount = 0
            return null
        }
        if (candidateNorm.isNotEmpty() && similarity(norm, candidateNorm) >= sameThreshold) {
            candidateCount++
            if (raw.length > candidateRaw.length) {
                candidateRaw = raw
                candidateNorm = norm
            }
        } else {
            candidateNorm = norm
            candidateRaw = raw
            candidateCount = 1
        }
        if (candidateCount < stableFrames) return null
        if (spokenNorm.isNotEmpty() && similarity(candidateNorm, spokenNorm) >= sameThreshold) return null
        val since = spokenAt?.let { nowMs - it } ?: Long.MAX_VALUE
        if (since < cooldownMs) return null
        spokenNorm = candidateNorm
        spokenAt = nowMs
        lastSpoken = candidateRaw
        candidateNorm = ""
        candidateRaw = ""
        candidateCount = 0
        return lastSpoken
    }

    /** Quên mọi thứ (đổi chế độ, mở lại camera). */
    @Synchronized
    fun reset() {
        candidateNorm = ""
        candidateRaw = ""
        candidateCount = 0
        spokenNorm = ""
        spokenAt = null
        lastSpoken = null
    }

    companion object {
        private const val MAX_NORMALIZED = 4_000

        /** Chữ thường, chỉ giữ chữ/số, gộp khoảng trắng; cắt ở [MAX_NORMALIZED] ký tự để chặn chi phí với văn bản quá dài. */
        fun normalize(text: String): String {
            val sb = StringBuilder(minOf(text.length, MAX_NORMALIZED))
            var pendingSpace = false
            for (ch in text.lowercase(Locale.ROOT)) {
                if (sb.length >= MAX_NORMALIZED) break
                if (Character.isLetterOrDigit(ch)) {
                    if (pendingSpace && sb.isNotEmpty()) sb.append(' ')
                    pendingSpace = false
                    sb.append(ch)
                } else {
                    pendingSpace = true
                }
            }
            return sb.toString()
        }

        /** Hệ số Dice trên các cặp ký tự liền nhau, 0..1. Chuỗi ngắn hơn 2 ký tự chỉ so bằng nhau. */
        fun similarity(a: String, b: String): Double {
            if (a == b) return 1.0
            if (a.length < 2 || b.length < 2) return 0.0
            val counts = HashMap<Int, Int>(a.length)
            for (i in 0 until a.length - 1) {
                val key = a[i].code shl 16 or a[i + 1].code
                counts[key] = (counts[key] ?: 0) + 1
            }
            var shared = 0
            for (i in 0 until b.length - 1) {
                val key = b[i].code shl 16 or b[i + 1].code
                val left = counts[key] ?: 0
                if (left > 0) {
                    counts[key] = left - 1
                    shared++
                }
            }
            return 2.0 * shared / ((a.length - 1) + (b.length - 1))
        }
    }
}

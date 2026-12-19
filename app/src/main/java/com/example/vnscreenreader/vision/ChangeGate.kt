package com.example.vnscreenreader.vision

/**
 * Cổng chống đọc lặp cho chế độ vật thể và màu: câu mô tả khung hình chỉ được nói khi (1) không rỗng, (2) giữ NGUYÊN VĂN qua [stableFrames]
 * khung liên tiếp (tránh đọc kết quả nhấp nháy), (3) khác câu vừa nói, (4) đã qua [cooldownMs]. Khác [SpeakGate] (so gần đúng cho văn bản
 * dài do OCR nhận sai lẻ tẻ), câu ở đây ngắn và do chương trình ghép nên so bằng đúng từng ký tự là chính xác nhất.
 *
 * Nếu suốt [quietResetMs] không nhận ra gì (người dùng quay máy đi chỗ khác) thì quên câu đã nói, để quay lại đúng vật cũ vẫn được đọc lại.
 * Thread-safe (bộ phân tích chạy luồng riêng, nút "đọc lại" ở luồng chính).
 */
class ChangeGate(
    private val stableFrames: Int = 2,
    private val cooldownMs: Long = 2_000,
    private val quietResetMs: Long = 4_000,
) {
    private var candidate = ""
    private var candidateCount = 0
    private var spoken = ""
    private var spokenAt: Long? = null
    private var emptySince: Long? = null

    /** Câu đã nói gần nhất. */
    @get:Synchronized
    var lastSpoken: String? = null
        private set

    /** @return câu cần nói bây giờ, hoặc null nếu chưa nên nói. */
    @Synchronized
    fun offer(text: String, nowMs: Long): String? {
        val s = text.trim()
        if (s.isEmpty()) {
            candidate = ""
            candidateCount = 0
            val since = emptySince ?: nowMs.also { emptySince = it }
            if (nowMs - since >= quietResetMs) spoken = ""
            return null
        }
        emptySince = null
        if (s == candidate) candidateCount++ else {
            candidate = s
            candidateCount = 1
        }
        if (candidateCount < stableFrames) return null
        if (s == spoken) return null
        val sinceSpoken = spokenAt?.let { nowMs - it } ?: Long.MAX_VALUE
        if (sinceSpoken < cooldownMs) return null
        spoken = s
        spokenAt = nowMs
        lastSpoken = s
        candidate = ""
        candidateCount = 0
        return s
    }

    /** Quên mọi thứ (đổi chế độ, mở lại camera). */
    @Synchronized
    fun reset() {
        candidate = ""
        candidateCount = 0
        spoken = ""
        spokenAt = null
        emptySince = null
        lastSpoken = null
    }
}

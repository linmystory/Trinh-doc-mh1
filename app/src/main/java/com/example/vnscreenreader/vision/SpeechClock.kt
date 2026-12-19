package com.example.vnscreenreader.vision

import kotlin.math.max

/**
 * Ước lượng giọng đọc còn đang nói hay không, để lời nhắc căn khung không chen vào lúc đang đọc kết quả. Dịch vụ đọc chỉ nhận lệnh nói
 * (không báo lại khi nói xong) nên phải ước lượng thời lượng theo số ký tự ([msPerChar], mặc định ~15 ký tự mỗi giây, hơi chậm hơn giọng thật
 * để nghiêng về phía "đang nói": chậm nhắc một chút còn hơn nói đè). Không thread-safe: chỉ dùng ở luồng chính.
 */
class SpeechClock(private val msPerChar: Long = 65, private val baseMs: Long = 300, private val maxMs: Long = 30_000) {
    private var busyUntilMs = 0L

    /** Ghi nhận một câu vừa được gửi đi nói. [interrupt] = thay câu đang nói; ngược lại xếp hàng sau câu đang nói. */
    fun spoke(text: String, interrupt: Boolean, nowMs: Long) {
        if (text.isBlank()) return
        val duration = (baseMs + text.length * msPerChar).coerceAtMost(maxMs)
        val start = if (interrupt) nowMs else max(nowMs, busyUntilMs)
        busyUntilMs = start + duration
    }

    fun isBusy(nowMs: Long): Boolean = nowMs < busyUntilMs

    fun reset() {
        busyUntilMs = 0L
    }
}

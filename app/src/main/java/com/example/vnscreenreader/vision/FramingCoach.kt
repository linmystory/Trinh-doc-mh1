package com.example.vnscreenreader.vision

import com.example.vnscreenreader.core.S
import com.example.vnscreenreader.core.t
import kotlin.math.max
import kotlin.math.min

/** Hộp theo điểm ảnh (không dùng `android.graphics.Rect` để kiểm thử được bằng JVM). */
data class PixelBox(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val area: Long get() = max(0, right - left).toLong() * max(0, bottom - top)
}

/** Một lời nhắc căn khung; [key] là null cho [NONE] (không nói gì). */
enum class FramingHint(val key: S?) {
    NONE(null),
    TOO_DARK(S.CAM_HINT_DARK), TOO_BRIGHT(S.CAM_HINT_BRIGHT), BLURRY(S.CAM_HINT_BLUR),
    MOVE_LEFT(S.CAM_HINT_LEFT), MOVE_RIGHT(S.CAM_HINT_RIGHT), MOVE_UP(S.CAM_HINT_UP), MOVE_DOWN(S.CAM_HINT_DOWN),
    CLOSER(S.CAM_HINT_CLOSER), BACK(S.CAM_HINT_BACK);

    val phrase: String? get() = key?.let { t(it) }
}

/**
 * Huấn luyện căn khung khi đọc chữ (ý tưởng "hướng dẫn bằng giọng nói" như Guided Vision, làm bằng toán đơn giản, chạy trên máy).
 * Quy tắc cố ý đơn giản và có thể đoán trước: ánh sáng trước, rồi chữ bị cắt ở mép khung (phần thiếu nằm về phía mép đó nên
 * dịch máy về phía ấy), rồi mờ, rồi chữ quá nhỏ. Không có chữ thì im lặng (không biết có chữ hay không nên không bảo "lại gần").
 */
object FramingCoach {
    /** Tổng diện tích chữ dưới ngưỡng này (so với khung) thì bảo lại gần. */
    const val SMALL_TEXT_SHARE = 0.04

    fun forText(boxes: List<PixelBox>, width: Int, height: Int, quality: FrameQuality.Verdict): FramingHint {
        when (quality) {
            FrameQuality.Verdict.TOO_DARK -> return FramingHint.TOO_DARK
            FrameQuality.Verdict.TOO_BRIGHT -> return FramingHint.TOO_BRIGHT
            else -> Unit
        }
        if (boxes.isEmpty() || width <= 0 || height <= 0) {
            return if (quality == FrameQuality.Verdict.BLURRY) FramingHint.BLURRY else FramingHint.NONE
        }
        val margin = max(2, (min(width, height) * 0.02f).toInt())
        val left = boxes.any { it.left <= margin }
        val right = boxes.any { it.right >= width - margin }
        val top = boxes.any { it.top <= margin }
        val bottom = boxes.any { it.bottom >= height - margin }
        when {
            left && right -> return FramingHint.BACK
            left -> return FramingHint.MOVE_LEFT
            right -> return FramingHint.MOVE_RIGHT
            top && bottom -> return FramingHint.BACK
            top -> return FramingHint.MOVE_UP
            bottom -> return FramingHint.MOVE_DOWN
        }
        if (quality == FrameQuality.Verdict.BLURRY) return FramingHint.BLURRY
        val share = boxes.sumOf { it.area }.toDouble() / (width.toLong() * height)
        return if (share < SMALL_TEXT_SHARE) FramingHint.CLOSER else FramingHint.NONE
    }
}

/**
 * Không nói lời nhắc dồn dập: một lời nhắc chỉ được nói khi thấy liên tiếp [stableFrames] khung, rồi chỉ nhắc lại sau [repeatMs]
 * (hoặc [changeMs] nếu là lời nhắc khác). Thread-safe.
 */
class HintGate(
    private val stableFrames: Int = 3,
    private val repeatMs: Long = 8_000,
    private val changeMs: Long = 2_500,
) {
    private var current = FramingHint.NONE
    private var count = 0
    private var lastHint = FramingHint.NONE
    private var lastAt: Long? = null

    @Synchronized
    fun offer(hint: FramingHint, nowMs: Long): FramingHint? {
        if (hint == FramingHint.NONE) {
            current = FramingHint.NONE
            count = 0
            return null
        }
        if (hint == current) count++ else {
            current = hint
            count = 1
        }
        if (count < stableFrames) return null
        val since = lastAt?.let { nowMs - it } ?: Long.MAX_VALUE
        val wait = if (hint == lastHint) repeatMs else changeMs
        if (since < wait) return null
        lastHint = hint
        lastAt = nowMs
        return hint
    }

    @Synchronized
    fun reset() {
        current = FramingHint.NONE
        count = 0
        lastHint = FramingHint.NONE
        lastAt = null
    }
}

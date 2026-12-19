package com.example.vnscreenreader.core

/**
 * Cách xử lý nhạc/video đang phát khi trình đọc nói. Mặc định [OFF]: không đụng tới âm thanh của ứng dụng khác (hành vi cũ).
 * [prefValue] là số lưu trong cài đặt/bản sao lưu; giá trị lạ đọc thành [OFF].
 */
enum class DuckMode(val prefValue: Int) {
    /** Không làm gì. */
    OFF(0),

    /** Giảm nhỏ âm lượng ứng dụng khác lúc đọc (tiêu điểm âm thanh "tạm thời, cho phép giảm âm"). */
    DUCK(1),

    /** Tạm dừng ứng dụng khác lúc đọc rồi cho chạy tiếp (tiêu điểm âm thanh "tạm thời"). */
    PAUSE(2),
    ;

    companion object {
        fun fromPref(value: Int): DuckMode = entries.firstOrNull { it.prefValue == value } ?: OFF
    }
}

/**
 * Máy trạng thái xin/trả tiêu điểm âm thanh quanh lời đọc. Thuần hàm trên đồng hồ do người gọi truyền vào, nên kiểm thử JVM được; lớp Android
 * mỏng ([SpeechFocus]) chỉ thực hiện các [Step].
 *
 * - Có lời đọc ([onSpeak]) mà chưa giữ tiêu điểm: xin đúng kiểu của [mode].
 * - Cứ vài trăm mili giây ([onTick]) hỏi "còn đang đọc không": im liền [quietMs] thì trả tiêu điểm, để câu đọc kế tiếp (thường tới ngay sau)
 *   không làm nhạc nền lên xuống liên tục.
 * - Đổi [mode] khi đang giữ: tắt thì trả ngay; đổi kiểu thì xin lại theo kiểu mới.
 * - Chốt chặn: giữ quá [maxHoldMs] thì trả (phòng "đang đọc" kẹt mãi làm nhạc nền nhỏ vĩnh viễn); lời đọc kế tiếp sẽ xin lại.
 *
 * Không thread-safe: chỉ dùng trên một luồng.
 */
class DuckPolicy(
    private val quietMs: Long = QUIET_MS,
    private val maxHoldMs: Long = MAX_HOLD_MS,
) {
    sealed interface Step {
        data object None : Step

        /** Xin (hoặc xin lại kiểu khác) tiêu điểm âm thanh. */
        data class Acquire(val mode: DuckMode) : Step

        /** Trả tiêu điểm âm thanh. */
        data object Release : Step
    }

    var mode: DuckMode = DuckMode.OFF
        private set

    private var held: DuckMode? = null
    private var heldSinceMs = 0L
    private var quietSinceMs = NOT_QUIET

    val isHeld: Boolean get() = held != null

    fun setMode(newMode: DuckMode, nowMs: Long): Step {
        if (newMode == mode) return Step.None
        mode = newMode
        if (held == null) return Step.None
        return if (newMode == DuckMode.OFF) release() else acquire(newMode, nowMs)
    }

    fun onSpeak(nowMs: Long): Step {
        if (mode == DuckMode.OFF) return Step.None
        quietSinceMs = NOT_QUIET
        return if (held == mode) Step.None else acquire(mode, nowMs)
    }

    /** [speaking]: giọng đọc còn câu đang phát hoặc đang chờ. */
    fun onTick(speaking: Boolean, nowMs: Long): Step {
        if (held == null) return Step.None
        if (nowMs - heldSinceMs >= maxHoldMs) return release()
        if (speaking) {
            quietSinceMs = NOT_QUIET
            return Step.None
        }
        if (quietSinceMs == NOT_QUIET) {
            quietSinceMs = nowMs
            return Step.None
        }
        return if (nowMs - quietSinceMs >= quietMs) release() else Step.None
    }

    /** Dịch vụ dừng: trả tiêu điểm nếu còn giữ. */
    fun onShutdown(): Step = if (held != null) release() else Step.None

    private fun acquire(kind: DuckMode, nowMs: Long): Step {
        held = kind
        heldSinceMs = nowMs
        quietSinceMs = NOT_QUIET
        return Step.Acquire(kind)
    }

    private fun release(): Step {
        held = null
        quietSinceMs = NOT_QUIET
        return Step.Release
    }

    companion object {
        /** Im liền bấy nhiêu thì trả tiêu điểm. */
        const val QUIET_MS = 600L

        /** Chu kỳ hỏi "còn đọc không" khi đang giữ. */
        const val TICK_MS = 200L

        /** Giữ tối đa bấy nhiêu (30 phút). */
        const val MAX_HOLD_MS = 30L * 60_000L
        private const val NOT_QUIET = -1L
    }
}

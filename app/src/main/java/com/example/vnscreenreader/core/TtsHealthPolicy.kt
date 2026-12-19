package com.example.vnscreenreader.core

/**
 * Quyết định "engine TTS có đang khỏe không" từ các số đo (thuần hàm, kiểm thử bằng JVM). [VoiceEngine] đo rồi làm theo kết luận.
 *
 * Ba kiểu hỏng không có mã lỗi nào mà trước đây làm giọng đọc câm cho tới khi khởi động lại máy:
 *  1. Luồng TTS kẹt trong một lời gọi binder (engine treo/đang cập nhật) khi engine ĐÃ sẵn sàng → [Action.WORKER_STUCK].
 *  2. Engine không bao giờ báo khởi tạo xong (hoặc lệnh cấu hình kẹt lúc khởi tạo) → [Action.INIT_TIMEOUT].
 *  3. Engine nhận lệnh đọc nhưng không bắt đầu/không kết thúc → [Action.START_STALLED] / [Action.PLAY_OVERRUN] (xem [TtsStallDetector]).
 */
object TtsHealthPolicy {
    /** Nhịp kiểm tra khi có việc cần canh (chỉ chạy lúc có việc, rảnh thì dừng hẳn). */
    const val TICK_MS = 2_000L

    /**
     * Luồng TTS kẹt trong MỘT lệnh lâu hơn mức này khi engine ĐÃ sẵn sàng là bất thường: engine khỏe trả lời trong vài mili giây. Lúc vừa khởi động máy lệnh có thể chậm
     * hàng chục giây (từng đo được gần 14 giây) mà engine vẫn bình thường; giai đoạn đó chưa sẵn sàng nên chỉ bị hạn khởi tạo ([initTimeoutMs]) chi phối, không dùng mức này.
     */
    const val WORKER_STUCK_MS = 8_000L

    private const val INIT_TIMEOUT_BASE_MS = 20_000L
    private const val INIT_TIMEOUT_STEP_MS = 10_000L
    private const val INIT_TIMEOUT_MAX_MS = 60_000L

    enum class Action { NONE, WORKER_STUCK, INIT_TIMEOUT, START_STALLED, PLAY_OVERRUN }

    /**
     * Hạn chờ engine khởi tạo xong: 20 giây, mỗi lần hỏng liên tiếp cộng thêm 10 giây, tối đa 60 giây. Engine thật sự chậm (máy vừa khởi động) vẫn có thời gian ở lần
     * thử sau, còn engine treo hẳn thì bị bỏ để thử lại hoặc rơi về engine mặc định.
     */
    fun initTimeoutMs(failures: Int): Long =
        (INIT_TIMEOUT_BASE_MS + INIT_TIMEOUT_STEP_MS * failures.coerceAtLeast(0)).coerceAtMost(INIT_TIMEOUT_MAX_MS)

    /**
     * @param workerBusyMs lệnh hiện tại của luồng TTS đã chạy bao lâu (0 = rảnh)
     * @param ready engine đã khởi tạo xong
     * @param connectingForMs từ lúc bắt đầu nối engine hiện tại đến giờ (chỉ có nghĩa khi chưa [ready])
     * @param failures số lần khởi tạo hỏng liên tiếp trước đó
     * @param stall kết luận của [TtsStallDetector]
     */
    fun assess(
        workerBusyMs: Long,
        ready: Boolean,
        connectingForMs: Long,
        failures: Int,
        stall: TtsStallDetector.Verdict,
    ): Action {
        // Chưa sẵn sàng: lệnh chậm là chuyện thường lúc vừa khởi động máy, chỉ hạn khởi tạo mới tính (nó cũng bao cả luồng kẹt trong lúc khởi tạo).
        if (!ready) return if (connectingForMs >= initTimeoutMs(failures)) Action.INIT_TIMEOUT else Action.NONE
        if (workerBusyMs >= WORKER_STUCK_MS) return Action.WORKER_STUCK
        return when (stall) {
            TtsStallDetector.Verdict.HEALTHY -> Action.NONE
            TtsStallDetector.Verdict.START_STALLED -> Action.START_STALLED
            TtsStallDetector.Verdict.PLAY_OVERRUN -> Action.PLAY_OVERRUN
        }
    }

    /**
     * Còn cần canh tiếp không? Rảnh hoàn toàn (đã sẵn sàng, không đoạn nào chờ, luồng rảnh và không lệnh xếp hàng) thì dừng nhịp để không tốn gì lúc nghỉ;
     * bất kỳ việc mới nào (speak, stop, nối lại) sẽ bật nhịp lại.
     */
    fun keepWatching(ready: Boolean, outstanding: Int, workerBusyMs: Long, workerQueued: Int): Boolean =
        !ready || outstanding > 0 || workerBusyMs > 0 || workerQueued > 0
}

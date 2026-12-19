package com.example.vnscreenreader.core

/**
 * Theo dõi những gì engine TTS "được cho là đang làm" để biết khi nó TREO: nhận lệnh đọc (speak trả về thành công) nhưng không bao giờ bắt đầu, hoặc bắt
 * đầu rồi im luôn mà không báo xong. Tình huống này không có mã lỗi nào cả (lời gọi vẫn "thành công"), nên trước đây giọng đọc câm cho tới khi khởi động lại máy.
 *
 * Mỗi đoạn đọc (utterance) đi qua [issued] → [started] → [ended]. Thời gian do nơi gọi truyền vào ([now], mili giây, đơn điệu) nên kiểm thử được bằng JVM.
 *
 * Quy tắc ([verdict]):
 *  - Không có đoạn nào đang chờ: [Verdict.HEALTHY].
 *  - Có đoạn đã bắt đầu nhưng chưa xong quá [playBaseMs] + thời lượng dự kiến của nó: [Verdict.PLAY_OVERRUN] (engine chết giữa chừng mà không báo).
 *  - Không đoạn nào đang đọc, đoạn đầu hàng chờ quá hạn mà chưa bắt đầu: [Verdict.START_STALLED]. Hạn tính từ lúc muộn hơn của (đoạn được xếp,
 *    sự kiện engine gần nhất) nên đoạn xếp SAU một đoạn dài không bị tính oan. Lần đọc đầu tiên sau khi nối engine được hạn dài hơn (engine nạp giọng).
 *  - Mỗi lần phục hồi vì treo ([noteStallRecovery]) làm hạn dãn gấp đôi (tối đa [MAX_BACKOFF_STEPS] lần) cho tới khi engine có phản hồi: engine chậm thật
 *    (qua mạng, máy yếu) không bị đập đi dựng lại mãi, còn engine chết hẳn vẫn bị phát hiện, chỉ chậm hơn.
 *
 * An toàn đa luồng (callback của TTS đến từ luồng binder, nơi canh chạy trên luồng chính).
 */
class TtsStallDetector(
    private val startDeadlineMs: Long = DEFAULT_START_DEADLINE_MS,
    private val coldStartDeadlineMs: Long = DEFAULT_COLD_START_DEADLINE_MS,
    private val playBaseMs: Long = DEFAULT_PLAY_BASE_MS,
) {
    enum class Verdict { HEALTHY, START_STALLED, PLAY_OVERRUN }

    private class Item(val issuedAt: Long, val expectedMs: Long) {
        var startedAt: Long = NOT_STARTED
    }

    private val lock = Any()
    private val items = LinkedHashMap<String, Item>() // theo thứ tự xếp: phần tử đầu là đoạn engine phải đọc trước
    private var lastEventAt = 0L
    private var playedSinceReset = false
    private var stalledRecoveries = 0

    /** Đã xếp đoạn [id] cho engine; [expectedMs] là thời lượng đọc dự kiến (chưa kể [playBaseMs]). */
    fun issued(id: String, expectedMs: Long, now: Long) {
        synchronized(lock) { items[id] = Item(now, expectedMs.coerceAtLeast(0L)) }
    }

    /**
     * Engine báo đã BẮT ĐẦU đọc đoạn [id]. @return số mili giây từ lúc xếp đến lúc bắt đầu (để ghi nhật ký độ trễ), hoặc -1 nếu không biết đoạn này (đã hủy).
     */
    fun started(id: String, now: Long): Long = synchronized(lock) {
        val item = items[id] ?: return -1L
        if (item.startedAt == NOT_STARTED) item.startedAt = now
        engineAnswered(now)
        (now - item.issuedAt).coerceAtLeast(0L)
    }

    /** Đoạn [id] kết thúc (xong, lỗi hoặc bị dừng). Đoạn không biết (đã hủy) thì bỏ qua. */
    fun ended(id: String, now: Long) {
        synchronized(lock) {
            if (items.remove(id) != null) engineAnswered(now)
        }
    }

    /** Mọi đoạn đang chờ bị hủy do ngắt/dừng (không phải lỗi engine). Engine vẫn được coi là sống nên không đổi hạn. */
    fun clear(now: Long) {
        synchronized(lock) {
            items.clear()
            lastEventAt = now
        }
    }

    /** Nối engine mới: bỏ mọi đoạn cũ, lần đọc đầu sau đó được hạn dài (engine nạp giọng). Mức dãn hạn do treo được giữ qua lần nối lại. */
    fun reset(now: Long) {
        synchronized(lock) {
            items.clear()
            lastEventAt = now
            playedSinceReset = false
        }
    }

    /** Ghi nhận một lần phục hồi vì treo: hạn của lần kiểm tra sau dãn gấp đôi (xem lớp). */
    fun noteStallRecovery() {
        synchronized(lock) { if (stalledRecoveries < MAX_BACKOFF_STEPS) stalledRecoveries++ }
    }

    /** Số đoạn đang chờ (chưa kết thúc). */
    fun outstanding(): Int = synchronized(lock) { items.size }

    fun verdict(now: Long): Verdict = synchronized(lock) {
        if (items.isEmpty()) return Verdict.HEALTHY
        val factor = 1L shl stalledRecoveries
        val playing = items.values.firstOrNull { it.startedAt != NOT_STARTED }
        if (playing != null) {
            val limit = (playBaseMs + playing.expectedMs) * factor
            return if (now - playing.startedAt > limit) Verdict.PLAY_OVERRUN else Verdict.HEALTHY
        }
        val head = items.values.first()
        val waitingSince = maxOf(head.issuedAt, lastEventAt)
        val deadline = (if (playedSinceReset) startDeadlineMs else coldStartDeadlineMs) * factor
        if (now - waitingSince > deadline) Verdict.START_STALLED else Verdict.HEALTHY
    }

    /** Một dòng mô tả trạng thái cho nhật ký chẩn đoán (chỉ số, không có nội dung đọc). */
    fun describe(now: Long): String = synchronized(lock) {
        val playing = items.values.firstOrNull { it.startedAt != NOT_STARTED }
        val head = items.values.firstOrNull()
        "outstanding=${items.size} playing=${playing != null} " +
            "waitedMs=${if (head == null) 0L else (now - maxOf(head.issuedAt, lastEventAt)).coerceAtLeast(0L)} " +
            "playedMs=${if (playing == null) 0L else (now - playing.startedAt).coerceAtLeast(0L)} " +
            "cold=${!playedSinceReset} backoff=$stalledRecoveries"
    }

    /** Engine vừa có phản hồi (bắt đầu/kết thúc một đoạn): nó sống, nên hạn trở về mức gốc. Gọi khi đang giữ [lock]. */
    private fun engineAnswered(now: Long) {
        lastEventAt = now
        playedSinceReset = true
        stalledRecoveries = 0
    }

    companion object {
        /** Hạn chờ một đoạn BẮT ĐẦU đọc khi engine đã đọc được ít nhất một lần kể từ lúc nối. */
        const val DEFAULT_START_DEADLINE_MS = 12_000L

        /** Hạn cho lần đọc đầu tiên sau khi nối engine (nạp giọng/khởi động tiến trình engine có thể chậm). */
        const val DEFAULT_COLD_START_DEADLINE_MS = 20_000L

        /** Phần cộng thêm cho hạn đọc xong một đoạn (ngoài thời lượng dự kiến theo số ký tự). */
        const val DEFAULT_PLAY_BASE_MS = 20_000L

        /** Thời lượng đọc dự kiến cho MỖI ký tự: rộng hơn nhiều so với tốc độ thật (khoảng 70 mili giây/ký tự ở tốc độ thường) để tốc độ chậm không bị tính oan. */
        const val PLAY_PER_CHAR_MS = 300L

        /** Số lần dãn hạn tối đa (hạn tối đa = gốc × 2^MAX_BACKOFF_STEPS). */
        const val MAX_BACKOFF_STEPS = 2

        private const val NOT_STARTED = Long.MIN_VALUE
    }
}

package com.example.vnscreenreader.core

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Cầu nối giữa bộ điều hướng tiêu điểm và dịch vụ dịch. Mọi hàm đều KHÔNG chặn lâu; việc chờ bản dịch do [TranslatedFocusSpeaker] điều khiển.
 */
interface FocusTranslator {
    /** Dịch tự động đang bật. */
    val active: Boolean

    val readMode: TranslationReadMode

    /** Sau chừng này mili giây mà bản dịch chưa xong thì nói "Đang dịch" (bản dịch vẫn được đọc khi xong). */
    val waitMs: Long

    /** Xin dịch nhãn của phần tử vừa chọn; null nếu không áp dụng. Không chặn. */
    fun request(label: String): TranslationTicket?

    /** Báo người dùng một tình trạng "chưa dịch được" đáng nghe (gói ngôn ngữ đang tải...). Tự giới hạn để không lặp lại. Không chặn. */
    fun reportUnavailable(result: TranslationResult.Unavailable)

    /** Cử chỉ mới: bỏ các việc dịch thủ công/cả màn hình đang chờ. Gọi từ luồng bất kỳ (luồng chính khi bắt đầu cử chỉ). */
    fun cancelPending()

    /** Hẹn chạy [task] một lần sau [delayMs] mili giây trên luồng nền bất kỳ; trả về hàm hủy (gọi nhiều lần cũng được, không làm gì nếu đã chạy). */
    fun schedule(delayMs: Long, task: () -> Unit): () -> Unit
}

/** Một phần tử trên màn hình: [label] là chữ có thể dịch (null = không dịch), [render] dựng câu đọc từ một nhãn (null = nhãn gốc). */
class ScreenPart(val label: String?, val render: (String?) -> String)

/**
 * Quyết định ĐỌC GÌ, KHI NÀO lúc tiêu điểm vừa chuyển tới một phần tử, khi dịch tự động có thể đang bật. Thuần Kotlin; [FocusNavigator] chỉ nối dây.
 *
 * Nguyên tắc: KHÔNG BAO GIỜ chặn luồng xử lý và không giữ người dùng chờ vô ích (lướt ngón tay qua nhiều phần tử liên tiếp sinh ra nhiều lần gọi, mỗi lần chờ
 * một chút sẽ dồn thành độ trễ lớn).
 * - Không dịch / không áp dụng: đọc đúng như cũ.
 * - Chỉ đọc bản dịch: bản trong bộ nhớ đệm có ngay thì đọc ngay. Chưa có thì ngắt lời cũ, hẹn giờ [FocusTranslator.waitMs] để nói "Đang dịch" nếu vẫn chưa xong,
 *   và đọc bản dịch khi xong. Dịch lỗi/chưa dùng được thì đọc bản gốc (không bao giờ im lặng).
 * - Đọc bản gốc rồi bản dịch: đọc bản gốc ngay, bản dịch nối thêm khi xong.
 * - Cử chỉ mới / phần tử mới: [cancel] (hoặc lần [speakFocus] kế) làm mọi thứ đang chờ ở đây mất hiệu lực: bản dịch đến muộn bị bỏ, hẹn giờ bị hủy.
 *
 * [speakFocus] gọi trên luồng xử lý; [cancel] gọi được từ luồng bất kỳ (luồng chính khi bắt đầu cử chỉ).
 */
class TranslatedFocusSpeaker(
    private val translator: () -> FocusTranslator?,
    private val speak: (String, Boolean) -> Unit,
    /** Chạy một việc trên luồng xử lý (callback của bản dịch và của hẹn giờ đến từ luồng nền). */
    private val post: (() -> Unit) -> Unit,
    private val workingCue: () -> String,
    /** Ngắt lời đang đọc (gọi khi phần tử mới cần bản dịch chưa có: lời cũ đã lỗi thời). */
    private val silence: () -> Unit = {},
) {
    private val generation = AtomicInteger()
    private val live = AtomicReference<TranslationTicket?>()
    private val cancelCue = AtomicReference<(() -> Unit)?>()

    /** Hủy mọi việc đang chờ: bản dịch đến muộn sẽ bị bỏ, hẹn giờ "Đang dịch" bị hủy. */
    fun cancel() {
        generation.incrementAndGet()
        live.getAndSet(null)?.cancel()
        cancelCue.getAndSet(null)?.invoke()
    }

    /**
     * @param label nhãn gốc có thể dịch; null = không dịch phần tử này.
     * @param render dựng câu đọc từ nhãn đã dịch; đối số null = dùng nhãn gốc.
     */
    fun speakFocus(label: String?, interrupt: Boolean, render: (String?) -> String) {
        val myGeneration = generation.incrementAndGet()
        live.getAndSet(null)?.cancel()
        cancelCue.getAndSet(null)?.invoke()
        val tr = translator()?.takeIf { it.active }
        val ticket = if (tr != null && label != null) tr.request(label) else null
        if (tr == null || label == null || ticket == null) {
            speak(render(null), interrupt)
            return
        }
        live.set(ticket)
        val original = render(null)

        if (tr.readMode == TranslationReadMode.ORIGINAL_THEN_TRANSLATION) {
            speak(original, interrupt)
            ticket.onDone { r -> post { if (generation.get() == myGeneration) speakTranslationAfterOriginal(tr, label, r) } }
            return
        }

        val ready = ticket.peek()
        if (ready != null) {
            speakOutcome(tr, ready, render, original, interrupt)
            return
        }

        // Chưa có bản dịch: lời cũ đã lỗi thời nên ngắt ngay; sau waitMs mà vẫn chưa xong thì báo "Đang dịch".
        if (interrupt) silence()
        val cueSpoken = AtomicBoolean(false)
        val cancel = tr.schedule(tr.waitMs) {
            post {
                if (generation.get() == myGeneration && ticket.peek() == null && cueSpoken.compareAndSet(false, true)) speak(workingCue(), interrupt)
            }
        }
        cancelCue.set(cancel)
        // Hẹn giờ có thể đã chạy xong trước khi tới đây, hoặc cử chỉ mới đã hủy trong lúc này: lần hủy kế tiếp/thế hệ mới lo phần còn lại.
        ticket.onDone { r ->
            cancel()
            post {
                if (generation.get() == myGeneration) speakOutcome(tr, r, render, original, interrupt && !cueSpoken.get())
            }
        }
    }

    private fun speakOutcome(tr: FocusTranslator, result: TranslationResult, render: (String?) -> String, original: String, interrupt: Boolean) {
        when (result) {
            is TranslationResult.Translated -> speak(render(result.text), interrupt)
            is TranslationResult.Unavailable -> {
                tr.reportUnavailable(result)
                speak(original, interrupt)
            }
            is TranslationResult.NotNeeded, is TranslationResult.Failed -> speak(original, interrupt)
            TranslationResult.Cancelled -> Unit
        }
    }

    private fun speakTranslationAfterOriginal(tr: FocusTranslator, label: String, result: TranslationResult) {
        when (result) {
            // Bản dịch y hệt bản gốc (tên riêng, từ mượn): đọc lại chỉ gây phiền.
            is TranslationResult.Translated -> if (!result.text.trim().equals(label.trim(), ignoreCase = true)) speak(result.text, false)
            is TranslationResult.Unavailable -> tr.reportUnavailable(result)
            else -> Unit
        }
    }
}

/** Câu nói cho người dùng khi lệnh dịch thủ công không có bản dịch. */
object TranslationMessages {
    /**
     * null = không cần nói gì (đã có bản dịch, hoặc việc đã bị hủy). [languageNames] đổi danh sách mã ngôn ngữ thành tên đọc được.
     */
    fun forNoTranslation(result: TranslationResult, languageNames: (List<String>) -> String): String? = when (result) {
        is TranslationResult.Translated, TranslationResult.Cancelled -> null
        is TranslationResult.NotNeeded -> if (result.reason == NotNeededReason.SAME_LANGUAGE) t(S.MSG_TR_SAME) else t(S.MSG_TR_NOTHING)
        is TranslationResult.Failed -> t(S.MSG_TR_FAILED)
        is TranslationResult.Unavailable -> when (result.reason) {
            UnavailableReason.MODEL_DOWNLOADING -> t(S.MSG_TR_MODEL_DOWNLOAD, languageNames(result.languages))
            UnavailableReason.OFFLINE -> t(S.CLOUD_ERR_OFFLINE)
            UnavailableReason.RATE_LIMITED -> t(S.CLOUD_ERR_LIMIT)
            else -> t(S.MSG_TR_NEED_SETUP)
        }
    }

    /** Lời báo cho [ModelEvent] về gói ngôn ngữ. */
    fun forModelEvent(event: ModelEvent, languageNames: (List<String>) -> String): String {
        val names = languageNames(event.languages)
        return when (event) {
            is ModelEvent.Downloading -> t(S.MSG_TR_MODEL_DOWNLOAD, names)
            is ModelEvent.Ready -> t(S.MSG_TR_MODEL_READY, names)
            is ModelEvent.Failed -> t(S.MSG_TR_MODEL_FAILED, names)
        }
    }
}

/** Kết quả dịch cả màn hình. */
class ScreenTranslationOutcome(
    /** Câu đọc cả màn hình (nhãn dịch được thì đã dịch, còn lại giữ nguyên). */
    val text: String,
    /** Số phần tử có bản dịch thật. */
    val translated: Int,
    /** Kết quả "chưa dùng được/lỗi" đầu tiên gặp (để báo lý do khi không dịch được gì); null nếu không có. */
    val problem: TranslationResult?,
)

object ScreenTranslation {
    /** Số phần tử tối đa dịch trong một lần: giới hạn việc gọi engine (đặc biệt đám mây) cho một lệnh. */
    const val MAX_PARTS = 60

    /** Mọi vé đã có kết quả (hoặc không có vé nào): ghép được ngay, không cần chờ hay báo "đang dịch". */
    fun allDone(tickets: List<TranslationTicket?>): Boolean = tickets.all { it == null || it.peek() != null }

    /**
     * Chờ các [tickets] (cùng thứ tự với [parts]) tới hạn chót [totalWaitMs] kể từ lúc gọi, rồi ghép câu đọc. CHẶN luồng gọi: chạy ở luồng nền.
     * Phần nào chưa xong khi hết giờ thì giữ nhãn gốc.
     */
    fun collect(parts: List<ScreenPart>, tickets: List<TranslationTicket?>, totalWaitMs: Long, clock: () -> Long = MonotonicClock.nowMs): ScreenTranslationOutcome {
        require(parts.size == tickets.size) { "parts và tickets phải cùng số lượng" }
        val deadline = clock() + totalWaitMs
        val translations = arrayOfNulls<String>(parts.size)
        var translated = 0
        var problem: TranslationResult? = null
        for (i in parts.indices) {
            val ticket = tickets[i] ?: continue
            val label = parts[i].label ?: continue
            val result = ticket.await((deadline - clock()).coerceAtLeast(0L)) ?: continue
            when (result) {
                is TranslationResult.Translated -> if (!result.text.trim().equals(label.trim(), ignoreCase = true)) {
                    translations[i] = result.text
                    translated++
                }
                is TranslationResult.Unavailable, is TranslationResult.Failed -> if (problem == null) problem = result
                else -> Unit
            }
        }
        tickets.forEach { it?.cancel() } // vé đã xong thì vô hại; vé quá hạn thì nhả việc dở
        val text = parts.indices.joinToString(". ") { parts[it].render(translations[it]) }
        return ScreenTranslationOutcome(text, translated, problem)
    }
}

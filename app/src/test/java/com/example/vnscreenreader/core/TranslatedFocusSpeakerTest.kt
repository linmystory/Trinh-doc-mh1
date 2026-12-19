package com.example.vnscreenreader.core

import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslatedFocusSpeakerTest {
    /**
     * Bộ thực thi "bằng tay" cho kiểm thử: việc được xếp hàng và CHỈ chạy khi test gọi [runAll], trên chính luồng test.
     * Nhờ đó dựng được vé đang chờ ([TranslationTicket.peek] = null) và hoàn tất chúng đúng lúc muốn, không cần luồng thật hay ngủ chờ.
     */
    private class ManualExecutor : AbstractExecutorService() {
        private val queue = ArrayDeque<Runnable>()
        private var shut = false

        val pending: Int get() = queue.size

        override fun execute(command: Runnable) {
            check(!shut) { "đã đóng" }
            queue.addLast(command)
        }

        /** Chạy hết các việc đang xếp hàng (kể cả việc mới được xếp trong lúc chạy). */
        fun runAll() {
            while (queue.isNotEmpty()) queue.removeFirst().run()
        }

        override fun shutdown() {
            shut = true
        }

        override fun shutdownNow(): MutableList<Runnable> {
            shut = true
            val rest = queue.toMutableList()
            queue.clear()
            return rest
        }

        override fun isShutdown() = shut
        override fun isTerminated() = shut && queue.isEmpty()
        override fun awaitTermination(timeout: Long, unit: TimeUnit) = true
    }

    /** Engine giả: ghi lại các lần gọi (văn bản, nguồn, đích) và trả kết quả do [handler] quyết định. */
    private class ScriptedEngine(
        override val kind: EngineKind = EngineKind.ON_DEVICE,
        private val handler: (String) -> EngineResult = { EngineResult.Ok("T:$it") },
    ) : TranslationEngine {
        val texts = CopyOnWriteArrayList<String>()

        override fun translate(text: String, source: String?, target: String): EngineResult {
            texts += text
            return handler(text)
        }
    }

    private data class Said(val text: String, val interrupt: Boolean)

    private class Timer(val delayMs: Long, val task: () -> Unit) {
        var cancelled = false
        var fired = false
    }

    /** Bộ dịch giả dựa trên [TranslationCoordinator] thật với bộ thực thi bằng tay, hẹn giờ bằng tay. */
    private class Rig(
        engine: ScriptedEngine = ScriptedEngine(),
        override var active: Boolean = true,
        override var readMode: TranslationReadMode = TranslationReadMode.TRANSLATION_ONLY,
        override var waitMs: Long = 500L,
    ) : FocusTranslator {
        val executor = ManualExecutor()
        val coordinator = TranslationCoordinator(mapOf(EngineKind.ON_DEVICE to engine), { "en" }, TranslationCache(), { 0L }, executor)
        val config = TranslationConfig("auto", "vi", TranslationEngineMode.ON_DEVICE_ONLY, false)
        val timers = ArrayList<Timer>()
        val reported = ArrayList<TranslationResult.Unavailable>()
        var requests = 0
        var returnNullTicket = false

        override fun request(label: String): TranslationTicket? {
            requests++
            return if (returnNullTicket) null else coordinator.submit(label, config)
        }

        override fun reportUnavailable(result: TranslationResult.Unavailable) {
            reported += result
        }

        override fun cancelPending() = Unit

        override fun schedule(delayMs: Long, task: () -> Unit): () -> Unit {
            val timer = Timer(delayMs, task)
            timers += timer
            return { timer.cancelled = true }
        }

        /** Chạy các hẹn giờ chưa hủy (giả lập hết thời gian chờ). */
        fun fireTimers() {
            for (t in timers.toList()) {
                if (!t.cancelled && !t.fired) {
                    t.fired = true
                    t.task()
                }
            }
        }

        val liveTimers: Int get() = timers.count { !it.cancelled && !it.fired }
    }

    private class Harness(val rig: Rig?) {
        val said = ArrayList<Said>()
        var silenced = 0
        private val posted = ArrayDeque<() -> Unit>()
        val speaker = TranslatedFocusSpeaker(
            translator = { rig },
            speak = { text, interrupt -> said += Said(text, interrupt) },
            post = { posted.addLast(it) },
            workingCue = { "Đang dịch" },
            silence = { silenced++ },
        )

        /** Giả lập luồng xử lý: chạy các việc đã được đăng lên. */
        fun flush() {
            while (posted.isNotEmpty()) posted.removeFirst()()
        }

        /** Hoàn tất các việc dịch đang chờ rồi chạy các việc được đăng. */
        fun finishWork() {
            rig?.executor?.runAll()
            flush()
        }
    }

    private val render: (String?) -> String = { "[${it ?: "Hello world"}]" }

    // ---- Không dịch ----

    @Test
    fun withoutATranslatorTheOriginalIsSpokenAtOnce() {
        val h = Harness(null)
        h.speaker.speakFocus("Hello world", true, render)
        assertEquals(listOf(Said("[Hello world]", true)), h.said)
        assertEquals(0, h.silenced)
    }

    @Test
    fun anInactiveTranslatorIsNeverAsked() {
        val rig = Rig(active = false)
        val h = Harness(rig)
        h.speaker.speakFocus("Hello world", false, render)
        assertEquals(listOf(Said("[Hello world]", false)), h.said)
        assertEquals(0, rig.requests)
    }

    @Test
    fun anElementWithoutATranslatableLabelIsSpokenAsBefore() {
        val rig = Rig()
        val h = Harness(rig)
        h.speaker.speakFocus(null, true) { "Nút bật tắt" }
        assertEquals(listOf(Said("Nút bật tắt", true)), h.said)
        assertEquals(0, rig.requests)
    }

    @Test
    fun aTranslatorThatDeclinesTheRequestLeavesTheOriginal() {
        val rig = Rig().apply { returnNullTicket = true }
        val h = Harness(rig)
        h.speaker.speakFocus("Hello world", true, render)
        assertEquals(listOf(Said("[Hello world]", true)), h.said)
        assertEquals(0, h.silenced)
    }

    // ---- Chỉ đọc bản dịch ----

    @Test
    fun aCachedTranslationIsSpokenImmediately() {
        val rig = Rig()
        rig.coordinator.submit("Hello world", rig.config)
        rig.executor.runAll() // làm nóng bộ nhớ đệm
        val h = Harness(rig)
        h.speaker.speakFocus("Hello world", true, render)
        assertEquals(listOf(Said("[T:Hello world]", true)), h.said)
        assertEquals("có sẵn thì không ngắt lời, không hẹn giờ", 0, h.silenced)
        assertEquals(0, rig.timers.size)
    }

    @Test
    fun aMissingTranslationSilencesTheOldSpeechThenSpeaksWhenDone() {
        val rig = Rig()
        val h = Harness(rig)
        h.speaker.speakFocus("Hello world", true, render)
        assertEquals("lời cũ đã lỗi thời nên phải ngắt ngay", 1, h.silenced)
        assertTrue("chưa có gì để đọc", h.said.isEmpty())
        assertEquals(1, rig.liveTimers)
        assertEquals(500L, rig.timers.single().delayMs)
        h.finishWork()
        assertEquals(listOf(Said("[T:Hello world]", true)), h.said)
        assertEquals("xong thì hẹn giờ 'Đang dịch' phải bị hủy", 0, rig.liveTimers)
        rig.fireTimers()
        h.flush()
        assertEquals(1, h.said.size)
    }

    @Test
    fun aSlowTranslationAnnouncesWorkingOnceThenSpeaksWithoutInterrupting() {
        val rig = Rig()
        val h = Harness(rig)
        h.speaker.speakFocus("Hello world", true, render)
        rig.fireTimers()
        h.flush()
        assertEquals(listOf(Said("Đang dịch", true)), h.said)
        h.finishWork()
        assertEquals(
            "bản dịch nối sau lời 'Đang dịch', không ngắt nó",
            listOf(Said("Đang dịch", true), Said("[T:Hello world]", false)),
            h.said,
        )
    }

    @Test
    fun withoutInterruptNothingIsSilencedAndNothingInterrupts() {
        val rig = Rig()
        val h = Harness(rig)
        h.speaker.speakFocus("Hello world", false, render)
        rig.fireTimers()
        h.flush()
        h.finishWork()
        assertEquals(0, h.silenced)
        assertEquals(listOf(Said("Đang dịch", false), Said("[T:Hello world]", false)), h.said)
    }

    @Test
    fun theWorkingCueIsDroppedWhenTheTranslationFinishedFirst() {
        val rig = Rig()
        val h = Harness(rig)
        h.speaker.speakFocus("Hello world", true, render)
        rig.fireTimers() // hẹn giờ đã đăng việc lên luồng xử lý nhưng chưa chạy
        rig.executor.runAll() // bản dịch xong trước khi luồng xử lý kịp nói "Đang dịch"
        h.flush()
        assertEquals(listOf(Said("[T:Hello world]", true)), h.said)
    }

    @Test
    fun aNewFocusMakesTheOldPendingTranslationStale() {
        val engine = ScriptedEngine()
        val rig = Rig(engine)
        val h = Harness(rig)
        h.speaker.speakFocus("First element", true, render)
        h.speaker.speakFocus("Second element", true, render)
        h.finishWork()
        assertEquals(listOf(Said("[T:Second element]", true)), h.said)
        assertEquals("việc dịch của phần tử cũ không còn ai chờ nên không được chạy", listOf("Second element"), engine.texts.toList())
    }

    @Test
    fun cancelAfterTheResultWasPostedStillSilencesIt() {
        val rig = Rig()
        val h = Harness(rig)
        h.speaker.speakFocus("Hello world", true, render)
        rig.executor.runAll() // bản dịch xong và việc đọc đã được đăng lên luồng xử lý
        h.speaker.cancel() // người dùng vuốt tiếp trước khi luồng xử lý kịp đọc
        h.flush()
        assertTrue("bản dịch đến muộn phải bị bỏ", h.said.isEmpty())
    }

    @Test
    fun cancelRemovesThePendingCueTimer() {
        val rig = Rig()
        val h = Harness(rig)
        h.speaker.speakFocus("Hello world", true, render)
        assertEquals(1, rig.liveTimers)
        h.speaker.cancel()
        assertEquals(0, rig.liveTimers)
        h.finishWork()
        assertTrue(h.said.isEmpty())
    }

    @Test
    fun aFailedTranslationSpeaksTheOriginalAndNeverStaysSilent() {
        val rig = Rig(ScriptedEngine { EngineResult.Failed("boom") })
        val h = Harness(rig)
        h.speaker.speakFocus("Hello world", true, render)
        h.finishWork()
        assertEquals(listOf(Said("[Hello world]", true)), h.said)
        assertTrue(rig.reported.isEmpty())
    }

    @Test
    fun anUnavailableEngineIsReportedAndTheOriginalIsSpoken() {
        val unavailable = EngineResult.Unavailable(UnavailableReason.MODEL_DOWNLOADING, listOf("vi", "en"))
        val rig = Rig(ScriptedEngine { unavailable })
        val h = Harness(rig)
        h.speaker.speakFocus("Hello world", true, render)
        h.finishWork()
        assertEquals(listOf(Said("[Hello world]", true)), h.said)
        assertEquals(listOf(TranslationResult.Unavailable(UnavailableReason.MODEL_DOWNLOADING, listOf("vi", "en"))), rig.reported)
    }

    @Test
    fun textThatNeedsNoTranslationIsSpokenAsIs() {
        val rig = Rig()
        val h = Harness(rig)
        h.speaker.speakFocus("Cài đặt âm thanh", true) { "[${it ?: "Cài đặt âm thanh"}]" }
        h.finishWork()
        assertEquals(listOf(Said("[Cài đặt âm thanh]", true)), h.said)
        assertTrue(rig.reported.isEmpty())
    }

    @Test
    fun anImmediateVerdictIsSpokenWithoutWaiting() {
        val rig = Rig()
        val h = Harness(rig)
        h.speaker.speakFocus("12:30", true) { "[${it ?: "12:30"}]" } // số/giờ: không đáng dịch, vé có kết quả ngay
        assertEquals(listOf(Said("[12:30]", true)), h.said)
        assertEquals(0, rig.timers.size)
        assertEquals(0, h.silenced)
    }

    @Test
    fun renderReceivesTheTranslatedTextOnlyWhenThereIsOne() {
        val seen = ArrayList<String?>()
        val rig = Rig()
        val h = Harness(rig)
        h.speaker.speakFocus("Hello world", true) { seen += it; "x" }
        h.finishWork()
        assertEquals(listOf<String?>(null, "T:Hello world"), seen)
    }

    // ---- Đọc bản gốc rồi bản dịch ----

    @Test
    fun originalThenTranslationSpeaksTheOriginalFirstAndAppendsTheTranslation() {
        val rig = Rig(readMode = TranslationReadMode.ORIGINAL_THEN_TRANSLATION)
        val h = Harness(rig)
        h.speaker.speakFocus("Hello world", true, render)
        assertEquals(listOf(Said("[Hello world]", true)), h.said)
        assertEquals("không bao giờ phải chờ, không hẹn giờ", 0, rig.timers.size)
        assertEquals(0, h.silenced)
        h.finishWork()
        assertEquals(listOf(Said("[Hello world]", true), Said("T:Hello world", false)), h.said)
    }

    @Test
    fun originalThenTranslationSkipsATranslationIdenticalToTheOriginal() {
        val rig = Rig(ScriptedEngine { EngineResult.Ok(it.uppercase()) }, readMode = TranslationReadMode.ORIGINAL_THEN_TRANSLATION)
        val h = Harness(rig)
        h.speaker.speakFocus("Hello world", true, render)
        h.finishWork()
        assertEquals("giống bản gốc (khác hoa thường) thì không đọc lại", 1, h.said.size)
    }

    @Test
    fun originalThenTranslationReportsUnavailableButSpeaksNothingMore() {
        val rig = Rig(ScriptedEngine { EngineResult.Unavailable(UnavailableReason.NOT_READY) }, readMode = TranslationReadMode.ORIGINAL_THEN_TRANSLATION)
        val h = Harness(rig)
        h.speaker.speakFocus("Hello world", true, render)
        h.finishWork()
        assertEquals(1, h.said.size)
        assertEquals(1, rig.reported.size)
    }

    @Test
    fun originalThenTranslationIsDroppedByANewFocus() {
        val rig = Rig(readMode = TranslationReadMode.ORIGINAL_THEN_TRANSLATION)
        val h = Harness(rig)
        h.speaker.speakFocus("Hello world", true, render)
        h.speaker.cancel()
        h.finishWork()
        assertEquals(listOf(Said("[Hello world]", true)), h.said)
    }

    @Test
    fun theSpeakerFollowsTheLiveSettingOnEveryFocus() {
        val rig = Rig(active = true)
        val h = Harness(rig)
        h.speaker.speakFocus("Hello world", true, render)
        h.finishWork()
        assertEquals(Said("[T:Hello world]", true), h.said.last())
        rig.active = false // người dùng tắt dịch giữa chừng
        h.speaker.speakFocus("Good morning", true) { "[${it ?: "Good morning"}]" }
        assertEquals(Said("[Good morning]", true), h.said.last())
        assertEquals("tắt rồi thì không hỏi bộ dịch nữa", 1, rig.requests)
    }
}

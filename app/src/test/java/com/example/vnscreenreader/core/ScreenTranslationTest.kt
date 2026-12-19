package com.example.vnscreenreader.core

import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ScreenTranslationTest {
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

    private val config = TranslationConfig("auto", "vi", TranslationEngineMode.ON_DEVICE_ONLY, false)

    private class Env(handler: (String) -> EngineResult = { EngineResult.Ok("T:$it") }) {
        val engine = ScriptedEngine(handler = handler)
        val executor = ManualExecutor()
        val coordinator = TranslationCoordinator(mapOf(EngineKind.ON_DEVICE to engine), { "en" }, TranslationCache(), { 0L }, executor)
    }

    private fun part(label: String?, original: String = label ?: "(không nhãn)") =
        ScreenPart(label) { translated -> "<${translated ?: original}>" }

    @Test
    fun translatedPartsAreJoinedInOrderAndOthersKeepTheirOriginal() {
        val env = Env()
        val parts = listOf(part("Hello world"), part(null, "Nút không nhãn"), part("12:30"), part("Good morning"))
        val tickets = listOf(env.coordinator.submit("Hello world", config), null, env.coordinator.submit("12:30", config), env.coordinator.submit("Good morning", config))
        env.executor.runAll()
        val out = ScreenTranslation.collect(parts, tickets, totalWaitMs = 1_000)
        assertEquals("<T:Hello world>. <Nút không nhãn>. <12:30>. <T:Good morning>", out.text)
        assertEquals(2, out.translated)
        assertNull(out.problem)
    }

    @Test
    fun anEmptyScreenGivesEmptyText() {
        val out = ScreenTranslation.collect(emptyList(), emptyList(), 1_000)
        assertEquals("", out.text)
        assertEquals(0, out.translated)
        assertNull(out.problem)
    }

    @Test
    fun aTranslationIdenticalToTheLabelIsNotCountedAndKeepsTheOriginalWording() {
        val env = Env { EngineResult.Ok(it.uppercase()) }
        val tickets = listOf(env.coordinator.submit("Hello world", config))
        env.executor.runAll()
        val out = ScreenTranslation.collect(listOf(part("Hello world")), tickets, 1_000)
        assertEquals("<Hello world>", out.text)
        assertEquals(0, out.translated)
    }

    @Test
    fun theFirstProblemIsReportedAndGoodPartsStillCount() {
        val env = Env { if (it.startsWith("bad")) EngineResult.Failed("x") else EngineResult.Ok("T:$it") }
        val parts = listOf(part("good one"), part("bad one"), part("good two"))
        val tickets = parts.map { env.coordinator.submit(it.label!!, config) }
        env.executor.runAll()
        val out = ScreenTranslation.collect(parts, tickets, 1_000)
        assertEquals("<T:good one>. <bad one>. <good two>", out.text) // sau lỗi, engine nghỉ nên phần sau cũng giữ bản gốc
        assertEquals(1, out.translated)
        assertEquals(TranslationResult.Failed("x"), out.problem)
    }

    @Test
    fun anUnavailableEngineIsReportedAsTheProblem() {
        val env = Env { EngineResult.Unavailable(UnavailableReason.MODEL_DOWNLOADING, listOf("vi", "en")) }
        val tickets = listOf(env.coordinator.submit("Hello world", config))
        env.executor.runAll()
        val out = ScreenTranslation.collect(listOf(part("Hello world")), tickets, 1_000)
        assertEquals(0, out.translated)
        assertEquals(TranslationResult.Unavailable(UnavailableReason.MODEL_DOWNLOADING, listOf("vi", "en")), out.problem)
    }

    @Test
    fun notNeededIsNotAProblem() {
        val env = Env()
        val tickets = listOf(env.coordinator.submit("Cài đặt âm thanh", config))
        env.executor.runAll()
        val out = ScreenTranslation.collect(listOf(part("Cài đặt âm thanh")), tickets, 1_000)
        assertEquals("<Cài đặt âm thanh>", out.text)
        assertEquals(0, out.translated)
        assertNull(out.problem)
    }

    @Test
    fun aTicketNotDoneByTheDeadlineKeepsTheOriginalAndIsCancelled() {
        val env = Env()
        val ticket = env.coordinator.submit("Hello world", config) // việc chưa chạy: bộ thực thi bằng tay chưa được gọi
        val out = ScreenTranslation.collect(listOf(part("Hello world")), listOf(ticket), totalWaitMs = 30)
        assertEquals("<Hello world>", out.text)
        assertEquals(0, out.translated)
        assertNull("chưa xong không phải là lỗi", out.problem)
        assertEquals("vé quá hạn phải được nhả", TranslationResult.Cancelled, ticket.peek())
        env.executor.runAll()
        assertTrue("việc không còn ai chờ thì không được dịch", env.engine.texts.isEmpty())
    }

    @Test
    fun oneSharedDeadlineCoversAllParts() {
        // Đồng hồ nhảy vọt qua hạn chót ngay lần hỏi đầu: không phần nào được phép chờ thêm. Nếu mỗi phần chờ riêng, bài này sẽ chạy hàng chục giây.
        var ticks = 0L
        val clock: () -> Long = { (ticks++) * 1_000_000L }
        val env = Env()
        val parts = List(3) { part("Hello number $it") }
        val tickets = parts.map { env.coordinator.submit(it.label!!, config) }
        val started = System.nanoTime()
        val out = ScreenTranslation.collect(parts, tickets, totalWaitMs = 10_000, clock = clock)
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertTrue("chờ $elapsedMs ms", elapsedMs < 2_000)
        assertEquals(0, out.translated)
    }

    @Test
    fun partsAndTicketsMustHaveTheSameSize() {
        try {
            ScreenTranslation.collect(listOf(part("a b")), emptyList(), 10)
            fail("phải báo lỗi lập trình")
        } catch (expected: IllegalArgumentException) {
            // đúng
        }
    }

    @Test
    fun allDoneMeansNothingIsWaitingAnymore() {
        val env = Env()
        assertTrue(ScreenTranslation.allDone(emptyList()))
        assertTrue(ScreenTranslation.allDone(listOf(null, null)))
        val pending = env.coordinator.submit("Hello world", config)
        val immediate = env.coordinator.submit("12:30", config)
        assertFalse(ScreenTranslation.allDone(listOf(immediate, pending)))
        env.executor.runAll()
        assertTrue(ScreenTranslation.allDone(listOf(immediate, pending, null)))
    }

    @Test
    fun aCancelledTicketCountsAsDone() {
        val env = Env()
        val t = env.coordinator.submit("Hello world", config)
        t.cancel()
        assertTrue(ScreenTranslation.allDone(listOf(t)))
    }
}

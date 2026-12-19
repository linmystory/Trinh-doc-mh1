package com.example.vnscreenreader.core

import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslationCoordinatorTest {

    /** Chạy việc ngay trên luồng gọi: kết quả có sẵn ngay sau submit, kiểm thử xác định, không cần chờ. */
    private class DirectExecutor : AbstractExecutorService() {
        @Volatile private var shut = false

        override fun execute(command: Runnable) {
            if (shut) throw RejectedExecutionException()
            command.run()
        }

        override fun shutdown() { shut = true }
        override fun shutdownNow(): MutableList<Runnable> { shut = true; return mutableListOf() }
        override fun isShutdown() = shut
        override fun isTerminated() = shut
        override fun awaitTermination(timeout: Long, unit: TimeUnit) = true
    }

    private class Call(val text: String, val source: String?, val target: String)

    private class FakeEngine(override val kind: EngineKind, private val handler: (Call) -> EngineResult) : TranslationEngine {
        val calls = CopyOnWriteArrayList<Call>()
        override fun translate(text: String, source: String?, target: String): EngineResult {
            val call = Call(text, source, target)
            calls += call
            return handler(call)
        }
    }

    private fun ok(prefix: String = "T:") = { c: Call -> EngineResult.Ok(prefix + c.text) }

    private val pools = mutableListOf<ExecutorService>()

    @After
    fun shutdownPools() {
        pools.forEach { it.shutdownNow() }
    }

    private var now = 0L
    private val clock: () -> Long = { now }

    private fun coordinator(
        device: FakeEngine? = null,
        cloud: FakeEngine? = null,
        detect: (String) -> String? = { null },
        cache: TranslationCache = TranslationCache(),
        executor: ExecutorService = DirectExecutor(),
        limiter: RateLimiter = RateLimiter(1_000, 60_000L, clock),
    ): TranslationCoordinator {
        val engines = buildMap<EngineKind, TranslationEngine> {
            if (device != null) put(EngineKind.ON_DEVICE, device)
            if (cloud != null) put(EngineKind.CLOUD, cloud)
        }
        return TranslationCoordinator(engines, { detect(it) }, cache, clock, executor, limiter)
    }

    private fun cfg(
        source: String = "auto",
        target: String = "vi",
        mode: TranslationEngineMode = TranslationEngineMode.ON_DEVICE_ONLY,
        cloudAllowed: Boolean = false,
    ) = TranslationConfig(source, target, mode, cloudAllowed)

    private fun TranslationCoordinator.result(text: String, config: TranslationConfig = cfg(), allowCloud: Boolean = true): TranslationResult =
        checkNotNull(submit(text, config, allowCloud).peek()) { "kết quả chưa có" }

    // ---- Luồng cơ bản ----

    @Test
    fun translatesThenServesTheSameTextFromTheCache() {
        val device = FakeEngine(EngineKind.ON_DEVICE, ok("VI:"))
        val c = coordinator(device, detect = { "en" })
        val first = c.result("Hello world") as TranslationResult.Translated
        assertEquals("VI:Hello world", first.text)
        assertEquals(EngineKind.ON_DEVICE, first.engine)
        assertFalse(first.fromCache)
        val second = c.result("Hello world") as TranslationResult.Translated
        assertEquals("VI:Hello world", second.text)
        assertTrue(second.fromCache)
        assertEquals("lần hai phải trúng bộ nhớ đệm", 1, device.calls.size)
        assertEquals("en", device.calls[0].source)
        assertEquals("vi", device.calls[0].target)
    }

    @Test
    fun whitespaceVariantsOfTheSameTextShareOneCacheEntry() {
        val device = FakeEngine(EngineKind.ON_DEVICE, ok())
        val c = coordinator(device, detect = { "en" })
        c.result("Hello   world")
        val again = c.result("  Hello world \n") as TranslationResult.Translated
        assertTrue(again.fromCache)
        assertEquals(1, device.calls.size)
    }

    @Test
    fun differentTargetsOrSourcesAreSeparateEntries() {
        val device = FakeEngine(EngineKind.ON_DEVICE, ok())
        val c = coordinator(device, detect = { "en" })
        c.result("Hello world", cfg(target = "vi"))
        c.result("Hello world", cfg(target = "fr"))
        c.result("Hello world", cfg(source = "en", target = "vi"))
        assertEquals(3, device.calls.size)
    }

    @Test
    fun textNotWorthTranslatingNeverReachesTheEngineOrTheDetector() {
        val device = FakeEngine(EngineKind.ON_DEVICE, ok())
        val detections = AtomicInteger()
        val c = coordinator(device, detect = { detections.incrementAndGet(); "en" })
        for (text in listOf("12:30", "OK", "https://example.com", "", "   ", "\$5.00")) {
            assertEquals(TranslationResult.NotNeeded(NotNeededReason.NOT_TEXT), c.result(text))
        }
        assertTrue(device.calls.isEmpty())
        assertEquals(0, detections.get())
    }

    @Test
    fun unsupportedLanguagesAreReportedWithoutWork() {
        val device = FakeEngine(EngineKind.ON_DEVICE, ok())
        val c = coordinator(device)
        assertEquals(TranslationResult.Unavailable(UnavailableReason.UNSUPPORTED_PAIR), c.result("Hello", cfg(source = "xx")))
        assertEquals(TranslationResult.Unavailable(UnavailableReason.UNSUPPORTED_PAIR), c.result("Hello", cfg(target = "xx")))
        assertEquals(TranslationResult.Unavailable(UnavailableReason.UNSUPPORTED_PAIR), c.result("Hello", cfg(target = "auto")))
        assertTrue(device.calls.isEmpty())
    }

    // ---- Chọn ngôn ngữ nguồn ----

    @Test
    fun vietnameseTextIsNeverTranslatedBackUnderAutoSource() {
        val device = FakeEngine(EngineKind.ON_DEVICE, ok())
        val detections = AtomicInteger()
        val c = coordinator(device, detect = { detections.incrementAndGet(); "en" })
        assertEquals(TranslationResult.NotNeeded(NotNeededReason.SAME_LANGUAGE), c.result("Cài đặt âm thanh"))
        assertTrue(device.calls.isEmpty())
        assertEquals("tiếng Việt nhận ra bằng chữ, không cần bộ nhận diện", 0, detections.get())
    }

    @Test
    fun scriptsThatIdentifyTheLanguageSkipTheDetector() {
        val device = FakeEngine(EngineKind.ON_DEVICE, ok())
        val detections = AtomicInteger()
        val c = coordinator(device, detect = { detections.incrementAndGet(); "en" })
        c.result("こんにちは世界")
        c.result("안녕하세요")
        c.result("สวัสดีครับ")
        assertEquals(listOf("ja", "ko", "th"), device.calls.map { it.source })
        assertEquals(0, detections.get())
    }

    @Test
    fun ambiguousScriptsAskTheDetector() {
        val device = FakeEngine(EngineKind.ON_DEVICE, ok())
        val c = coordinator(device, detect = { text -> if (text.startsWith("Bonjour")) "fr" else "uk" })
        c.result("Bonjour tout le monde")
        c.result("Привіт світе")
        assertEquals(listOf("fr", "uk"), device.calls.map { it.source })
    }

    @Test
    fun detectorSaysTheTargetLanguageMeansNoTranslation() {
        val device = FakeEngine(EngineKind.ON_DEVICE, ok())
        val c = coordinator(device, detect = { "vi" })
        // Tiếng Việt không dấu: bộ nhận diện (ML Kit) mới nhận ra được.
        assertEquals(TranslationResult.NotNeeded(NotNeededReason.SAME_LANGUAGE), c.result("Xin chao cac ban"))
        assertTrue(device.calls.isEmpty())
    }

    @Test
    fun theDetectorFailingFallsBackToTheScriptDefaultThenEnglish() {
        val device = FakeEngine(EngineKind.ON_DEVICE, ok())
        val c = coordinator(device, detect = { throw IllegalStateException("boom") })
        c.result("Hello world")
        c.result("Привет мир")
        assertEquals(listOf("en", "ru"), device.calls.map { it.source })
    }

    @Test
    fun anUnsureSourceIsNotForcedOnTheCloudEngine() {
        val cloud = FakeEngine(EngineKind.CLOUD, ok())
        val c = coordinator(cloud = cloud, detect = { null })
        c.result("Hello world", cfg(mode = TranslationEngineMode.CLOUD_ONLY, cloudAllowed = true))
        assertNull("đám mây tự nhận diện khi ta chỉ đoán", cloud.calls.single().source)
    }

    @Test
    fun aConfidentSourceIsPassedToTheCloudEngine() {
        val cloud = FakeEngine(EngineKind.CLOUD, ok())
        val c = coordinator(cloud = cloud, detect = { "fr" })
        c.result("Bonjour tout le monde", cfg(mode = TranslationEngineMode.CLOUD_ONLY, cloudAllowed = true))
        assertEquals("fr", cloud.calls.single().source)
    }

    @Test
    fun aFixedSourceThatDoesNotMatchTheScriptIsSkipped() {
        val device = FakeEngine(EngineKind.ON_DEVICE, ok())
        val c = coordinator(device)
        assertEquals(TranslationResult.NotNeeded(NotNeededReason.SOURCE_MISMATCH), c.result("Hello world", cfg(source = "ja")))
        assertEquals(TranslationResult.NotNeeded(NotNeededReason.SOURCE_MISMATCH), c.result("日本語", cfg(source = "en")))
        assertTrue(device.calls.isEmpty())
    }

    @Test
    fun aFixedForeignSourceDoesNotTranslateVietnameseBackwards() {
        val device = FakeEngine(EngineKind.ON_DEVICE, ok())
        val c = coordinator(device)
        assertEquals(TranslationResult.NotNeeded(NotNeededReason.SOURCE_MISMATCH), c.result("Cài đặt âm thanh", cfg(source = "en", target = "fr")))
        assertTrue(device.calls.isEmpty())
    }

    @Test
    fun aFixedSourceIsTrustedForCompatibleText() {
        val device = FakeEngine(EngineKind.ON_DEVICE, ok())
        val detections = AtomicInteger()
        val c = coordinator(device, detect = { detections.incrementAndGet(); "de" })
        c.result("Hello world", cfg(source = "en"))
        assertEquals("en", device.calls.single().source)
        assertEquals("nguồn cố định thì không nhận diện", 0, detections.get())
    }

    @Test
    fun sourceEqualToTargetIsNotNeeded() {
        val device = FakeEngine(EngineKind.ON_DEVICE, ok())
        val c = coordinator(device)
        assertEquals(TranslationResult.NotNeeded(NotNeededReason.SAME_LANGUAGE), c.result("Hello world", cfg(source = "en", target = "en")))
        assertEquals(TranslationResult.NotNeeded(NotNeededReason.SAME_LANGUAGE), c.result("Xin chào các bạn", cfg(source = "vi", target = "vi")))
        assertTrue(device.calls.isEmpty())
    }

    @Test
    fun notNeededVerdictsAreCachedToo() {
        val detections = AtomicInteger()
        val c = coordinator(FakeEngine(EngineKind.ON_DEVICE, ok()), detect = { detections.incrementAndGet(); "vi" })
        c.result("Xin chao cac ban")
        c.result("Xin chao cac ban")
        assertEquals(1, detections.get())
    }

    // ---- Chuỗi engine ----

    @Test
    fun theOnDeviceOnlyModeNeverCallsTheCloud() {
        val device = FakeEngine(EngineKind.ON_DEVICE) { EngineResult.Failed("x") }
        val cloud = FakeEngine(EngineKind.CLOUD, ok())
        val c = coordinator(device, cloud, detect = { "en" })
        val r = c.result("Hello world", cfg(mode = TranslationEngineMode.ON_DEVICE_ONLY, cloudAllowed = true))
        assertTrue(r is TranslationResult.Failed)
        assertTrue(cloud.calls.isEmpty())
    }

    @Test
    fun theCloudIsTheFallbackWhenTheDeviceFailsOrIsUnavailable() {
        for (deviceOutcome in listOf<EngineResult>(EngineResult.Failed("x"), EngineResult.Unavailable(UnavailableReason.MODEL_DOWNLOADING, listOf("vi", "en")))) {
            val device = FakeEngine(EngineKind.ON_DEVICE) { deviceOutcome }
            val cloud = FakeEngine(EngineKind.CLOUD, ok("C:"))
            val c = coordinator(device, cloud, detect = { "en" })
            val r = c.result("Hello world", cfg(mode = TranslationEngineMode.ON_DEVICE_THEN_CLOUD, cloudAllowed = true)) as TranslationResult.Translated
            assertEquals("C:Hello world", r.text)
            assertEquals(EngineKind.CLOUD, r.engine)
            assertEquals(1, device.calls.size)
        }
    }

    @Test
    fun cloudFirstModeUsesTheDeviceOnlyWhenTheCloudFails() {
        val device = FakeEngine(EngineKind.ON_DEVICE, ok("D:"))
        val cloud = FakeEngine(EngineKind.CLOUD) { EngineResult.Failed("http 500") }
        val c = coordinator(device, cloud, detect = { "en" })
        val r = c.result("Hello world", cfg(mode = TranslationEngineMode.CLOUD_THEN_ON_DEVICE, cloudAllowed = true)) as TranslationResult.Translated
        assertEquals(EngineKind.ON_DEVICE, r.engine)
        assertEquals(1, cloud.calls.size)
    }

    @Test
    fun noEngineIsUsedWhenTheModeNeedsACloudThatIsNotAllowed() {
        val cloud = FakeEngine(EngineKind.CLOUD, ok())
        val c = coordinator(FakeEngine(EngineKind.ON_DEVICE, ok()), cloud, detect = { "en" })
        val r = c.result("Hello world", cfg(mode = TranslationEngineMode.CLOUD_ONLY, cloudAllowed = false))
        assertEquals(TranslationResult.Unavailable(UnavailableReason.NOT_ALLOWED), r)
        assertTrue(cloud.calls.isEmpty())
    }

    @Test
    fun allowCloudFalseKeepsTheTextOnTheDevice() {
        // Chữ trong ô nhập (có thể là mật khẩu hoặc tin nhắn riêng) không bao giờ được gửi ra ngoài, dù cài đặt cho phép đám mây.
        val device = FakeEngine(EngineKind.ON_DEVICE) { EngineResult.Failed("x") }
        val cloud = FakeEngine(EngineKind.CLOUD, ok())
        val c = coordinator(device, cloud, detect = { "en" })
        for (mode in TranslationEngineMode.entries) {
            val r = c.result("Hello world", cfg(mode = mode, cloudAllowed = true), allowCloud = false)
            assertTrue("$mode: $r", r is TranslationResult.Failed || r is TranslationResult.Unavailable)
        }
        assertTrue("đám mây bị gọi dù allowCloud=false", cloud.calls.isEmpty())
    }

    @Test
    fun theFirstUnavailableReasonIsReportedWhenNothingWorks() {
        val device = FakeEngine(EngineKind.ON_DEVICE) { EngineResult.Unavailable(UnavailableReason.MODEL_DOWNLOADING, listOf("vi", "en")) }
        val cloud = FakeEngine(EngineKind.CLOUD) { EngineResult.Unavailable(UnavailableReason.OFFLINE) }
        val c = coordinator(device, cloud, detect = { "en" })
        val r = c.result("Hello world", cfg(mode = TranslationEngineMode.ON_DEVICE_THEN_CLOUD, cloudAllowed = true))
        assertEquals(TranslationResult.Unavailable(UnavailableReason.MODEL_DOWNLOADING, listOf("vi", "en")), r)
    }

    @Test
    fun temporaryConditionsAreNotCached() {
        val outcomes = ArrayDeque(listOf<EngineResult>(EngineResult.Unavailable(UnavailableReason.MODEL_DOWNLOADING), EngineResult.Ok("đã sẵn sàng")))
        val device = FakeEngine(EngineKind.ON_DEVICE) { outcomes.removeFirst() }
        val c = coordinator(device, detect = { "en" })
        assertTrue(c.result("Hello world") is TranslationResult.Unavailable)
        val second = c.result("Hello world") as TranslationResult.Translated
        assertEquals("đã sẵn sàng", second.text)
        assertEquals(2, device.calls.size)
    }

    @Test
    fun failuresAreNotCachedEither() {
        val outcomes = ArrayDeque(listOf<EngineResult>(EngineResult.Failed("x"), EngineResult.Ok("ổn")))
        val device = FakeEngine(EngineKind.ON_DEVICE) { outcomes.removeFirst() }
        val c = coordinator(device, detect = { "en" })
        assertTrue(c.result("Hello world") is TranslationResult.Failed)
        now += 10_000 // hết thời gian nghỉ sau lỗi
        assertTrue(c.result("Hello world") is TranslationResult.Translated)
    }

    // ---- Nghỉ sau lỗi, trần đám mây ----

    @Test
    fun anEngineRestsAfterAFailureAndTheRestGrowsThenRecovers() {
        val device = FakeEngine(EngineKind.ON_DEVICE) { EngineResult.Failed("boom") }
        val c = coordinator(device, detect = { "en" })
        assertTrue(c.result("Hello one") is TranslationResult.Failed)
        assertEquals(1, device.calls.size)
        // Đang nghỉ 3 giây: câu khác không gọi engine mà báo chưa sẵn sàng ngay.
        assertEquals(TranslationResult.Unavailable(UnavailableReason.NOT_READY), c.result("Hello two"))
        assertEquals(1, device.calls.size)
        now += 3_001
        assertTrue(c.result("Hello three") is TranslationResult.Failed)
        assertEquals(2, device.calls.size)
        // Lỗi thứ hai: nghỉ 6 giây.
        now += 3_001
        assertEquals(TranslationResult.Unavailable(UnavailableReason.NOT_READY), c.result("Hello four"))
        now += 3_000
        assertTrue(c.result("Hello five") is TranslationResult.Failed)
        assertEquals(3, device.calls.size)
    }

    @Test
    fun resetFailuresEndsTheRestImmediately() {
        val device = FakeEngine(EngineKind.ON_DEVICE) { EngineResult.Failed("boom") }
        val c = coordinator(device, detect = { "en" })
        c.result("Hello one")
        assertEquals(TranslationResult.Unavailable(UnavailableReason.NOT_READY), c.result("Hello two"))
        c.resetFailures()
        assertTrue(c.result("Hello three") is TranslationResult.Failed)
        assertEquals(2, device.calls.size)
    }

    @Test
    fun aSuccessClearsTheFailureHistory() {
        val outcomes = ArrayDeque(listOf<EngineResult>(EngineResult.Failed("x"), EngineResult.Ok("a"), EngineResult.Failed("x"), EngineResult.Ok("b")))
        val device = FakeEngine(EngineKind.ON_DEVICE) { outcomes.removeFirst() }
        val c = coordinator(device, detect = { "en" })
        assertTrue(c.result("Hello one") is TranslationResult.Failed) // nghỉ 3 giây
        now += 3_001
        assertTrue(c.result("Hello two") is TranslationResult.Translated) // thành công: xóa lịch sử lỗi
        assertTrue(c.result("Hello three") is TranslationResult.Failed) // lỗi đầu tiên sau khi hồi phục: chỉ nghỉ 3 giây, không phải 6
        now += 3_001
        assertEquals(3, device.calls.size)
        assertTrue(c.result("Hello four") is TranslationResult.Translated)
        assertEquals(4, device.calls.size)
    }

    @Test
    fun theCloudCallsPerMinuteAreCapped() {
        val cloud = FakeEngine(EngineKind.CLOUD, ok())
        val c = coordinator(cloud = cloud, detect = { "en" }, limiter = RateLimiter(2, 60_000L, clock))
        val cfg = cfg(mode = TranslationEngineMode.CLOUD_ONLY, cloudAllowed = true)
        assertTrue(c.result("Hello one", cfg) is TranslationResult.Translated)
        assertTrue(c.result("Hello two", cfg) is TranslationResult.Translated)
        assertEquals(TranslationResult.Unavailable(UnavailableReason.RATE_LIMITED), c.result("Hello three", cfg))
        assertEquals(2, cloud.calls.size)
        now += 60_001
        assertTrue(c.result("Hello three", cfg) is TranslationResult.Translated)
    }

    @Test
    fun theLimiterDoesNotApplyToTheDeviceEngine() {
        val device = FakeEngine(EngineKind.ON_DEVICE, ok())
        val c = coordinator(device, detect = { "en" }, limiter = RateLimiter(1, 60_000L, clock))
        repeat(5) { assertTrue(c.result("Hello number $it") is TranslationResult.Translated) }
        assertEquals(5, device.calls.size)
    }

    // ---- Lỗi engine không thoát ra ngoài ----

    @Test
    fun anExceptionInAnEngineBecomesAFailedResult() {
        val device = FakeEngine(EngineKind.ON_DEVICE) { throw IllegalStateException("không được lộ ra") }
        val c = coordinator(device, detect = { "en" })
        val r = c.result("Hello world")
        assertEquals(TranslationResult.Failed("IllegalStateException"), r)
    }

    @Test
    fun anEmptyTranslationCountsAsAFailure() {
        val device = FakeEngine(EngineKind.ON_DEVICE) { EngineResult.Ok("   ") }
        val c = coordinator(device, detect = { "en" })
        assertEquals(TranslationResult.Failed("empty"), c.result("Hello world"))
    }

    @Test
    fun engineOutputIsTrimmed() {
        val device = FakeEngine(EngineKind.ON_DEVICE) { EngineResult.Ok("  Xin chào \n") }
        val c = coordinator(device, detect = { "en" })
        assertEquals("Xin chào", (c.result("Hello world") as TranslationResult.Translated).text)
    }

    // ---- Văn bản dài ----

    @Test
    fun longTextIsSplitIntoChunksTranslatedInOrderAndJoined() {
        val sentence = "The quick brown fox jumps over the lazy dog. "
        val text = sentence.repeat(100) // ~4500 ký tự
        val device = FakeEngine(EngineKind.ON_DEVICE) { EngineResult.Ok("[" + it.text.length + "]") }
        val c = coordinator(device, detect = { "en" })
        val r = c.result(text) as TranslationResult.Translated
        assertTrue(device.calls.size > 1)
        device.calls.forEach { assertTrue("đoạn quá dài: ${it.text.length}", it.text.length <= TranslationPolicy.MAX_CHARS) }
        assertEquals(device.calls.joinToString(" ") { "[" + it.text.length + "]" }, r.text)
    }

    @Test
    fun theTotalLengthIsCapped() {
        val text = "word ".repeat(5_000) // 25000 ký tự
        val device = FakeEngine(EngineKind.ON_DEVICE, ok(""))
        val c = coordinator(device, detect = { "en" })
        c.result(text)
        assertTrue("tổng chữ gửi dịch ${device.calls.sumOf { it.text.length }}", device.calls.sumOf { it.text.length } <= TranslationPolicy.MAX_TOTAL_CHARS)
    }

    @Test
    fun aMidTextFailureStopsTheWholeResult() {
        val text = "The quick brown fox jumps over the lazy dog. ".repeat(100)
        val n = AtomicInteger()
        val device = FakeEngine(EngineKind.ON_DEVICE) { if (n.incrementAndGet() == 2) EngineResult.Failed("x") else EngineResult.Ok("ok") }
        val c = coordinator(device, detect = { "en" })
        assertTrue("không trả bản dịch cụt", c.result(text) is TranslationResult.Failed)
    }

    // ---- Đa luồng, hủy, đóng ----

    @Test
    fun identicalConcurrentRequestsShareOneEngineCall() {
        val gate = CountDownLatch(1)
        val device = FakeEngine(EngineKind.ON_DEVICE) {
            gate.await(5, TimeUnit.SECONDS)
            EngineResult.Ok("xong")
        }
        val pool = Executors.newFixedThreadPool(2).also { pools += it }
        val c = coordinator(device, detect = { "en" }, executor = pool)
        val a = c.submit("Hello world", cfg())
        val b = c.submit("Hello world", cfg())
        assertNull(a.peek())
        assertNull(b.peek())
        gate.countDown()
        assertEquals("xong", (a.await(5_000) as TranslationResult.Translated).text)
        assertEquals("xong", (b.await(5_000) as TranslationResult.Translated).text)
        assertEquals(1, device.calls.size)
    }

    @Test
    fun aCancelledTicketWakesTheWaiterImmediately() {
        val gate = CountDownLatch(1)
        val device = FakeEngine(EngineKind.ON_DEVICE) {
            gate.await(5, TimeUnit.SECONDS)
            EngineResult.Ok("xong")
        }
        val pool = Executors.newFixedThreadPool(2).also { pools += it }
        val c = coordinator(device, detect = { "en" }, executor = pool)
        val ticket = c.submit("Hello world", cfg())
        var waited: TranslationResult? = null
        val started = System.nanoTime()
        val waiter = Thread { waited = ticket.await(10_000) }
        waiter.start()
        Thread.sleep(100)
        ticket.cancel()
        waiter.join(3_000)
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertEquals(TranslationResult.Cancelled, waited)
        assertTrue("phải thức dậy ngay, không chờ hết giờ ($elapsedMs ms)", elapsedMs < 3_000)
        assertEquals(TranslationResult.Cancelled, ticket.peek())
        gate.countDown()
    }

    @Test
    fun onDoneIsNotCalledForACancelledTicketButIsForOthers() {
        val gate = CountDownLatch(1)
        val device = FakeEngine(EngineKind.ON_DEVICE) {
            gate.await(5, TimeUnit.SECONDS)
            EngineResult.Ok("xong")
        }
        val pool = Executors.newFixedThreadPool(2).also { pools += it }
        val c = coordinator(device, detect = { "en" }, executor = pool)
        val a = c.submit("Hello world", cfg())
        val b = c.submit("Hello world", cfg())
        val calledA = CountDownLatch(1)
        val calledB = CountDownLatch(1)
        a.onDone { calledA.countDown() }
        b.onDone { calledB.countDown() }
        a.cancel()
        gate.countDown()
        assertTrue("vé còn lại phải được báo", calledB.await(5, TimeUnit.SECONDS))
        assertFalse("vé đã hủy không được báo", calledA.await(300, TimeUnit.MILLISECONDS))
    }

    @Test
    fun aQueuedJobWithoutAnyWaiterIsDroppedWithoutCallingTheEngine() {
        val gate = CountDownLatch(1)
        val first = CountDownLatch(1)
        val device = FakeEngine(EngineKind.ON_DEVICE) {
            if (it.text == "Hello first") {
                first.countDown()
                gate.await(5, TimeUnit.SECONDS)
            }
            EngineResult.Ok("ok")
        }
        val pool = Executors.newSingleThreadExecutor().also { pools += it }
        val c = coordinator(device, detect = { "en" }, executor = pool)
        val running = c.submit("Hello first", cfg())
        assertTrue(first.await(5, TimeUnit.SECONDS))
        val dropped = c.submit("Hello second", cfg())
        dropped.cancel() // người dùng đã vuốt đi: không còn ai chờ
        val last = c.submit("Hello third", cfg())
        gate.countDown()
        assertNotNull(running.await(5_000))
        assertNotNull(last.await(5_000))
        assertEquals(listOf("Hello first", "Hello third"), device.calls.map { it.text })
    }

    @Test
    fun aJobStillHasItsResultWhenOneOfTwoWaitersCancels() {
        val gate = CountDownLatch(1)
        val device = FakeEngine(EngineKind.ON_DEVICE) {
            gate.await(5, TimeUnit.SECONDS)
            EngineResult.Ok("xong")
        }
        val pool = Executors.newFixedThreadPool(2).also { pools += it }
        val c = coordinator(device, detect = { "en" }, executor = pool)
        val a = c.submit("Hello world", cfg())
        val b = c.submit("Hello world", cfg())
        a.cancel()
        gate.countDown()
        assertEquals("xong", (b.await(5_000) as TranslationResult.Translated).text)
    }

    @Test
    fun closeCancelsPendingJobsClearsTheCacheAndRejectsNewWork() {
        val cache = TranslationCache()
        val device = FakeEngine(EngineKind.ON_DEVICE, ok())
        val c = coordinator(device, detect = { "en" }, cache = cache)
        c.result("Hello world")
        assertEquals(1, cache.size)
        c.close()
        assertEquals("nội dung màn hình phải bị xóa khỏi RAM", 0, cache.size)
        assertEquals(TranslationResult.Cancelled, c.submit("Hello again", cfg()).peek())
        c.close() // gọi lần hai không sao
    }

    @Test
    fun aFullQueueFailsFastInsteadOfPilingUp() {
        val rejecting = object : AbstractExecutorService() {
            override fun execute(command: Runnable) {
                throw RejectedExecutionException()
            }

            override fun shutdown() = Unit
            override fun shutdownNow(): MutableList<Runnable> = mutableListOf()
            override fun isShutdown() = false
            override fun isTerminated() = false
            override fun awaitTermination(timeout: Long, unit: TimeUnit) = true
        }
        val c = coordinator(FakeEngine(EngineKind.ON_DEVICE, ok()), detect = { "en" }, executor = rejecting)
        assertEquals(TranslationResult.Failed("busy"), c.submit("Hello world", cfg()).peek())
    }

    // ---- Bộ đếm phụ ----

    @Test
    fun rateLimiterUsesASlidingWindow() {
        var t = 0L
        val limiter = RateLimiter(3, 1_000L) { t }
        assertTrue(limiter.tryAcquire())
        t = 400
        assertTrue(limiter.tryAcquire())
        t = 800
        assertTrue(limiter.tryAcquire())
        assertFalse(limiter.tryAcquire())
        t = 1_000 // lần đầu (t=0) rời cửa sổ
        assertTrue(limiter.tryAcquire())
        assertFalse(limiter.tryAcquire())
    }

    @Test
    fun failureBackoffDoublesUpToTheCap() {
        var t = 0L
        val backoff = FailureBackoff(baseMs = 3_000, maxMs = 60_000) { t }
        assertFalse(backoff.isPaused())
        val expected = listOf(3_000L, 6_000L, 12_000L, 24_000L, 48_000L, 60_000L, 60_000L)
        for (rest in expected) {
            backoff.onFailure()
            assertTrue(backoff.isPaused())
            t += rest - 1
            assertTrue("còn nghỉ $rest ms", backoff.isPaused())
            t += 1
            assertFalse("hết nghỉ sau $rest ms", backoff.isPaused())
        }
        backoff.onFailure()
        backoff.onSuccess()
        assertFalse(backoff.isPaused())
        backoff.onFailure()
        t += 3_000
        assertFalse("sau khi thành công, lỗi tiếp theo chỉ nghỉ 3 giây", backoff.isPaused())
    }

    @Test
    fun modePrefsRoundTripAndFallBackToTheSafestMode() {
        for (mode in TranslationEngineMode.entries) assertEquals(mode, TranslationEngineMode.fromPref(mode.pref))
        for (bad in listOf(-1, 4, 99, Int.MIN_VALUE)) assertEquals(TranslationEngineMode.ON_DEVICE_ONLY, TranslationEngineMode.fromPref(bad))
        for (mode in TranslationReadMode.entries) assertEquals(mode, TranslationReadMode.fromPref(mode.pref))
        assertEquals(TranslationReadMode.TRANSLATION_ONLY, TranslationReadMode.fromPref(7))
        assertEquals(TranslationEngineMode.ON_DEVICE_ONLY, TranslationEngineMode.entries.first())
    }

    @Test
    fun chainsFollowTheModeAndNeverIncludeTheCloudWithoutPermission() {
        for (mode in TranslationEngineMode.entries) {
            assertFalse("$mode có đám mây khi chưa cho phép", EngineKind.CLOUD in mode.chain(false))
        }
        assertTrue(TranslationEngineMode.CLOUD_ONLY.chain(false).isEmpty())
        assertEquals(listOf(EngineKind.ON_DEVICE), TranslationEngineMode.ON_DEVICE_ONLY.chain(true))
        assertEquals(listOf(EngineKind.ON_DEVICE, EngineKind.CLOUD), TranslationEngineMode.ON_DEVICE_THEN_CLOUD.chain(true))
        assertEquals(listOf(EngineKind.CLOUD, EngineKind.ON_DEVICE), TranslationEngineMode.CLOUD_THEN_ON_DEVICE.chain(true))
        assertEquals(listOf(EngineKind.CLOUD), TranslationEngineMode.CLOUD_ONLY.chain(true))
    }
}

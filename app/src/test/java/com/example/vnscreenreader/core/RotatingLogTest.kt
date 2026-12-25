package com.example.vnscreenreader.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Bộ ghi nhật ký xoay vòng: định dạng, bỏ lặp, giới hạn dung lượng, đa luồng, lỗi sập, tệp zip. Chạy trên JVM, không cần Android. */
class RotatingLogTest {
    private val zone = ZoneId.of("Asia/Ho_Chi_Minh")
    private val epoch = Instant.parse("2026-12-23T00:00:00.005Z").toEpochMilli()
    private val header = Regex("""^\d{4}-\d\d-\d\d \d\d:\d\d:\d\d\.\d{3}\+07:00 [DIWEF]/[^ ]+: .*$""")

    private fun dir(): File = Files.createTempDirectory("rlog").toFile()

    private fun logger(dir: File, maxEarly: Int = 200): RotatingLogger =
        RotatingLogger(clock = { epoch }, zone = { zone }, maxEarly = maxEarly).also { it.attachIfAbsent { RotatingLogStore(dir) } }

    private fun all(dir: File): String = dir.listFiles().orEmpty().sortedBy { it.name }.joinToString("") { it.readText() }

    // ---- định dạng ----

    @Test
    fun aLineCarriesLocalTimeWithOffsetLevelAndTag() {
        assertEquals("2026-12-23 07:00:00.005+07:00 W/NET: mất mạng", LogFormat.line(epoch, zone, LogLevel.WARN, "NET", "mất mạng"))
    }

    @Test
    fun anOversizedRecordIsCut() {
        val record = LogFormat.record(epoch, zone, LogLevel.ERROR, "X", "a".repeat(LogFormat.MAX_RECORD + 10))
        assertTrue(record.endsWith("\n    [đã cắt bớt]"))
        assertTrue(record.length <= LogFormat.MAX_RECORD + 20)
    }

    @Test
    fun aStackTraceHasEveryFrameTheCauseAndSuppressedAndMasksMessages() {
        val root = IllegalArgumentException("password=hunter2abc")
        val top = IllegalStateException("hỏng", root)
        top.addSuppressed(RuntimeException("đóng tệp lỗi"))
        val text = LogFormat.stackTrace(top)

        assertTrue(text, text.startsWith("    java.lang.IllegalStateException: hỏng"))
        assertTrue(text, text.contains("Caused by: java.lang.IllegalArgumentException: password=<secret>"))
        assertTrue(text, text.contains("Suppressed: java.lang.RuntimeException: đóng tệp lỗi"))
        assertFalse(text, text.contains("hunter2abc"))
        val first = top.stackTrace.first()
        assertTrue(text, text.contains("    at ${first.className}.${first.methodName}("))
        assertTrue("phải có MỌI khung ngăn xếp", text.lines().count { it.trimStart().startsWith("at ") } >= top.stackTrace.size + root.stackTrace.size)
    }

    @Test
    fun aCircularCauseEndsInsteadOfLoopingForever() {
        val a = RuntimeException("a")
        val b = RuntimeException("b", a)
        a.initCause(b)
        assertTrue(LogFormat.stackTrace(a).contains("[cause lặp vòng]"))
    }

    @Test
    fun aVeryDeepCauseChainIsBounded() {
        var error: Throwable = RuntimeException("đáy")
        repeat(100) { error = RuntimeException("tầng $it", error) }
        assertTrue(LogFormat.stackTrace(error).contains("[quá nhiều tầng cause]"))
    }

    // ---- bỏ lặp ----

    @Test
    fun identicalConsecutiveInfoLinesAreCountedNotRepeated() {
        val dedup = LogDeduplicator()
        assertEquals(emptyList<String>(), dedup.admit(LogLevel.INFO, "a", 0))
        assertNull(dedup.admit(LogLevel.INFO, "a", 1))
        assertNull(dedup.admit(LogLevel.INFO, "a", 2))
        assertEquals(listOf("dòng trên lặp thêm 2 lần"), dedup.admit(LogLevel.INFO, "b", 3))
        assertEquals("xen giữa thì ghi lại", emptyList<String>(), dedup.admit(LogLevel.INFO, "a", 4))
    }

    @Test
    fun theSameWarningIsThrottledEvenWhenOtherLinesSitInBetween() {
        val dedup = LogDeduplicator(windowMs = 60_000)
        assertEquals(emptyList<String>(), dedup.admit(LogLevel.WARN, "w", 0))
        assertEquals(emptyList<String>(), dedup.admit(LogLevel.INFO, "i", 10))
        assertNull(dedup.admit(LogLevel.WARN, "w", 1_000))
        assertEquals(listOf("lỗi ngay dưới đã bị bỏ qua 1 lần vì lặp"), dedup.admit(LogLevel.WARN, "w", 61_000))
    }

    @Test
    fun aClockThatJumpsBackwardsDoesNotSwallowErrors() {
        val dedup = LogDeduplicator()
        dedup.admit(LogLevel.ERROR, "e", 100_000)
        assertEquals(emptyList<String>(), dedup.admit(LogLevel.ERROR, "e", 5_000))
    }

    @Test
    fun drainReportsWhatWasStillPendingOnce() {
        val dedup = LogDeduplicator()
        dedup.admit(LogLevel.ERROR, "E/X: hỏng", 0)
        dedup.admit(LogLevel.ERROR, "E/X: hỏng", 1)
        assertEquals(listOf("đã bỏ qua 1 lần lặp của: E/X: hỏng"), dedup.drain())
        assertEquals(emptyList<String>(), dedup.drain())
    }

    @Test
    fun measurementsDoNotMakeTwoIdenticalErrorsLookDifferent() {
        val a = LogDeduplicator.key(LogLevel.WARN, "CLOUD", "op=x ms=120 result=network")
        val b = LogDeduplicator.key(LogLevel.WARN, "CLOUD", "op=x ms=7 result=network")
        assertEquals(a, b)
        assertNotEquals(LogDeduplicator.key(LogLevel.INFO, "CLOUD", "ms=120"), LogDeduplicator.key(LogLevel.INFO, "CLOUD", "ms=7"))
        assertNotEquals(a, LogDeduplicator.key(LogLevel.ERROR, "CLOUD", "op=x ms=1 result=network"))
    }

    @Test
    fun longKeysStayShortButDistinct() {
        val one = LogDeduplicator.key(LogLevel.ERROR, "T", "x".repeat(1_000) + "1")
        val two = LogDeduplicator.key(LogLevel.ERROR, "T", "x".repeat(1_000) + "2")
        assertTrue(one.length < 250)
        assertNotEquals(one, two)
    }

    // ---- kho tệp ----

    @Test
    fun theStoreNeverExceedsItsLimitAndDropsTheOldest() {
        val dir = dir()
        val store = RotatingLogStore(dir, maxTotalBytes = 1_000, segmentBytes = 200)
        for (i in 0 until 100) {
            store.append("line-%03d-xxxxxxxxxxxx".format(i))
            assertTrue("lần $i: ${store.sizeBytes()}", store.sizeBytes() <= 1_000)
        }
        val text = store.tail(100_000)
        assertTrue(text.contains("line-099-"))
        assertFalse(text.contains("line-000-"))
        store.close()
    }

    @Test
    fun aRestartedProcessKeepsWritingIntoTheLastSegment() {
        val dir = dir()
        RotatingLogStore(dir).use { it.append("một") }
        RotatingLogStore(dir).use { it.append("hai") }
        assertEquals(1, dir.listFiles().orEmpty().size)
        assertEquals("một\nhai\n", all(dir))
    }

    @Test
    fun anOversizedRecordIsCutOnACharacterBoundary() {
        val dir = dir()
        RotatingLogStore(dir, maxTotalBytes = 100, segmentBytes = 9).use { it.append("ệệệệ") } // mỗi "ệ" dài 3 byte UTF-8
        assertEquals("ệệ\n", all(dir))
    }

    @Test
    fun theWholeLogPlusCrashReportsStaysBelowFifteenMegabytes() {
        val crashBytes = CrashLogLimits.MAX_CRASH_TOTAL_BYTES + CrashLogLimits.MAX_EVENTS_CHARS * 3L
        assertTrue(RotatingLogStore.MAX_TOTAL_BYTES + crashBytes <= 15_000_000L)
    }

    // ---- bộ ghi ----

    @Test
    fun linesLoggedBeforeTheDirectoryIsKnownAreWrittenFirstInOrderAndAreBounded() {
        val dir = dir()
        val logger = RotatingLogger(clock = { epoch }, zone = { zone }, maxEarly = 3)
        for (i in 1..5) logger.log(LogLevel.INFO, "EARLY", "dòng $i")
        logger.attachIfAbsent { RotatingLogStore(dir) }
        logger.log(LogLevel.INFO, "LATE", "dòng 6")
        assertTrue(logger.flush())
        val numbers = all(dir).lines().filter { it.isNotEmpty() }.map { it.substringAfterLast("dòng ") }
        assertEquals(listOf("3", "4", "5", "6"), numbers)
    }

    @Test
    fun secretsNeverReachTheFile() {
        val dir = dir()
        val logger = logger(dir)
        logger.log(LogLevel.INFO, "T", "password=abc123XYZ gửi tới user@example.com số 0912 345 678")
        logger.exception(LogLevel.ERROR, "T", RuntimeException("otp: 482913"), "ngoại lệ")
        logger.flush()
        val text = all(dir)
        for (secret in listOf("abc123XYZ", "user@example.com", "0912 345 678", "482913")) assertFalse(secret, text.contains(secret))
        assertTrue(text, text.contains("password=<secret>"))
    }

    @Test
    fun aFatalErrorIsOnDiskBeforeFatalReturns() {
        val dir = dir()
        val logger = logger(dir)
        logger.log(LogLevel.INFO, "T", "trước khi sập")
        logger.fatal("main", IllegalStateException("boom"))
        val text = all(dir) // không flush: tiến trình thật sẽ chết ngay sau đây
        assertTrue(text, text.contains("trước khi sập"))
        assertTrue(text, text.contains("F/CRASH: chưa xử lý ở luồng main"))
        assertTrue(text, text.contains("java.lang.IllegalStateException: boom"))
        assertTrue(text, text.contains("    at "))
    }

    @Test
    fun manyThreadsNeverInterleaveTheirLines() {
        val dir = dir()
        val logger = logger(dir)
        val threads = (0 until 4).map { t -> thread { repeat(200) { logger.log(LogLevel.INFO, "T$t", "n-$it") } } }
        threads.forEach { it.join(10_000) }
        assertTrue(logger.flush(10_000))
        val lines = all(dir).lines().filter { it.isNotEmpty() }
        assertEquals(800 - logger.droppedCount.toInt(), lines.size)
        lines.forEach { assertTrue("dòng hỏng: $it", header.matches(it)) }
    }

    private fun unzip(bytes: ByteArray): Map<String, String> {
        val entries = LinkedHashMap<String, String>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                entries[entry.name] = zip.readBytes().toString(Charsets.UTF_8)
            }
        }
        return entries
    }

    @Test
    fun theZipHoldsTheExtrasEverySegmentAndThePendingRepeatCount() {
        val dir = dir()
        val logger = logger(dir)
        logger.log(LogLevel.WARN, "NET", "mất mạng")
        logger.log(LogLevel.WARN, "NET", "mất mạng")
        val out = ByteArrayOutputStream()
        logger.exportZip(out, listOf("thong-tin.txt" to "app: 1"))
        val entries = unzip(out.toByteArray())
        assertEquals(listOf("thong-tin.txt", "nhat-ky/log-000001.txt"), entries.keys.toList())
        assertEquals("app: 1", entries["thong-tin.txt"])
        val log = entries.getValue("nhat-ky/log-000001.txt")
        assertTrue(log, log.contains("W/NET: mất mạng"))
        assertTrue(log, log.contains("đã bỏ qua 1 lần lặp của: W/NET: mất mạng"))
    }

    @Test
    fun clearRemovesEverythingAndLoggingContinues() {
        val dir = dir()
        val logger = logger(dir)
        logger.log(LogLevel.INFO, "T", "cũ")
        logger.flush()
        logger.clear()
        assertEquals(0L, logger.sizeBytes())
        logger.log(LogLevel.INFO, "T", "mới")
        logger.flush()
        assertFalse(all(dir).contains("cũ"))
        assertTrue(all(dir).contains("mới"))
    }

    @Test
    fun clearingDoesNotStrandSomeoneWaitingForTheQueue() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val blockOnce = java.util.concurrent.atomic.AtomicBoolean(true)
        val logger = RotatingLogger(clock = { epoch }, zone = {
            if (Thread.currentThread().name == "app-log" && blockOnce.getAndSet(false)) {
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
            }
            zone
        })
        logger.attachIfAbsent { RotatingLogStore(dir()) }
        logger.log(LogLevel.INFO, "A", "đang ghi dở")
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        logger.log(LogLevel.INFO, "A", "còn trong hàng đợi")
        var flushed = false
        val waiter = thread { flushed = logger.flush(5_000) }
        Thread.sleep(150) // để lệnh flush kịp vào hàng đợi
        val clearer = thread { logger.clear() }
        Thread.sleep(150)
        release.countDown()
        waiter.join(8_000)
        clearer.join(8_000)
        assertFalse(waiter.isAlive)
        assertFalse(clearer.isAlive)
        assertTrue("người đang đợi flush không được bị bỏ rơi", flushed)
    }

    @Test
    fun storageThatCannotBeWrittenNeverThrows() {
        val notADirectory = File.createTempFile("rlog", ".txt")
        val logger = logger(notADirectory)
        logger.log(LogLevel.WARN, "T", "x")
        logger.fatal("main", RuntimeException("y"))
        logger.flush()
        assertTrue(logger.droppedCount >= 1)
        assertEquals("", logger.tail(100))
        val out = ByteArrayOutputStream()
        logger.exportZip(out, listOf("thong-tin.txt" to "vẫn xuất được"))
        assertEquals(listOf("thong-tin.txt"), unzip(out.toByteArray()).keys.toList())
    }

    @Test
    fun theDigestKeepsAnOldWarningThatTheTailNoLongerHolds() {
        val dir = dir()
        val logger = logger(dir)
        logger.log(LogLevel.WARN, "NET", "cảnh-báo-cũ")
        for (i in 0 until 500) logger.log(LogLevel.INFO, "GESTURE", "vuốt-$i")
        val digest = logger.digest(3_000)
        assertTrue(digest.length <= 3_000)
        assertTrue(digest, digest.contains("cảnh-báo-cũ"))
        assertTrue(digest, digest.contains("vuốt-499"))
    }
}

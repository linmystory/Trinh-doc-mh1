package com.example.vnscreenreader.core

import java.io.File
import java.nio.file.Files
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Mặt tiền [Diag] và các hàm thuần của [DiagFormat]: cắt đuôi, mô tả lỗi, gộp bản chép (bản ghi quan trọng cũ + đoạn mới nhất). */
class DiagLogTest {
    private val zone = ZoneId.of("Asia/Ho_Chi_Minh")

    private fun tmpDir(): File = Files.createTempDirectory("diag").toFile()

    private fun line(ms: Long, tag: String, msg: String, level: LogLevel = LogLevel.INFO) = LogFormat.line(ms, zone, level, tag, msg)

    private fun joined(lines: List<String>) = lines.joinToString(separator = "\n", postfix = "\n")

    // ---- Diag ----

    @Test
    fun diag_disabledDoesNotEvaluateTheMessage() {
        Diag.enabled = false
        var evaluated = false
        Diag.log("T") { evaluated = true; "x" }
        assertFalse(evaluated)
        Diag.enabled = true
    }

    @Test
    fun diag_aMessageThatThrowsNeverReachesTheCaller() {
        Diag.enabled = true
        Diag.log("T") { error("boom") }
    }

    @Test
    fun diag_initThenLogReachesTheDigestAndClearEmptiesIt() {
        // Đường đi thật của đối tượng toàn cục: init → log → luồng nền → tệp → digest → clear. Gắn thư mục là MỘT lần cho cả JVM kiểm thử (lần đầu
        // thắng) nên bài này chỉ dựa vào chính Diag. Dấu nhận biết chỉ gồm chữ cái vì chuỗi số dài bị che.
        Diag.enabled = true
        Diag.init(tmpDir())
        val marker = "dấu-" + (1..12).map { ('a'..'z').random() }.joinToString("")
        Diag.log("E2E") { marker }
        val before = Diag.digest(1_000_000)
        assertTrue(before, before.contains(" I/E2E: $marker"))
        assertTrue(Diag.digest(60).length <= 60)
        assertTrue(Diag.sizeBytes() > 0)
        Diag.clear()
        assertFalse(Diag.digest(1_000_000).contains(marker))
    }

    @Test
    fun diag_levelFollowsTheTag() {
        assertEquals(LogLevel.FATAL, Diag.levelFor("CRASH"))
        assertEquals(LogLevel.ERROR, Diag.levelFor("ERROR"))
        for (tag in listOf("STALL", "EXIT", "NET")) assertEquals(tag, LogLevel.WARN, Diag.levelFor(tag))
        assertEquals(LogLevel.INFO, Diag.levelFor("GESTURE"))
    }

    @Test
    fun diag_removesOnlyTheTwoLegacyFilesNextToTheNewDirectory() {
        val parent = tmpDir()
        val legacy = listOf(File(parent, StoragePolicy.DIAG_FILE), File(parent, "diag_events.log"))
        val other = File(parent, "settings.xml")
        (legacy + other).forEach { it.writeText("x") }
        Diag.removeLegacyLogs(File(parent, StoragePolicy.LOG_DIR))
        legacy.forEach { assertFalse(it.name, it.exists()) }
        assertTrue(other.exists())
    }

    // ---- tail ----

    @Test
    fun tail_keepsWholeTextWhenShortEnough() {
        assertEquals("a\nb\n", DiagFormat.tail("a\nb\n", 4))
        assertEquals("a\nb\n", DiagFormat.tail("a\nb\n", 100))
        assertEquals("", DiagFormat.tail("", 0))
    }

    @Test
    fun tail_dropsTheHalfCutFirstLine() {
        // 12 ký tự, giữ 6 cuối = "b\nccc\n": dòng "b" bị cụt nên bỏ, còn lại dòng đầy đủ.
        assertEquals("ccc\n", DiagFormat.tail("aaa\nbbb\nccc\n", 6))
    }

    @Test
    fun tail_keepsFirstLineWhenCutLandsOnLineBoundary() {
        assertEquals("ccc\n", DiagFormat.tail("aaa\nbbb\nccc\n", 4))
    }

    @Test
    fun tail_neverReturnsMoreThanRequestedAndToleratesNonPositive() {
        val text = (1..50).joinToString("") { "line-$it\n" }
        val cut = DiagFormat.tail(text, 40)
        assertTrue(cut.length <= 40)
        assertTrue(text.endsWith(cut))
        assertTrue(cut.startsWith("line-"))
        assertEquals("", DiagFormat.tail(text, 0))
        assertEquals("", DiagFormat.tail(text, -5))
    }

    @Test
    fun tail_withoutAnyLineBreakReturnsRawTail() {
        assertEquals("cdef", DiagFormat.tail("abcdef", 4))
    }

    // ---- Một dòng mô tả lỗi ----

    @Test
    fun exception_namesClassMessageAndTopFramesOnOneLine() {
        val e = IllegalStateException("SharedPreferences in credential encrypted storage\nare not available", RuntimeException("root"))
        val s = DiagFormat.exception(e)
        assertTrue(s, s.startsWith("java.lang.IllegalStateException: SharedPreferences in credential encrypted storage are not available"))
        assertFalse(s.contains('\n'))
        assertTrue(s, s.contains(" @ DiagLogTest.exception_namesClassMessageAndTopFramesOnOneLine(DiagLogTest.kt:"))
        assertTrue(s, s.endsWith(" | cause java.lang.RuntimeException"))
    }

    @Test
    fun exception_capsTheMessageAndTheNumberOfFrames() {
        val s = DiagFormat.exception(RuntimeException("x".repeat(500)))
        assertTrue(s, s.startsWith("java.lang.RuntimeException: " + "x".repeat(120) + " @ "))
        assertFalse(s.contains("x".repeat(121)))
        assertTrue("tối đa 4 khung ngăn xếp", " < ".toRegex().findAll(s).count() <= 3)
    }

    @Test
    fun exception_withoutMessageStackOrCauseIsJustTheClass() {
        val e = RuntimeException()
        e.stackTrace = emptyArray()
        assertEquals("java.lang.RuntimeException", DiagFormat.exception(e))
        val self = RuntimeException("m")
        self.stackTrace = emptyArray()
        assertEquals("java.lang.RuntimeException: m", DiagFormat.exception(self))
    }

    // ---- frames ----

    @Test
    fun framesJoinsTheTopFramesOnOneLine() {
        val stack = arrayOf(
            StackTraceElement("android.os.BinderProxy", "transactNative", "BinderProxy.java", -2),
            StackTraceElement("android.speech.tts.TextToSpeech", "speak", "TextToSpeech.java", 1000),
            StackTraceElement("com.example.vnscreenreader.core.VoiceEngine", "runSpeak", "VoiceEngine.kt", 536),
        )
        assertEquals(
            "BinderProxy.transactNative(BinderProxy.java:-2) < TextToSpeech.speak(TextToSpeech.java:1000)",
            DiagFormat.frames(stack, 2),
        )
        assertEquals(3, " < ".toRegex().findAll(DiagFormat.frames(stack + stack[0], 10)).count())
    }

    @Test
    fun framesHandlesEmptyStacksNonPositiveLimitsAndMissingFileNames() {
        assertEquals("(no stack)", DiagFormat.frames(emptyArray(), 5))
        assertEquals("(no stack)", DiagFormat.frames(arrayOf(StackTraceElement("a.B", "m", "B.java", 1)), 0))
        assertEquals("(no stack)", DiagFormat.frames(arrayOf(StackTraceElement("a.B", "m", "B.java", 1)), -1))
        assertEquals("B.m(?:7)", DiagFormat.frames(arrayOf(StackTraceElement("a.B", "m", null, 7)), 3))
    }

    // ---- bản ghi quan trọng ----

    @Test
    fun keyHeadersAreWarningsErrorsAndLifecycleTags() {
        assertEquals(true, DiagFormat.isKeyHeader(line(0L, "TTS", "ready")))
        assertEquals(true, DiagFormat.isKeyHeader(line(0L, "GESTURE", "x", LogLevel.WARN)))
        assertEquals(true, DiagFormat.isKeyHeader(line(0L, "ANYTHING", "x", LogLevel.FATAL)))
        assertEquals(false, DiagFormat.isKeyHeader(line(0L, "GESTURE", "swipe")))
        assertEquals("thẻ chỉ nằm trong nội dung, không phải thẻ", false, DiagFormat.isKeyHeader(line(0L, "MOVE", "TTS ready")))
        assertNull(DiagFormat.isKeyHeader("    at a.B.c(B.kt:1)"))
        assertNull(DiagFormat.isKeyHeader("# recent: all tags"))
        assertNull(DiagFormat.isKeyHeader(""))
    }

    @Test
    fun keyRecordsKeepTheirTraceLinesUpToALimitAndOnlyTheNewestThatFit() {
        val keys = KeyRecords(budget = 100_000, traceLines = 2)
        keys.offer(line(0L, "ERROR", "một", LogLevel.ERROR))
        keys.offer("    at a")
        keys.offer("    at b")
        keys.offer("    at c")
        keys.offer("    at d")
        keys.offer(line(1L, "GESTURE", "bỏ"))
        keys.offer("    dòng nối của bản ghi thường")
        keys.offer(line(2L, "TTS", "hai"))
        assertEquals(
            listOf(line(0L, "ERROR", "một", LogLevel.ERROR), "    at a", "    at b", "    …", line(2L, "TTS", "hai")),
            keys.finish().lines(),
        )

        val small = KeyRecords(budget = 80)
        repeat(10) { small.offer(line(it.toLong(), "TTS", "n-$it")) }
        val kept = small.finish().lines()
        assertTrue(kept.size in 1..2)
        assertEquals(line(9L, "TTS", "n-9"), kept.last())
    }

    // ---- compose ----

    private fun noise(from: Int, to: Int): List<String> = (from..to).map { line(100_000L + it, "GESTURE", "noise-$it") }

    private fun older(count: Int): List<String> = (1..count).map { line(1_000L * it, "SERVICE", "old-event-${"%03d".format(it)}") }

    @Test
    fun composeWithoutEventsIsJustTheTailOfEverything() {
        val all = joined(noise(1, 200))
        assertEquals(DiagFormat.tail(all, 1_000), DiagFormat.compose("", all, 1_000))
        assertEquals(DiagFormat.tail(all, 1_000), DiagFormat.compose("\n\n", all, 1_000))
    }

    @Test
    fun composeKeepsThePlainTailWhenEveryEventIsAlreadyInIt() {
        val events = listOf(line(500_000L, "TTS", "ready"), line(500_100L, "UNLOCK", "unlocked"))
        val all = joined(noise(1, 20) + events[0] + noise(21, 25) + events[1])
        val out = DiagFormat.compose(joined(events), all, 100_000)
        assertEquals(DiagFormat.tail(all, 100_000), out)
        assertFalse(out.contains("# lifecycle"))
    }

    @Test
    fun composeKeepsThePlainTailWhenTheEventIsInsideTheFullWindowEvenIfOutsideItsNewest60Percent() {
        // Dòng quan trọng nằm trong đoạn cuối ĐẦY ĐỦ thì phải trả đúng đoạn cuối đó: ghép "sự kiện cũ + 60% mới nhất" sẽ vừa lặp dòng, vừa mất 40% đoạn cuối.
        val event = line(500_000L, "TTS", "ready")
        val all = joined(noise(1, 300) + event + noise(301, 430))
        val max = 8_000
        val recentFull = DiagFormat.tail(all, max)
        val newest60 = DiagFormat.tail(all, max * 60 / 100)
        assertTrue("điều kiện của bài: dòng quan trọng nằm trong cửa sổ đầy đủ", recentFull.contains(event))
        assertFalse("điều kiện của bài: dòng quan trọng nằm ngoài 60% mới nhất", newest60.contains(event))

        val out = DiagFormat.compose(joined(listOf(event)), all, max)
        assertEquals(recentFull, out)
        assertFalse(out.contains("# lifecycle"))
        assertEquals("không lặp dòng", 1, out.lines().count { it == event })
    }

    @Test
    fun composePrependsOlderImportantLinesThatTheRecentPartNoLongerHolds() {
        val old = older(5)
        val noisy = noise(1, 400) // đẩy 5 dòng cũ ra khỏi đoạn cuối
        val all = joined(old + noisy)
        val max = 6_000
        val out = DiagFormat.compose(joined(old), all, max)

        assertTrue("không dài hơn giới hạn: ${out.length}", out.length <= max)
        assertTrue(out.startsWith("# lifecycle"))
        for (event in old) assertTrue("thiếu $event", out.contains(event))
        assertTrue("đoạn mới nhất phải kết thúc bằng dòng cuối của nhật ký", out.endsWith(noisy.last() + "\n"))
        val eventsHeader = out.indexOf("# lifecycle")
        val recentHeader = out.indexOf("# recent")
        assertTrue(recentHeader > eventsHeader)
        assertTrue("dòng cũ nằm giữa hai tiêu đề", out.indexOf(old.first()) in eventsHeader until recentHeader)
        assertTrue("dòng ồn nằm sau tiêu đề đoạn mới nhất", out.indexOf(noisy.last()) > recentHeader)
        assertFalse("dòng ồn cũ không được lẫn vào phần sự kiện", out.substring(eventsHeader, recentHeader).contains("noise-"))
    }

    @Test
    fun composeKeepsWholeStackTracesOfOlderErrors() {
        val error = line(1L, "ERROR", "ngoại lệ", LogLevel.ERROR) + "\n    java.lang.RuntimeException: x\n        at a.B.c(B.kt:1)"
        val all = joined(listOf(error) + noise(1, 400))
        val out = DiagFormat.compose(error, all, 3_000)
        assertTrue(out, out.contains(error))
    }

    @Test
    fun composeKeepsTheNewestOlderEventsWhenTheyDoNotAllFit() {
        val old = older(100)
        val all = joined(old + noise(1, 400))
        val out = DiagFormat.compose(joined(old), all, 2_000)
        assertTrue(out.length <= 2_000)
        assertTrue("giữ dòng cũ MỚI nhất", out.contains(old.last()))
        assertFalse("bỏ dòng cũ nhất khi hết chỗ", out.contains(old.first()))
        val kept = out.lines().filter { it.contains("SERVICE: old-event-") }
        assertTrue(kept.size in 2 until old.size)
        assertEquals(old.takeLast(kept.size), kept)
    }

    @Test
    fun composeNeverShowsALineTwice() {
        val old = older(30)
        val recentImportant = line(900_000L, "TTS", "recent-important")
        val all = joined(old + noise(1, 300) + recentImportant + noise(301, 305))
        val out = DiagFormat.compose(joined(old + recentImportant), all, 5_000)
        val lines = out.lines().filter { it.isNotEmpty() }
        assertEquals("có dòng bị lặp", lines.size, lines.toSet().size)
        assertEquals(1, lines.count { it.contains("recent-important") })
    }

    @Test
    fun composeFallsBackToThePlainTailWhenThereIsNoRoomForTheEventsSection() {
        val old = older(3)
        val all = joined(old + noise(1, 100))
        val out = DiagFormat.compose(joined(old), all, 100)
        assertEquals(DiagFormat.tail(all, 100), out)
        assertFalse(out.contains("# lifecycle"))
    }

    @Test
    fun composeNeverExceedsTheLimitForAnyBudget() {
        val old = older(40)
        val all = joined(old + noise(1, 300))
        val events = joined(old)
        for (max in listOf(0, 1, 10, 50, 91, 92, 100, 150, 300, 777, 1_000, 2_500, 5_000, 18_000, 100_000)) {
            val out = DiagFormat.compose(events, all, max)
            assertTrue("max=$max dài ${out.length}", out.length <= max)
        }
        assertEquals("", DiagFormat.compose(events, all, 0))
        assertEquals("", DiagFormat.compose(events, all, -10))
    }

    @Test
    fun composeSurvivesAHugeLimitWithoutOverflowing() {
        // Bản ghi khởi động chỉ còn trong danh sách quan trọng (đoạn gần đây không còn); giới hạn rất lớn không được làm phép nhân tràn số.
        val onlyInEvents = line(1L, "BOOT", "locked boot started")
        val all = joined(noise(1, 50))
        val out = DiagFormat.compose(joined(listOf(onlyInEvents)), all, Int.MAX_VALUE)
        assertTrue(out.startsWith("# lifecycle"))
        assertTrue(out.contains(onlyInEvents))
        for (row in noise(1, 50)) assertTrue("mất dòng cuối của nhật ký", out.contains(row))
        assertTrue(out.endsWith(noise(50, 50).single() + "\n"))
    }
}

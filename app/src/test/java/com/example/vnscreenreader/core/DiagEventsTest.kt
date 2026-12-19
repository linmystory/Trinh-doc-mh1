package com.example.vnscreenreader.core

import java.io.File
import java.nio.file.Files
import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Nhật ký sự kiện (tệp thứ hai chỉ giữ dòng quan trọng) và cách gộp nó vào bản chép qua clipboard. Lý do tồn tại: sau vài phút dùng, các dòng cử chỉ/di chuyển chiếm hết
 * tệp chính và đẩy mất dòng khởi động/mở khóa/giọng đọc, đúng những dòng cần để biết vì sao mất giọng.
 */
class DiagEventsTest {
    private fun tmp(): File = File.createTempFile("diag", ".log").also { it.delete() }

    private val direct = Executor { it.run() }

    private fun line(ms: Long, tag: String, msg: String) = DiagFormat.line(ms, tag, msg)

    private fun joined(lines: List<String>) = lines.joinToString(separator = "\n", postfix = "\n")

    // ---- tagOf / isImportantLine ----

    @Test
    fun tagOfReadsTheTagOfAWellFormedLine() {
        assertEquals("TTS", DiagFormat.tagOf(line(0L, "TTS", "ready gen=1")))
        assertEquals("LOCKED_BOOT", DiagFormat.tagOf(line(123_456_789L, "LOCKED_BOOT", "x")))
        assertEquals("STALL", DiagFormat.tagOf(line(0L, "STALL", "")))
        assertEquals("EXIT", DiagFormat.tagOf(line(0L, "EXIT", "   ")))
    }

    @Test
    fun tagOfAcceptsALineThatEndsRightAfterTheTag() {
        assertEquals("TTS", DiagFormat.tagOf("12-04 06:15:00.123 TTS"))
    }

    @Test
    fun tagOfRejectsMalformedLines() {
        assertNull(DiagFormat.tagOf(""))
        assertNull(DiagFormat.tagOf("TTS ready"))
        assertNull(DiagFormat.tagOf("12-04 06:15:00.123"))
        assertNull(DiagFormat.tagOf("12-04 06:15:00.123 "))
        assertNull("hai dấu cách liền nhau: không có thẻ", DiagFormat.tagOf("12-04 06:15:00.123  TTS"))
        assertNull("sai dạng thời gian", DiagFormat.tagOf("2026-12-04T06:15:00 TTS ready"))
        assertNull("dòng tiêu đề của bản chép", DiagFormat.tagOf("# lifecycle: important events older than the recent window"))
        assertNull(DiagFormat.tagOf("12/04 06:15:00.123 TTS ready"))
    }

    @Test
    fun theImportantTagsAreExactlyTheLifecycleAndFailureOnes() {
        assertEquals(
            setOf("APP", "BOOT", "SERVICE", "START", "SESSION", "UNLOCK", "LOCKED_BOOT", "SCREEN", "TTS", "MIC", "ERROR", "CRASH", "STALL", "EXIT"),
            DiagFormat.IMPORTANT_TAGS,
        )
        // Thẻ ồn (nhiều dòng mỗi giây) mà lọt vào đây thì tệp sự kiện cũng bị đẩy đầy như tệp chính, mất tác dụng.
        for (noisy in listOf("GESTURE", "MOVE", "COLLECT", "HOVER", "FOCUS", "TOUCH", "KEY", "EVENT")) {
            assertFalse("$noisy là thẻ ồn", noisy in DiagFormat.IMPORTANT_TAGS)
        }
    }

    @Test
    fun isImportantLineGoesByTheExactTag() {
        for (tag in DiagFormat.IMPORTANT_TAGS) assertTrue(tag, DiagFormat.isImportantLine(line(0L, tag, "x")))
        assertFalse(DiagFormat.isImportantLine(line(0L, "GESTURE", "swipe")))
        assertFalse(DiagFormat.isImportantLine(line(0L, "MOVE", "x")))
        assertFalse("tiền tố không đủ", DiagFormat.isImportantLine(line(0L, "TTSX", "x")))
        assertFalse("phân biệt hoa thường", DiagFormat.isImportantLine(line(0L, "tts", "x")))
        assertFalse(DiagFormat.isImportantLine("garbage"))
        assertFalse(DiagFormat.isImportantLine(""))
        assertFalse("thẻ chỉ nằm trong nội dung, không phải thẻ", DiagFormat.isImportantLine(line(0L, "MOVE", "TTS ready")))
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
        // Khi dòng quan trọng nằm trong đoạn cuối ĐẦY ĐỦ (đủ [max] ký tự) thì phải trả đúng đoạn cuối đó. Nếu cứ ghép "sự kiện cũ + 60% mới nhất" thì vừa
        // lặp một dòng đã có sẵn, vừa mất 40% đoạn cuối. Bài này đặt dòng quan trọng ở khoảng giữa 60% và 100% của cửa sổ để bắt đúng lỗi đó.
        val event = line(500_000L, "TTS", "ready")
        val all = joined(noise(1, 300) + event + noise(301, 430))
        val max = 6_000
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
        val noisy = noise(1, 400) // ~15 000 ký tự: đẩy 5 dòng cũ ra khỏi đoạn cuối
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
    fun composeKeepsTheNewestOlderEventsWhenTheyDoNotAllFit() {
        val old = older(100)
        val all = joined(old + noise(1, 400))
        val out = DiagFormat.compose(joined(old), all, 2_000)
        assertTrue(out.length <= 2_000)
        assertTrue("giữ dòng cũ MỚI nhất", out.contains(old.last()))
        assertFalse("bỏ dòng cũ nhất khi hết chỗ", out.contains(old.first()))
        // Các dòng sự kiện còn lại liền nhau, theo thứ tự thời gian, và là phần đuôi của danh sách.
        val kept = out.lines().filter { it.contains(" SERVICE old-event-") }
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
        // Tệp chính đã bị cắt bớt (giới hạn dung lượng) nên dòng khởi động chỉ còn trong tệp sự kiện; giới hạn rất lớn không được làm phép nhân tràn số.
        val onlyInEvents = line(1L, "BOOT", "locked boot started")
        val all = joined(noise(1, 50))
        val out = DiagFormat.compose(joined(listOf(onlyInEvents)), all, Int.MAX_VALUE)
        assertTrue(out.startsWith("# lifecycle"))
        assertTrue(out.contains(onlyInEvents))
        for (row in noise(1, 50)) assertTrue("mất dòng cuối của nhật ký chính", out.contains(row))
        assertTrue(out.endsWith(noise(50, 50).single() + "\n"))
    }

    @Test
    fun composeIgnoresBlankLinesInTheEventsFile() {
        val all = joined(noise(1, 10))
        assertEquals(DiagFormat.tail(all, 500), DiagFormat.compose("\n\n\n", all, 500))
    }

    // ---- DiagChannel: tệp sự kiện ----

    @Test
    fun channelSendsImportantLinesToBothFilesAndNoisyOnesOnlyToTheMainFile() {
        val main = tmp()
        val events = tmp()
        val ch = DiagChannel(direct)
        ch.attachIfAbsent(events = { DiagFile(events) }) { DiagFile(main) }
        val tts = line(1L, "TTS", "ready")
        val gesture = line(2L, "GESTURE", "swipe")
        val crash = line(3L, "CRASH", "boom")
        ch.post(tts)
        ch.post(gesture)
        ch.post(crash)
        assertEquals("$tts\n$gesture\n$crash\n", main.readText())
        assertEquals("$tts\n$crash\n", events.readText())
        assertNotNull(ch.eventsFile())
    }

    @Test
    fun channelFlushesTheEarlyLinesToBothFilesKeepingOnlyImportantOnesInTheEventsFile() {
        val main = tmp()
        val events = tmp()
        val ch = DiagChannel(direct)
        val boot = line(1L, "BOOT", "locked boot")
        val move = line(2L, "MOVE", "x")
        val unlock = line(3L, "UNLOCK", "unlocked")
        ch.post(boot)
        ch.post(move)
        ch.post(unlock)
        assertNull(ch.eventsFile())
        ch.attachIfAbsent(events = { DiagFile(events) }) { DiagFile(main) }
        assertEquals("$boot\n$move\n$unlock\n", main.readText())
        assertEquals("dòng quan trọng dồn từ giây đầu của tiến trình cũng vào tệp sự kiện", "$boot\n$unlock\n", events.readText())
        assertEquals(0, ch.pendingCount())
    }

    @Test
    fun channelWithoutAnEventsFileJustWritesTheMainFile() {
        val main = tmp()
        val ch = DiagChannel(direct)
        ch.attachIfAbsent { DiagFile(main) }
        val tts = line(1L, "TTS", "ready")
        ch.post(tts)
        ch.postNow(tts)
        assertNull(ch.eventsFile())
        assertEquals("$tts\n$tts\n", main.readText())
    }

    @Test
    fun channelCanGetItsEventsFileAfterTheMainOneButDoesNotReplayOldLines() {
        val main = tmp()
        val events = tmp()
        val ch = DiagChannel(direct)
        ch.attachIfAbsent { DiagFile(main) }
        val first = line(1L, "TTS", "before")
        val second = line(2L, "TTS", "after")
        ch.post(first)
        var mainFactoryCalled = false
        ch.attachIfAbsent(events = { DiagFile(events) }) { mainFactoryCalled = true; DiagFile(tmp()) }
        assertFalse("tệp chính đã có: không tạo lại", mainFactoryCalled)
        assertNotNull(ch.eventsFile())
        ch.post(second)
        assertEquals("$first\n$second\n", main.readText())
        assertEquals("$second\n", events.readText())
    }

    @Test
    fun channelTheFirstEventsFileWinsAndItsFactoryRunsOnce() {
        val main = tmp()
        val first = tmp()
        val second = tmp()
        val ch = DiagChannel(direct)
        var calls = 0
        ch.attachIfAbsent(events = { calls++; DiagFile(first) }) { DiagFile(main) }
        ch.attachIfAbsent(events = { calls++; DiagFile(second) }) { DiagFile(tmp()) }
        assertEquals(1, calls)
        ch.post(line(1L, "TTS", "x"))
        assertTrue(first.exists())
        assertFalse(second.exists())
    }

    @Test
    fun channelPostNowWritesImportantLinesToTheEventsFileOnTheCallingThread() {
        val main = tmp()
        val events = tmp()
        val queued = ArrayList<Runnable>()
        val ch = DiagChannel(Executor { queued += it })
        ch.attachIfAbsent(events = { DiagFile(events) }) { DiagFile(main) }
        val crash = line(1L, "CRASH", "fatal")
        val gesture = line(2L, "GESTURE", "swipe")
        ch.post(line(0L, "TTS", "queued-not-run"))
        ch.postNow(crash)
        ch.postNow(gesture)
        assertEquals("$crash\n$gesture\n", main.readText())
        assertEquals("dòng sập phải vào tệp sự kiện ngay, không chờ luồng nền", "$crash\n", events.readText())
        queued.forEach { it.run() }
    }

    @Test
    fun channelAnEventsFileThatCannotBeWrittenNeverThrowsAndNeverBlocksTheMainFile() {
        val brokenEvents = Files.createTempDirectory("diagevents").toFile() // thư mục: ghi nối ném IOException
        val main = tmp()
        val ch = DiagChannel(direct)
        val early = line(1L, "BOOT", "early")
        ch.post(early)
        ch.attachIfAbsent(events = { DiagFile(brokenEvents) }) { DiagFile(main) }
        val live = line(2L, "TTS", "live")
        val now = line(3L, "CRASH", "now")
        ch.post(live)
        ch.postNow(now)
        assertEquals("$early\n$live\n$now\n", main.readText())
        assertTrue(brokenEvents.isDirectory)
    }

    // ---- Diag.eventsFileFor / textForCopy / clear ----

    @Test
    fun eventsFileSitsNextToTheLogAndIsNamedAfterIt() {
        val dir = Files.createTempDirectory("diagname").toFile()
        assertEquals(File(dir, "diag_events.log"), Diag.eventsFileFor(File(dir, "diag.log")))
        assertEquals(File(dir, "diag_events"), Diag.eventsFileFor(File(dir, "diag")))
        assertEquals(File(dir, "a.b_events.log"), Diag.eventsFileFor(File(dir, "a.b.log")))
        assertEquals(File(dir, ".hidden_events"), Diag.eventsFileFor(File(dir, ".hidden")))
        assertEquals("tên thật dùng trong ứng dụng", "diag_events.log", Diag.eventsFileFor(File(dir, StoragePolicy.DIAG_FILE)).name)
        assertEquals("cùng thư mục (bộ nhớ bảo vệ theo thiết bị)", dir.absoluteFile, Diag.eventsFileFor(File(dir, "diag.log")).parentFile)
    }

    private fun waitFor(timeoutMs: Long = 5_000, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return true
            Thread.sleep(10)
        }
        return condition()
    }

    @Test
    fun diagTextForCopyCarriesALoggedImportantLineAndRespectsTheLimitAndClearEmptiesBothFiles() {
        // Đường đi thật của đối tượng toàn cục: init → log (thẻ quan trọng, vào cả hai tệp) → textForCopy → clear. Việc gắn tệp là MỘT lần cho cả JVM kiểm thử (lần đầu
        // thắng) nên bài này chỉ dựa vào chính Diag, không giả định tệp nào đang được gắn.
        Diag.enabled = true
        Diag.init(tmp())
        val stamp = System.nanoTime()
        val marker = "copy-marker-$stamp"
        val barrier = "copy-barrier-$stamp"
        Diag.log("TTS") { marker }
        // Dòng ồn chỉ vào tệp chính: luồng ghi nền chạy tuần tự nên khi nó hiện ra thì việc ghi dòng quan trọng ở trên (cả hai tệp) đã xong hẳn, không còn lệnh ghi nào chờ để
        // "sống lại" tệp sau khi xóa.
        Diag.log("GESTURE") { barrier }
        assertTrue(Diag.text(), waitFor { Diag.text().contains(" GESTURE $barrier") })
        assertTrue(Diag.textForCopy(1_000_000), Diag.textForCopy(1_000_000).contains(" TTS $marker"))
        assertTrue(Diag.textForCopy(60).length <= 60)
        assertEquals("", Diag.textForCopy(0))

        Diag.clear()
        val after = Diag.textForCopy(1_000_000)
        assertFalse("sau khi xóa không còn dòng nào, kể cả ở tệp sự kiện: $after", after.contains(marker) || after.contains(barrier))
    }

    @Test
    fun diagTextForCopyNeverThrowsWhateverTheSinkState() {
        Diag.textForCopy(0)
        Diag.textForCopy(10)
        Diag.textForCopy(Int.MAX_VALUE)
    }
}

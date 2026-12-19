package com.example.vnscreenreader.core

import java.io.File
import java.nio.file.Files
import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagLogTest {
    private fun tmp(): File = File.createTempFile("diag", ".log").also { it.delete() }

    @Test
    fun format_singleLine_andCapped() {
        val l = DiagFormat.line(0L, "MOVE", "a\nb\r" + "x".repeat(1000))
        assertFalse(l.contains('\n'))
        assertTrue(l.contains(" MOVE a b"))
        assertTrue(l.length < 450)
    }

    @Test
    fun file_appendsReadsCountsAndClears() {
        val f = DiagFile(tmp())
        f.append("one"); f.append("two")
        assertEquals("one\ntwo\n", f.readAll())
        assertEquals(2, f.lineCount())
        f.clear()
        assertEquals("", f.readAll())
        assertEquals(0, f.lineCount())
    }

    @Test
    fun file_trimsToLastHalfOnLineBoundary() {
        val f = DiagFile(tmp(), maxBytes = 200)
        repeat(50) { f.append("line-$it-xxxxxxxx") }
        val text = f.readAll()
        assertTrue(text.length <= 200)
        assertTrue(text.trimEnd().endsWith("line-49-xxxxxxxx"))
        assertTrue(text.lines().filter { it.isNotEmpty() }.all { it.startsWith("line-") && it.endsWith("xxxxxxxx") })
    }

    @Test
    fun diag_disabledOrUninitialised_doesNotEvaluateMessage() {
        Diag.enabled = false
        var evaluated = false
        Diag.log("T") { evaluated = true; "x" }
        assertFalse(evaluated)
        Diag.enabled = true
    }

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

    // ---- Nhật ký ghi từ giây đầu của tiến trình: dòng trước khi có tệp được giữ rồi đổ sang tệp ----

    private val direct = Executor { it.run() }

    @Test
    fun channel_keepsLinesWrittenBeforeTheFileExistsAndFlushesThemFirstAndInOrder() {
        val ch = DiagChannel(direct)
        ch.post("a")
        ch.post("b")
        assertEquals(2, ch.pendingCount())
        assertEquals(null, ch.file())
        ch.attachIfAbsent { DiagFile(tmp()) }
        ch.post("c")
        assertEquals(0, ch.pendingCount())
        assertEquals("a\nb\nc\n", ch.file()!!.readAll())
    }

    @Test
    fun channel_earlyBufferIsBoundedAndDropsTheOldest() {
        val ch = DiagChannel(direct, maxEarly = 3)
        (1..5).forEach { ch.post("l$it") }
        assertEquals(3, ch.pendingCount())
        ch.attachIfAbsent { DiagFile(tmp()) }
        assertEquals("l3\nl4\nl5\n", ch.file()!!.readAll())
        // Không giữ gì khi giới hạn là 0 (không phình bộ nhớ).
        val none = DiagChannel(direct, maxEarly = 0)
        none.post("x")
        assertEquals(0, none.pendingCount())
    }

    @Test
    fun channel_theFirstFileWinsAndTheFactoryIsNotCalledAgain() {
        val ch = DiagChannel(direct)
        val first = tmp()
        ch.attachIfAbsent { DiagFile(first) }
        var called = false
        ch.attachIfAbsent { called = true; DiagFile(tmp()) }
        assertFalse(called)
        ch.post("x")
        assertEquals("x\n", first.readText())
    }

    @Test
    fun channel_postNowWritesOnTheCallingThreadWhileTheBackgroundQueueHasNotRun() {
        val queued = ArrayList<Runnable>()
        val ch = DiagChannel(Executor { queued += it })
        ch.attachIfAbsent { DiagFile(tmp()) }
        ch.post("queued") // chưa chạy vì luồng nền chưa được lượt
        ch.postNow("now") // ghi ngay: dùng cho lúc tiến trình sắp chết
        assertEquals("now\n", ch.file()!!.readAll())
        queued.forEach { it.run() }
        assertEquals("now\nqueued\n", ch.file()!!.readAll())
    }

    @Test
    fun channel_postNowBeforeTheFileExistsIsKeptForLater() {
        val ch = DiagChannel(direct)
        ch.postNow("crash-early")
        assertEquals(1, ch.pendingCount())
        ch.attachIfAbsent { DiagFile(tmp()) }
        assertEquals("crash-early\n", ch.file()!!.readAll())
    }

    @Test
    fun channel_aFileThatCannotBeWrittenNeverThrows() {
        // Đường dẫn là MỘT THƯ MỤC: ghi nối ném IOException; nơi ghi nhật ký phải nuốt lỗi (nó nằm trên đường rê tay và đường lỗi).
        val dir = Files.createTempDirectory("diagdir").toFile()
        val ch = DiagChannel(direct)
        ch.post("early")
        ch.attachIfAbsent { DiagFile(dir) }
        ch.post("x")
        ch.postNow("y")
        assertTrue(dir.isDirectory)
    }

    @Test
    fun file_appendAllWritesOneBlockInOrderAndStillTrims() {
        val f = DiagFile(tmp(), maxBytes = 100)
        f.appendAll(emptyList())
        assertEquals("", f.readAll())
        f.appendAll(listOf("one", "two"))
        assertEquals("one\ntwo\n", f.readAll())
        f.appendAll((1..30).map { "line-$it-xxxxxxxx" })
        val text = f.readAll()
        assertTrue(text.length <= 100)
        assertTrue(text.trimEnd().endsWith("line-30-xxxxxxxx"))
    }

    @Test
    fun diag_initThenLogReachesTheFileAndTheReaders() {
        // Nối cả đường đi thật của đối tượng toàn cục: init → log → luồng nền → tệp → text()/lineCount(). Việc gắn tệp là MỘT lần cho cả JVM kiểm thử (lần đầu
        // thắng) nên bài này đọc lại bằng chính Diag.text() thay vì giả định tệp nào đang được gắn.
        Diag.enabled = true
        Diag.init(tmp())
        Diag.log("E2E") { "end-to-end" }
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline && !Diag.text().contains(" E2E end-to-end")) Thread.sleep(20)
        assertTrue(Diag.text(), Diag.text().contains(" E2E end-to-end"))
        assertTrue(Diag.lineCount() >= 1)
        assertTrue(Diag.text(40).length <= 40)
    }

    @Test
    fun diag_aMessageThatThrowsNeverReachesTheCaller() {
        Diag.enabled = true
        Diag.log("T") { error("boom") }
        Diag.logNow("T") { throw IllegalStateException("boom") }
    }

    // ---- Một dòng mô tả lỗi cho nhật ký chẩn đoán ----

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

    @Test
    fun diag_readersNeverThrowWhateverTheSinkState() {
        // Không có sink (hoặc sink hỏng) thì các hàm đọc phải trả giá trị rỗng, không ném lỗi ra giao diện.
        Diag.text()
        Diag.text(10)
        assertTrue(Diag.lineCount() >= 0)
        Diag.clear()
    }
}

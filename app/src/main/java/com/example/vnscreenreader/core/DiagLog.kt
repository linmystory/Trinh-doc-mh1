package com.example.vnscreenreader.core

import java.io.File
import java.io.IOException
import java.io.OutputStream

/** Định dạng và lọc chữ cho nhật ký hoạt động. Thuần hàm. KHÔNG bao giờ nhận nội dung chữ trên màn hình, chỉ siêu dữ liệu. */
object DiagFormat {
    private const val MAX_MESSAGE = 120
    private const val MAX_FRAMES = 4

    /**
     * Mô tả một lỗi trên MỘT dòng: tên lớp, thông điệp (cắt [MAX_MESSAGE] ký tự), vài khung ngăn xếp đầu dạng `Lớp.hàm(tệp:dòng)` và tên lớp của nguyên nhân.
     * Ngăn xếp đầy đủ được ghi bằng [Diag.error]; hàm này dành cho dòng tóm tắt.
     */
    fun exception(error: Throwable): String {
        val out = StringBuilder(error.javaClass.name)
        val message = error.message?.replace('\n', ' ')?.replace('\r', ' ')?.trim()
        if (!message.isNullOrEmpty()) out.append(": ").append(message.take(MAX_MESSAGE))
        val frames = error.stackTrace.take(MAX_FRAMES)
        if (frames.isNotEmpty()) out.append(" @ ").append(frames.joinToString(" < ") { frame(it) })
        val cause = error.cause
        if (cause != null && cause !== error) out.append(" | cause ").append(cause.javaClass.name)
        return out.toString()
    }

    private fun frame(f: StackTraceElement): String =
        "${f.className.substringAfterLast('.')}.${f.methodName}(${f.fileName ?: "?"}:${f.lineNumber})"

    /**
     * Vài khung ngăn xếp đầu của một luồng trên MỘT dòng (`Lớp.hàm(tệp:dòng) < ...`), để nhật ký cho biết một luồng đang kẹt ở đâu (ví dụ trong lời gọi binder của
     * TextToSpeech). Chỉ có tên kỹ thuật, không có nội dung màn hình. Ngăn xếp rỗng cho "(no stack)".
     */
    fun frames(stack: Array<StackTraceElement>, max: Int): String {
        if (stack.isEmpty() || max <= 0) return "(no stack)"
        return stack.take(max).joinToString(" < ") { frame(it) }
    }

    /**
     * Giữ tối đa [maxChars] ký tự CUỐI của [text] và bỏ dòng bị cắt dở ở đầu (chỉ khi phía sau còn dòng đầy đủ).
     * Dùng khi chép nhật ký qua clipboard vì clipboard đi qua Binder nên có giới hạn dung lượng.
     */
    fun tail(text: String, maxChars: Int): String {
        if (text.length <= maxChars) return text
        val kept = text.takeLast(maxChars.coerceAtLeast(0))
        val start = text.length - kept.length
        if (start > 0 && text[start - 1] == '\n') return kept // điểm cắt trùng ranh giới dòng: không có dòng nào bị cụt
        val firstBreak = kept.indexOf('\n')
        return if (firstBreak in 0 until kept.length - 1) kept.substring(firstBreak + 1) else kept
    }

    private val HEADER = Regex("""^\d{4}-\d\d-\d\d \d\d:\d\d:\d\d\.\d{3}(?:Z|[+-]\d\d:\d\d) ([DIWEF])/(.*?): """)

    /** Thẻ "ít dòng nhưng quyết định": vòng đời tiến trình/dịch vụ/phiên, mở khóa, giọng đọc, treo, lý do tiến trình bị kết thúc. */
    private val KEY_TAGS = setOf("APP", "BOOT", "SERVICE", "START", "SESSION", "UNLOCK", "LOCKED_BOOT", "SCREEN", "TTS", "MIC", "STALL", "EXIT")

    /** null: không phải dòng đầu của bản ghi (dòng ngăn xếp nối tiếp); true: bản ghi quan trọng (cảnh báo, lỗi, vòng đời); false: bản ghi thường. */
    fun isKeyHeader(line: String): Boolean? {
        val match = HEADER.find(line) ?: return null
        val level = match.groupValues[1]
        return level == "W" || level == "E" || level == "F" || match.groupValues[2] in KEY_TAGS
    }

    private const val EVENTS_HEADER = "# lifecycle and errors older than the recent window"
    private const val RECENT_HEADER = "# recent: all tags, newest last"

    /** Phần trăm ngân sách dành cho đoạn mới nhất khi còn bản ghi quan trọng cũ cần chép. */
    private const val RECENT_SHARE_PERCENT = 60

    /**
     * Gộp để chép trong [maxChars] ký tự: đoạn MỚI NHẤT của [recent] cộng các bản ghi quan trọng cũ hơn trong [keyRecords] mà đoạn đó không còn chứa,
     * nhờ vậy lỗi và dòng khởi động/giọng đọc không bị hàng trăm dòng cử chỉ đẩy mất. Kết quả không bao giờ dài hơn [maxChars].
     */
    fun compose(keyRecords: String, recent: String, maxChars: Int): String {
        val full = tail(recent, maxChars)
        val records = splitRecords(keyRecords)
        if (records.isEmpty()) return full
        val fullLines = full.lineSequence().toHashSet()
        if (records.all { it.first() in fullLines }) return full
        // Tính bằng Long: maxChars lớn (Int.MAX_VALUE khi muốn chép hết) nhân 60 sẽ tràn số Int.
        val newest = tail(recent, (maxChars.toLong() * RECENT_SHARE_PERCENT / 100).toInt())
        val newestLines = newest.lineSequence().toHashSet()
        var budget = maxChars - (EVENTS_HEADER.length + RECENT_HEADER.length + 2) - newest.length
        val picked = ArrayDeque<String>()
        for (record in records.asReversed()) {
            if (record.first() in newestLines) continue
            val text = record.joinToString("\n")
            if (text.length + 1 > budget) break
            picked.addFirst(text)
            budget -= text.length + 1
        }
        if (picked.isEmpty()) return full
        return buildString {
            append(EVENTS_HEADER).append('\n')
            picked.forEach { append(it).append('\n') }
            append(RECENT_HEADER).append('\n')
            append(newest)
        }
    }

    /** Tách thành các bản ghi: dòng đầu (khớp khuôn) cùng các dòng nối tiếp của nó. */
    private fun splitRecords(text: String): List<List<String>> {
        val records = ArrayList<MutableList<String>>()
        for (line in text.lineSequence()) {
            if (line.isEmpty()) continue
            if (isKeyHeader(line) != null) records.add(mutableListOf(line)) else records.lastOrNull()?.add(line)
        }
        return records
    }
}

/** Gom bản ghi quan trọng khi đi qua cả kho: chỉ giữ những bản mới nhất vừa [budget] ký tự, mỗi bản tối đa [traceLines] dòng ngăn xếp. */
class KeyRecords(private val budget: Int, private val traceLines: Int = 8) {
    private val done = ArrayDeque<String>()
    private var doneLength = 0L
    private var current: StringBuilder? = null
    private var continuation = 0

    fun offer(line: String) {
        when (DiagFormat.isKeyHeader(line)) {
            true -> {
                seal()
                current = StringBuilder(line)
                continuation = 0
            }
            false -> seal()
            null -> {
                val record = current ?: return
                if (continuation < traceLines) {
                    record.append('\n').append(line)
                } else if (continuation == traceLines) {
                    record.append("\n    …")
                }
                continuation++
            }
        }
    }

    /** Các bản ghi giữ được, cũ trước, ngăn nhau bằng xuống dòng. */
    fun finish(): String {
        seal()
        return done.joinToString("\n")
    }

    private fun seal() {
        val record = current ?: return
        current = null
        done.addLast(record.toString())
        doneLength += record.length + 1
        while (done.size > 1 && doneLength > budget) doneLength -= done.removeFirst().length + 1
    }
}

/**
 * Nhật ký hoạt động tự động (mặc định BẬT, tắt được trong Cài đặt). Ghi trên luồng nền riêng vào bộ nhớ riêng của ứng dụng, tối đa 15 MB
 * ([RotatingLogStore]); thông điệp chỉ được tạo khi đang bật và được che dữ liệu nhạy cảm trước khi ghi. Không gửi đi đâu: người dùng tự chép
 * hoặc lưu tệp zip. Dòng ghi trước khi gắn thư mục được giữ trong bộ nhớ rồi ghi ra sau.
 */
object Diag {
    @Volatile var enabled: Boolean = true

    private val logger = RotatingLogger()

    /** Gắn thư mục nhật ký (lần đầu thắng, gọi lại vô hại) và dọn hai tệp nhật ký của bản cũ. */
    fun init(dir: File) = logger.attachIfAbsent {
        removeLegacyLogs(dir)
        RotatingLogStore(dir)
    }

    /** Bản 2.37.0 trở về trước ghi `diag.log` và `diag_events.log` ở thư mục cha: không còn ai đọc nên xóa cho khỏi chiếm chỗ. */
    internal fun removeLegacyLogs(dir: File) {
        val parent = dir.absoluteFile.parentFile ?: return
        for (name in listOf(StoragePolicy.DIAG_FILE, "diag_events.log")) FileMigration.deleteQuietly(File(parent, name))
    }

    fun levelFor(tag: String): LogLevel = when (tag) {
        "CRASH" -> LogLevel.FATAL
        "ERROR" -> LogLevel.ERROR
        "STALL", "EXIT", "NET" -> LogLevel.WARN
        else -> LogLevel.INFO
    }

    fun log(tag: String, level: LogLevel = levelFor(tag), msg: () -> String) {
        if (!enabled) return
        logger.log(level, tag, message(msg))
    }

    /** Lỗi đã bắt được: ghi kèm toàn bộ ngăn xếp. [tag] mô tả việc đang làm khi lỗi xảy ra. */
    fun error(tag: String, error: Throwable) {
        if (!enabled) return
        logger.exception(LogLevel.ERROR, tag, error, "ngoại lệ")
    }

    /** Lỗi không ai bắt: ghi ngay trên luồng đang sập. */
    fun fatal(thread: Thread, error: Throwable) {
        if (!enabled) return
        logger.fatal(thread.name, error)
    }

    /** Tạo thông điệp; việc tạo thông điệp hỏng không được làm hỏng nơi ghi nhật ký (đường rê tay, đường lỗi). */
    private fun message(msg: () -> String): String = try {
        msg()
    } catch (e: RuntimeException) {
        "log message failed: ${e.javaClass.simpleName}"
    }

    fun flush(): Boolean = logger.flush()

    /** Số byte nhật ký đang giữ. Đọc đĩa: gọi ngoài luồng giao diện. */
    fun sizeBytes(): Long = try {
        logger.sizeBytes()
    } catch (e: RuntimeException) {
        0L
    }

    /** Bản rút gọn để chép qua clipboard (xem [RotatingLogger.digest]). Đọc đĩa: gọi ngoài luồng giao diện. */
    fun digest(maxChars: Int): String = logger.digest(maxChars)

    fun clear() = logger.clear()

    /** Xem [RotatingLogger.exportZip]. */
    @Throws(IOException::class)
    fun exportZip(out: OutputStream, extras: List<Pair<String, String>>) = logger.exportZip(out, extras)

    /** Số dòng bị bỏ (xem [RotatingLogger.droppedCount]). */
    val droppedCount: Long get() = logger.droppedCount
}

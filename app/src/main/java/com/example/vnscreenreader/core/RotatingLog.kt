package com.example.vnscreenreader.core

import java.io.Closeable
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Collections
import java.util.IdentityHashMap
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.concurrent.withLock

/*
 * Nhật ký xoay vòng của ứng dụng. Thuần Kotlin/Java (kiểm thử được bằng JVM), không cần quyền nào: chỉ ghi vào thư mục được truyền vào
 * (bộ nhớ riêng của ứng dụng) và chỉ ra ngoài khi người dùng tự bấm lưu tệp zip.
 */

/** Mức của một bản ghi; thứ tự khai báo là thứ tự nặng dần. */
enum class LogLevel(val symbol: Char) { DEBUG('D'), INFO('I'), WARN('W'), ERROR('E'), FATAL('F') }

/** Định dạng bản ghi: `yyyy-MM-dd HH:mm:ss.SSS+07:00 M/THẺ: nội dung`, ngăn xếp lỗi nằm ở các dòng thụt lề phía dưới. Thuần hàm. */
object LogFormat {
    const val MAX_MESSAGE = 500
    const val MAX_RECORD = 200_000
    private const val MAX_TAG = 32
    private const val MAX_CAUSE_DEPTH = 32
    private const val TRUNCATED = "\n    [đã cắt bớt]"
    private val STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSSXXX", Locale.ROOT)

    fun line(timeMs: Long, zone: ZoneId, level: LogLevel, tag: String, body: String): String =
        "${STAMP.format(Instant.ofEpochMilli(timeMs).atZone(zone))} ${level.symbol}/${tag.take(MAX_TAG)}: $body"

    /** Như [line] nhưng cắt ở [MAX_RECORD] ký tự (một ngăn xếp bất thường không được chiếm cả nhật ký). */
    fun record(timeMs: Long, zone: ZoneId, level: LogLevel, tag: String, body: String): String {
        val full = line(timeMs, zone, level, tag, body)
        return if (full.length <= MAX_RECORD) full else full.take(MAX_RECORD) + TRUNCATED
    }

    /** Một thông điệp trên MỘT dòng, đã che dữ liệu nhạy cảm và cắt ngắn. */
    fun clean(raw: String?): String = LogRedactor.redact(raw?.take(MAX_MESSAGE * 4), MAX_MESSAGE)

    /** Toàn bộ ngăn xếp của lỗi, nguyên nhân và lỗi bị nén (suppressed); thông điệp được che như mọi dòng khác. */
    fun stackTrace(error: Throwable): String {
        val out = StringBuilder()
        val seen: MutableSet<Throwable> = Collections.newSetFromMap(IdentityHashMap())

        fun walk(current: Throwable, label: String, indent: String, depth: Int) {
            if (out.length >= MAX_RECORD) return
            if (depth > MAX_CAUSE_DEPTH) {
                out.append(indent).append(label).append("[quá nhiều tầng cause]\n")
                return
            }
            if (!seen.add(current)) {
                out.append(indent).append(label).append("[cause lặp vòng]\n")
                return
            }
            out.append(indent).append(label).append(current.javaClass.name)
            val message = clean(
                try {
                    current.message
                } catch (e: RuntimeException) {
                    "(không đọc được thông điệp)"
                },
            )
            if (message.isNotEmpty()) out.append(": ").append(message)
            out.append('\n')
            for (f in current.stackTrace) {
                if (out.length >= MAX_RECORD) return
                out.append(indent).append("    at ").append(f.className).append('.').append(f.methodName)
                    .append('(').append(f.fileName ?: "?").append(':').append(f.lineNumber).append(")\n")
            }
            for (other in current.suppressed) walk(other, "Suppressed: ", "$indent    ", depth + 1)
            current.cause?.let { walk(it, "Caused by: ", indent, depth + 1) }
        }

        walk(error, "", "    ", 0)
        return out.toString().trimEnd('\n')
    }
}

/**
 * Bỏ qua dữ kiện lặp lại. Không an toàn đa luồng: nơi gọi tự khóa.
 * - Mức D/I: dòng giống hệt dòng NGAY TRƯỚC thì không ghi; khi có dòng khác thì ghi "dòng trên lặp thêm N lần".
 * - Mức W/E/F: cùng một lỗi trong [windowMs] chỉ ghi lần đầu, kể cả khi xen giữa dòng khác; lần ghi lại sau đó kèm số lần đã bỏ qua.
 */
class LogDeduplicator(private val windowMs: Long = 60_000L, private val maxKeys: Int = 128) {
    private class Seen(var at: Long, var skipped: Int = 0)

    private var lastKey: String? = null
    private var lastRepeats = 0
    private val recent = object : LinkedHashMap<String, Seen>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Seen>): Boolean = size > maxKeys
    }

    /** null nghĩa là bỏ qua dòng này; ngược lại là các ghi chú phải ghi TRƯỚC nó (thường rỗng). */
    fun admit(level: LogLevel, key: String, nowMs: Long): List<String>? {
        val notes = ArrayList<String>(2)
        if (level >= LogLevel.WARN) {
            val seen = recent[key]
            if (seen != null && nowMs - seen.at in 0 until windowMs) {
                seen.skipped++
                return null
            }
            flushRun(notes)
            lastKey = null
            if (seen == null) {
                recent[key] = Seen(nowMs)
            } else {
                if (seen.skipped > 0) notes += "lỗi ngay dưới đã bị bỏ qua ${seen.skipped} lần vì lặp"
                seen.at = nowMs
                seen.skipped = 0
            }
            return notes
        }
        if (key == lastKey) {
            lastRepeats++
            return null
        }
        flushRun(notes)
        lastKey = key
        return notes
    }

    /** Ghi chú cho các lần lặp còn treo (trước khi xuất tệp, để số đếm không bị mất). */
    fun drain(): List<String> {
        val notes = ArrayList<String>()
        flushRun(notes)
        for ((key, seen) in recent) {
            if (seen.skipped > 0) {
                notes += "đã bỏ qua ${seen.skipped} lần lặp của: ${key.substringBefore('\n')}"
                seen.skipped = 0
            }
        }
        return notes
    }

    fun reset() {
        lastKey = null
        lastRepeats = 0
        recent.clear()
    }

    private fun flushRun(notes: MutableList<String>) {
        if (lastRepeats > 0) {
            notes += "dòng trên lặp thêm $lastRepeats lần"
            lastRepeats = 0
        }
    }

    companion object {
        private const val KEY_CHARS = 200

        // Số đo đổi theo từng lần (thời gian, kích thước...) không làm hai lỗi giống nhau thành khác nhau.
        private val VOLATILE = Regex("""\b(ms|chars|imageBytes|bytes|pid|elapsed|uptime|t)=\d+""")

        fun key(level: LogLevel, tag: String, body: String): String {
            val text = if (level >= LogLevel.WARN) VOLATILE.replace(body) { "${it.groupValues[1]}=#" } else body
            val head = "${level.symbol}/$tag: $text"
            return if (head.length <= KEY_CHARS) head else head.take(KEY_CHARS) + "…#" + head.hashCode()
        }
    }
}

/**
 * Kho tệp xoay vòng trong [dir]: các đoạn `log-NNNNNN.txt`, mỗi đoạn tối đa [segmentBytes]. Sắp vượt [maxTotalBytes] thì xóa nguyên đoạn CŨ NHẤT,
 * nên mỗi lần ghi chỉ là một lần nối thêm, không bao giờ đọc/ghi lại tệp lớn. Mọi hàm khóa trên đối tượng; lỗi I/O được ném cho nơi gọi.
 */
class RotatingLogStore(
    private val dir: File,
    private val maxTotalBytes: Long = MAX_TOTAL_BYTES,
    private val segmentBytes: Int = SEGMENT_BYTES,
) : Closeable {

    init {
        require(segmentBytes >= 2 && segmentBytes <= maxTotalBytes) { "kích thước đoạn không hợp lệ" }
    }

    private var output: FileOutputStream? = null
    private var current: File? = null
    private var size = 0L

    /** Ghi một bản ghi (có thể nhiều dòng) và một dấu xuống dòng. Bản ghi lớn hơn một đoạn bị cắt ở ranh giới ký tự UTF-8. */
    @Synchronized
    fun append(record: String) {
        var bytes = record.toByteArray(Charsets.UTF_8)
        if (bytes.size > segmentBytes - 1) {
            var cut = segmentBytes - 1
            while (cut > 0 && (bytes[cut].toInt() and 0xC0) == 0x80) cut-- // byte nối tiếp của một ký tự: lùi tiếp
            bytes = bytes.copyOf(cut)
        }
        val line = bytes.copyOf(bytes.size + 1)
        line[bytes.size] = NEWLINE
        var out = output ?: open()
        if (size > 0 && size + line.size > segmentBytes) out = roll()
        out.write(line)
        size += line.size
    }

    @Synchronized
    fun sync() {
        output?.fd?.sync()
    }

    @Synchronized
    fun sizeBytes(): Long = segments().sumOf { it.length() }

    /** Tối đa [maxChars] ký tự mới nhất, bắt đầu ở đầu một dòng. */
    @Synchronized
    fun tail(maxChars: Int): String {
        if (maxChars <= 0) return ""
        val newestFirst = ArrayList<String>()
        var length = 0
        for (file in segments().asReversed()) {
            val text = file.readText(Charsets.UTF_8)
            newestFirst += text
            length += text.length
            if (length > maxChars) break
        }
        return DiagFormat.tail(newestFirst.asReversed().joinToString(""), maxChars)
    }

    /** Đi qua mọi dòng, cũ trước mới sau; không giữ khóa khi đọc nên việc ghi không bị chặn. */
    fun forEachLine(action: (String) -> Unit) {
        val parts = snapshot()
        try {
            for ((_, input, length) in parts) {
                val bytes = ByteArray(length.toInt())
                DataInputStream(input).readFully(bytes)
                val text = String(bytes, Charsets.UTF_8).removeSuffix("\n")
                if (text.isNotEmpty()) text.lineSequence().forEach(action)
            }
        } finally {
            parts.forEach { closeQuietly(it.second) }
        }
    }

    /** (tên, luồng đã mở, số byte tại lúc chụp) của mọi đoạn, cũ trước. Nơi gọi đóng các luồng. */
    @Synchronized
    fun snapshot(): List<Triple<String, InputStream, Long>> {
        val opened = ArrayList<Triple<String, InputStream, Long>>()
        try {
            for (file in segments()) opened.add(Triple(file.name, FileInputStream(file), file.length()))
        } catch (e: IOException) {
            opened.forEach { closeQuietly(it.second) }
            throw e
        }
        return opened
    }

    @Synchronized
    fun clear() {
        close()
        segments().forEach { it.delete() }
    }

    @Synchronized
    override fun close() {
        output?.let { closeQuietly(it) }
        output = null
        current = null
        size = 0L
    }

    private fun open(): FileOutputStream {
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("không tạo được thư mục nhật ký")
        val last = segments().lastOrNull()
        // Tiến trình khởi động lại thì ghi tiếp đoạn cuối còn chỗ.
        val file = if (last != null && last.length() < segmentBytes) last else File(dir, segmentName(indexOf(last) + 1))
        return use(file)
    }

    private fun roll(): FileOutputStream {
        val next = File(dir, segmentName(indexOf(current) + 1))
        close()
        return use(next)
    }

    private fun use(file: File): FileOutputStream {
        val stream = FileOutputStream(file, true)
        output = stream
        current = file
        size = file.length()
        trim()
        return stream
    }

    /** Giữ các đoạn cũ trong `maxTotalBytes - segmentBytes`: cộng đoạn đang ghi thì tổng không bao giờ quá [maxTotalBytes]. */
    private fun trim() {
        val older = segments().filter { it.name != current?.name }
        var total = older.sumOf { it.length() }
        for (file in older) {
            if (total <= maxTotalBytes - segmentBytes) break
            total -= file.length()
            file.delete()
        }
    }

    private fun segments(): List<File> =
        dir.listFiles { f -> f.isFile && SEGMENT.matches(f.name) }?.sortedBy { indexOf(it) }.orEmpty()

    private fun indexOf(file: File?): Int = file?.name?.removePrefix("log-")?.removeSuffix(".txt")?.toIntOrNull() ?: 0

    private fun segmentName(index: Int): String = String.format(Locale.ROOT, "log-%06d.txt", index)

    companion object {
        /** 14,8 MB: cộng báo cáo lỗi (tệp sập ≤ 56 KB, sự kiện ≤ 24 000 ký tự UTF-8 ≈ 72 KB) vẫn dưới 15 000 000 byte. */
        const val MAX_TOTAL_BYTES = 14_800_000L
        const val SEGMENT_BYTES = 1_000_000
        private const val NEWLINE: Byte = 0x0A
        private val SEGMENT = Regex("""log-\d{1,9}\.txt""")
    }
}

/**
 * Bộ ghi nhật ký: nhận từ mọi luồng, che dữ liệu và ghi trên MỘT luồng nền. Chưa gắn kho thì giữ tạm trong bộ nhớ (tối đa [maxEarly] dòng) rồi
 * ghi ra đúng thứ tự khi gắn. Hàng đợi đầy thì bỏ lệnh cũ nhất và đếm vào [droppedCount]; nơi gọi không bao giờ bị chặn hay nhận lỗi.
 */
class RotatingLogger(
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val dedup: LogDeduplicator = LogDeduplicator(),
    queueSize: Int = DEFAULT_QUEUE,
    private val maxEarly: Int = DEFAULT_MAX_EARLY,
) {
    private class Entry(val timeMs: Long, val level: LogLevel, val tag: String, val message: String, val error: Throwable?)

    private val earlyLock = Any()
    private val early = ArrayDeque<Entry>() // chỉ truy cập khi giữ [earlyLock]
    @Volatile private var store: RotatingLogStore? = null
    private val writeLock = ReentrantLock() // giữ khi dùng [dedup] và khi ghi/xóa [store]
    private val dropped = AtomicLong()
    @Volatile private var worker: Thread? = null

    private val executor = ThreadPoolExecutor(
        1, 1, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue<Runnable>(queueSize),
        { task -> Thread(task, "app-log").apply { isDaemon = true }.also { worker = it } },
        { task, pool ->
            // Hàng đầy: bỏ lệnh cũ nhất. Lệnh chờ (flush) bị bỏ thì hủy để người đang đợi được đánh thức.
            val oldest = pool.queue.poll()
            if (oldest != null) {
                dropped.incrementAndGet()
                (oldest as? Future<*>)?.cancel(false)
            }
            if (!pool.isShutdown) pool.execute(task)
        },
    )

    /** Số dòng bị bỏ vì hàng đợi đầy hoặc ghi không được, tính từ khi mở tiến trình (hoặc lần xóa gần nhất). */
    val droppedCount: Long get() = dropped.get()

    /** Gắn kho (lần đầu thắng, lần sau không gọi [factory]). Dòng giữ tạm được ghi TRƯỚC mọi dòng đến sau. */
    fun attachIfAbsent(factory: () -> RotatingLogStore) {
        synchronized(earlyLock) {
            if (store != null) return
            store = factory()
            if (early.isEmpty()) return
            val pending = early.toList()
            early.clear()
            executor.execute { pending.forEach(::write) }
        }
    }

    fun log(level: LogLevel, tag: String, message: String) = submit(Entry(clock(), level, tag, message, null))

    fun exception(level: LogLevel, tag: String, error: Throwable, message: String) = submit(Entry(clock(), level, tag, message, error))

    /**
     * Lỗi không ai bắt: tiến trình sắp bị hệ thống giết nên luồng nền không kịp chạy. Chờ hàng đợi ghi xong (tối đa 2 giây) rồi ghi và fsync NGAY
     * trên luồng đang sập.
     */
    fun fatal(threadName: String, error: Throwable) {
        val entry = Entry(clock(), LogLevel.FATAL, "CRASH", "chưa xử lý ở luồng $threadName", error)
        val target = synchronized(earlyLock) {
            store ?: run {
                remember(entry)
                null
            }
        } ?: return
        if (Thread.currentThread() !== worker) flush(FATAL_WAIT_MS)
        val locked = try {
            writeLock.tryLock(FATAL_WAIT_MS, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
        try {
            target.append(LogFormat.record(entry.timeMs, zone(), entry.level, entry.tag, body(entry)))
            target.sync()
        } catch (e: IOException) {
            dropped.incrementAndGet() // không ghi được thì thôi: lỗi gốc vẫn tới bộ xử lý của hệ thống
        } catch (e: RuntimeException) {
            dropped.incrementAndGet()
        } finally {
            if (locked) writeLock.unlock()
        }
    }

    /** Chờ mọi dòng đã gửi được ghi xong; false nếu quá [timeoutMs] hoặc lệnh chờ bị bỏ vì hàng đầy. */
    fun flush(timeoutMs: Long = DEFAULT_FLUSH_MS): Boolean {
        if (Thread.currentThread() === worker) return true
        return try {
            executor.submit(Runnable {}).get(timeoutMs, TimeUnit.MILLISECONDS)
            true
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        } catch (e: ExecutionException) {
            false
        } catch (e: TimeoutException) {
            false
        } catch (e: CancellationException) {
            false
        } catch (e: RejectedExecutionException) {
            false
        }
    }

    fun sizeBytes(): Long = store?.sizeBytes() ?: 0L

    /** Đoạn mới nhất, tối đa [maxChars] ký tự; rỗng nếu chưa có gì hoặc đọc lỗi. */
    fun tail(maxChars: Int): String = read { it.tail(maxChars) }

    /** Bản rút gọn để chép: lỗi và vòng đời cũ hơn cộng đoạn mới nhất, tối đa [maxChars] ký tự. */
    fun digest(maxChars: Int): String = read { target ->
        val keys = KeyRecords(maxChars)
        target.forEachLine(keys::offer)
        DiagFormat.compose(keys.finish(), target.tail(maxChars), maxChars)
    }

    /** Xóa toàn bộ nhật ký, kể cả các dòng đang chờ ghi. */
    fun clear() {
        synchronized(earlyLock) { early.clear() }
        executor.queue.removeIf { it !is Future<*> } // bỏ lệnh ghi đang chờ; giữ lệnh flush vì có người đang đợi
        writeLock.withLock {
            try {
                store?.clear()
            } catch (e: RuntimeException) {
                // Xóa không được thì kho vẫn bị giới hạn dung lượng.
            }
            dedup.reset()
        }
        dropped.set(0)
    }

    /**
     * Ghi một tệp zip vào [out]: các mục [extras] (tên → nội dung) rồi toàn bộ nhật ký dưới `nhat-ky/`. Không đóng [out].
     */
    @Throws(IOException::class)
    fun exportZip(out: OutputStream, extras: List<Pair<String, String>>) {
        flush()
        val target = store
        val segments = writeLock.withLock {
            if (target == null) {
                emptyList()
            } else {
                try {
                    for (note in dedup.drain()) target.append(LogFormat.line(clock(), zone(), LogLevel.INFO, NOTE_TAG, note))
                } catch (e: IOException) {
                    // Bộ nhớ đầy: bản xuất chỉ thiếu vài ghi chú đếm lặp, vẫn phải xuất được.
                }
                target.snapshot()
            }
        }
        try {
            val zip = ZipOutputStream(out)
            for ((name, text) in extras) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            val buffer = ByteArray(64 * 1024)
            for ((name, input, length) in segments) {
                zip.putNextEntry(ZipEntry("nhat-ky/$name"))
                var left = length
                while (left > 0) {
                    val read = input.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                    if (read < 0) break
                    zip.write(buffer, 0, read)
                    left -= read
                }
                zip.closeEntry()
            }
            zip.finish()
            zip.flush()
        } finally {
            segments.forEach { closeQuietly(it.second) }
        }
    }

    private fun read(block: (RotatingLogStore) -> String): String {
        val target = store ?: return ""
        flush()
        return try {
            block(target)
        } catch (e: IOException) {
            ""
        } catch (e: RuntimeException) {
            ""
        }
    }

    private fun submit(entry: Entry) {
        synchronized(earlyLock) {
            if (store == null) {
                remember(entry)
                return
            }
            executor.execute { write(entry) }
        }
    }

    private fun remember(entry: Entry) {
        if (maxEarly <= 0) return
        while (early.size >= maxEarly) early.removeFirst()
        early.addLast(entry)
    }

    private fun body(entry: Entry): String {
        val message = LogFormat.clean(entry.message)
        val error = entry.error ?: return message
        return message + "\n" + LogFormat.stackTrace(error)
    }

    private fun write(entry: Entry) {
        val target = store ?: return
        try {
            writeLock.withLock {
                val body = body(entry)
                val notes = dedup.admit(entry.level, LogDeduplicator.key(entry.level, entry.tag, body), entry.timeMs) ?: return
                val zoneId = zone()
                for (note in notes) target.append(LogFormat.line(entry.timeMs, zoneId, LogLevel.INFO, NOTE_TAG, note))
                target.append(LogFormat.record(entry.timeMs, zoneId, entry.level, entry.tag, body))
            }
        } catch (e: IOException) {
            dropped.incrementAndGet() // bộ nhớ đầy hoặc thư mục hỏng: bỏ dòng này, không làm hỏng ứng dụng
        } catch (e: RuntimeException) {
            dropped.incrementAndGet()
        }
    }

    companion object {
        const val DEFAULT_QUEUE = 2_000
        const val DEFAULT_MAX_EARLY = 200
        private const val NOTE_TAG = "LOG"
        private const val FATAL_WAIT_MS = 2_000L
        private const val DEFAULT_FLUSH_MS = 5_000L
    }
}

private fun closeQuietly(target: Closeable) {
    try {
        target.close()
    } catch (e: IOException) {
        // Đã đọc/ghi xong: đóng hỏng không mất gì thêm.
    }
}

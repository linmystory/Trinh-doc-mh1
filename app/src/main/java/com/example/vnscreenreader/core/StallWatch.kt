package com.example.vnscreenreader.core

import java.util.concurrent.atomic.AtomicBoolean

/**
 * Canh MỘT luồng xem nó có bị chặn không, và ghi lại NÓ KẸT Ở ĐÂU.
 *
 * Vì sao: người dùng báo "cử chỉ không ăn, giọng mất cho tới khi khởi động lại máy" mà nhật ký cũ không có dòng nào cho biết luồng chính hay luồng xử lý sự kiện có đang
 * bị chặn không, nên không phân biệt được "engine TTS treo" với "luồng bị kẹt vì việc khác". Lớp này đo trực tiếp: cứ mỗi [intervalMs] nó đặt một việc rỗng lên luồng cần canh
 * (qua [ping]); việc đó không chạy kịp thì luồng đang bị chặn, và nó ghi (qua [report]) mô tả ngăn xếp hiện tại của luồng ([describeBlocked]), lấy mẫu lại mỗi [sampleEveryMs]
 * (tối đa [maxSamples] mẫu) để thấy luồng kẹt ở đâu theo thời gian, rồi ghi lúc luồng được thả.
 *
 * Chạy trên một luồng nền riêng (daemon) chỉ thức dậy mỗi [intervalMs]; [start]/[stop] gọi nhiều lần vô hại. Thuần Kotlin/JVM (không phụ thuộc Android) nên kiểm thử được:
 * thời gian, việc ngủ và việc đặt lên luồng đều được truyền vào.
 *
 * Chỉ ghi siêu dữ liệu (tên lớp/hàm trong ngăn xếp), không ghi nội dung màn hình.
 */
class StallWatch(
    private val name: String,
    private val clock: () -> Long,
    private val ping: (Runnable) -> Boolean,
    private val describeBlocked: () -> String,
    private val report: (String) -> Unit,
    private val intervalMs: Long = DEFAULT_INTERVAL_MS,
    private val sampleEveryMs: Long = DEFAULT_SAMPLE_EVERY_MS,
    private val maxSamples: Int = DEFAULT_MAX_SAMPLES,
    private val pollMs: Long = DEFAULT_POLL_MS,
    private val sleeper: (Long) -> Unit = { Thread.sleep(it) },
) {
    @Volatile private var running = false
    private var thread: Thread? = null

    /** Bắt đầu canh. Đã chạy thì không làm gì. */
    @Synchronized
    fun start() {
        if (thread != null) return
        running = true
        thread = Thread({ loop() }, "vn-watch-$name").apply { isDaemon = true; start() }
    }

    /** Dừng canh (luồng canh thoát sau tối đa một nhịp). Gọi nhiều lần vô hại. */
    @Synchronized
    fun stop() {
        running = false
        thread?.interrupt()
        thread = null
    }

    private fun loop() {
        try {
            while (running) {
                val acked = AtomicBoolean(false)
                val sentAt = clock()
                val posted = try {
                    ping(Runnable { acked.set(true) })
                } catch (e: RuntimeException) {
                    false // luồng đích không nhận việc (đã đóng...): không có gì để canh nhịp này
                }
                sleeper(intervalMs)
                if (!running) return
                if (!posted || acked.get()) continue
                watchBlocked(sentAt, acked)
            }
        } catch (e: InterruptedException) {
            // stop() ngắt giấc ngủ: thoát.
        }
    }

    private fun watchBlocked(sentAt: Long, acked: AtomicBoolean) {
        report("$name blocked ${clock() - sentAt}ms at ${safeDescribe()}")
        var samples = 1
        var nextSampleAt = sentAt + sampleEveryMs
        while (running && !acked.get()) {
            sleeper(pollMs)
            val now = clock()
            if (!acked.get() && samples < maxSamples && now >= nextSampleAt) {
                report("$name still blocked ${now - sentAt}ms at ${safeDescribe()}")
                samples++
                nextSampleAt += sampleEveryMs
            }
        }
        if (acked.get()) report("$name released after ${clock() - sentAt}ms")
    }

    /** Mô tả ngăn xếp hỏng thì thay bằng lời báo ngắn: việc ghi nhật ký không được làm chết luồng canh. */
    private fun safeDescribe(): String = try {
        describeBlocked()
    } catch (e: RuntimeException) {
        "(stack unavailable: ${e.javaClass.simpleName})"
    }

    companion object {
        /** Luồng không chạy được một việc rỗng trong chừng này là đang bị chặn (ngưỡng ANR của hệ thống là 5 giây; 1,5 giây đã đủ làm cử chỉ giật rõ). */
        const val DEFAULT_INTERVAL_MS = 1_500L
        const val DEFAULT_SAMPLE_EVERY_MS = 5_000L
        const val DEFAULT_MAX_SAMPLES = 4
        const val DEFAULT_POLL_MS = 250L
    }
}

/** Mô tả ngăn xếp luồng cho [StallWatch] (thuần JVM). */
object ThreadStacks {
    /** Ngăn xếp [thread] trên một dòng, tối đa [maxFrames] khung đầu. */
    fun describe(thread: Thread, maxFrames: Int = 8): String = DiagFormat.frames(thread.stackTrace, maxFrames)

    /**
     * Các luồng của bộ điều phối coroutine mặc định đang BẬN (không đỗ chờ việc) kèm vài khung ngăn xếp đầu. Luồng xử lý sự kiện của phiên chạy trên bộ điều phối này nên luồng
     * bị chặn nằm trong số đó. Không có luồng bận thì nói rõ để người đọc nhật ký không đoán.
     */
    fun busyDefaultWorkers(maxThreads: Int = 3, maxFrames: Int = 8, prefix: String = "DefaultDispatcher-worker"): String {
        val busy = Thread.getAllStackTraces().entries
            .filter { (thread, stack) -> thread.name.startsWith(prefix) && stack.isNotEmpty() && !isParked(stack) }
            .take(maxThreads)
        if (busy.isEmpty()) return "(no busy $prefix thread)"
        return busy.joinToString(" | ") { (thread, stack) -> "[${thread.name}] ${DiagFormat.frames(stack, maxFrames)}" }
    }

    /**
     * Luồng đang ĐỖ NHÀN RỖI chờ việc: vài khung đầu là `park`/`parkNanos`/`wait` VÀ trong cả ngăn xếp không có khung nào của ứng dụng. Luồng đỗ ngay trong mã của ứng dụng
     * (chờ một chốt, chờ một Future...) là luồng đang KẸT chứ không nhàn rỗi, nên vẫn được tính là bận.
     */
    internal fun isParked(stack: Array<StackTraceElement>): Boolean {
        val parkedAtTop = stack.take(PARK_SCAN_FRAMES).any { it.methodName == "park" || it.methodName == "parkNanos" || it.methodName == "wait" }
        return parkedAtTop && stack.none { it.className.startsWith(APP_PACKAGE) }
    }

    private const val PARK_SCAN_FRAMES = 4
    private const val APP_PACKAGE = "com.example.vnscreenreader"
}

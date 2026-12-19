package com.example.vnscreenreader.core

import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Luồng riêng, chạy tuần tự, cho MỌI lệnh gọi sang MỘT kết nối TextToSpeech (tạo, speak, stop, setLanguage, setSpeechRate...).
 *
 * Vì sao: mọi hàm của TextToSpeech là lời gọi binder ĐỒNG BỘ (chờ tiến trình engine trả lời) và cùng xếp hàng sau MỘT khóa nội bộ của đối tượng
 * TextToSpeech. Engine treo, đang tự cập nhật hay chậm lúc vừa khởi động máy thì lời gọi kéo dài nhiều giây, có khi mãi mãi. Gọi thẳng trên luồng chính
 * (cử chỉ → `stop()`) hay trên luồng xử lý sự kiện (`speak()`) thì cả cử chỉ lẫn việc đọc đứng theo: đúng triệu chứng "mất giọng, cử chỉ không ăn, phải khởi
 * động lại máy". Đi qua [post] thì nơi gọi chỉ tốn thời gian xếp việc vào hàng.
 *
 * - [post] không bao giờ chờ và không ném lỗi; việc chạy lần lượt theo thứ tự xếp.
 * - [busyForMs] cho biết lệnh hiện tại đã chạy bao lâu: [TtsHealthPolicy] dùng nó để biết luồng đang kẹt trong một lời gọi binder.
 * - [abandon] bỏ luồng kẹt: việc đang chờ bị hủy, việc đang chạy cứ chạy nốt rồi luồng thoát (không có cách ép một lời gọi binder dừng); engine mới dùng
 *   luồng mới. Luồng đã bỏ mà còn kẹt được đếm ở [stuckAbandonedCount] để không tạo luồng mới vô hạn khi engine treo lâu.
 *
 * An toàn đa luồng. Chỉ bắt `RuntimeException` của lệnh (báo qua [onError]); `Error` nặng (hết bộ nhớ...) không bị nuốt.
 *
 * @param clock đồng hồ đơn điệu tính bằng mili giây (mặc định theo nano giây hệ thống; bản Android đưa vào `uptimeMillis` để không đếm lúc máy ngủ sâu).
 */
class TtsWorker(
    name: String,
    private val clock: () -> Long = { System.nanoTime() / NANOS_PER_MILLI },
    private val onError: (label: String, error: RuntimeException) -> Unit = { _, _ -> },
) {
    private class Task(val label: String, val action: () -> Unit)

    private val queue = LinkedBlockingQueue<Task>()

    /** Chỉ ĐỔI khi giữ [stateLock]; đọc không cần khóa (hàm [post] và [isAbandoned]). */
    private val abandoned = AtomicBoolean(false)

    /**
     * Khóa cho các chuyển trạng thái "bận/rảnh/bỏ" và bộ đếm luồng kẹt. Chỉ giữ trong vài lệnh gán (không bao giờ giữ khi chạy lệnh của người dùng), nên không chặn ai.
     * Cần khóa vì "luồng vừa nhận việc" và "bị bỏ" có thể chen nhau ở bất kỳ điểm nào: nếu không, bộ đếm có thể lệch vĩnh viễn (mỗi lần lệch làm
     * [stuckAbandonedCount] dư một, đủ [VoiceEngine] ngừng tạo kết nối mới mãi mãi).
     */
    private val stateLock = Any()

    /** Thời điểm lệnh đang chạy bắt đầu; [IDLE] khi rảnh. Ghi khi giữ [stateLock]; đọc tự do (chỉ để chẩn đoán). */
    @Volatile private var busySince = IDLE

    @Volatile private var busyLabel: String? = null

    /** true từ lúc [abandon] gặp luồng đang bận cho tới khi lệnh kẹt kết thúc: đúng khoảng thời gian luồng này còn "rò". Chỉ truy cập khi giữ [stateLock]. */
    private var countedAsStuck = false

    private val thread: Thread = Thread({ loop() }, name).apply { isDaemon = true }

    init {
        thread.start()
    }

    /** true khi [abandon] đã được gọi: [post] không nhận thêm việc. */
    val isAbandoned: Boolean get() = abandoned.get()

    /**
     * Xếp một lệnh để chạy sau các lệnh đã xếp. Không chờ, không ném.
     * @return false nếu luồng đã bị bỏ (lệnh KHÔNG chạy): nơi gọi phải xử lý như lệnh bị hủy.
     */
    fun post(label: String, action: () -> Unit): Boolean {
        if (abandoned.get()) return false
        queue.add(Task(label, action))
        // abandon() có thể chen vào ngay sau kiểm tra trên và đã dọn hàng: lệnh vừa xếp sẽ bị luồng bỏ khi nó thấy cờ, không chạy.
        return true
    }

    /** Số mili giây lệnh đang chạy đã kéo dài; 0 khi luồng rảnh. */
    fun busyForMs(): Long {
        val since = busySince
        return if (since == IDLE) 0L else (clock() - since).coerceAtLeast(0L)
    }

    /** Nhãn của lệnh đang chạy; null khi rảnh. */
    fun busyLabel(): String? = if (busySince == IDLE) null else busyLabel

    /** Số lệnh đang chờ (chưa chạy). Luồng đã bị bỏ thì 0 (hàng chỉ còn dấu hiệu thoát). */
    fun queued(): Int = if (abandoned.get()) 0 else queue.size

    /** Vài khung ngăn xếp đầu của luồng (để biết nó đang kẹt ở đâu). Rỗng nếu luồng đã thoát. */
    fun stack(): Array<StackTraceElement> = try {
        thread.stackTrace
    } catch (e: SecurityException) {
        emptyArray()
    }

    /**
     * Bỏ luồng: hủy mọi lệnh đang chờ, không nhận thêm. Lệnh đang chạy (nếu có) chạy nốt rồi luồng thoát. Gọi nhiều lần vô hại.
     */
    fun abandon() {
        synchronized(stateLock) {
            if (!abandoned.compareAndSet(false, true)) return
            // Đếm là "kẹt" nếu lúc này đang có lệnh chạy dở; lệnh đó sẽ trả lại số đếm khi kết thúc (xem [loop]). Cùng khóa với [loop] nên không có kẽ hở:
            // hoặc ta thấy luồng bận (và nó sẽ trả số đếm), hoặc nó sẽ thấy cờ bỏ trước khi nhận lệnh kế tiếp.
            if (busySince != IDLE) {
                countedAsStuck = true
                stuckAbandoned.incrementAndGet()
            }
        }
        queue.clear()
        queue.add(POISON) // đánh thức luồng đang rảnh để nó thoát
    }

    private fun loop() {
        while (!abandoned.get()) {
            val task = try {
                queue.take()
            } catch (e: InterruptedException) {
                return
            }
            // Nhận việc và kiểm tra cờ bỏ trong CÙNG một khối khóa với [abandon]: bị bỏ thì không nhận việc, chưa bị bỏ thì [abandon] về sau sẽ thấy luồng bận.
            val run = synchronized(stateLock) {
                if (task === POISON || abandoned.get()) {
                    false
                } else {
                    busyLabel = task.label
                    busySince = clock()
                    true
                }
            }
            if (!run) return
            try {
                task.action()
            } catch (e: RuntimeException) {
                try {
                    onError(task.label, e)
                } catch (ignored: RuntimeException) {
                    // Báo lỗi hỏng cũng không được làm chết luồng.
                }
            } finally {
                synchronized(stateLock) {
                    busySince = IDLE
                    busyLabel = null
                    // Lệnh kẹt đã kết thúc: luồng này hết "rò" (nó sắp thoát vì cờ bỏ đã bật).
                    if (countedAsStuck) {
                        countedAsStuck = false
                        stuckAbandoned.decrementAndGet()
                    }
                }
            }
        }
    }

    companion object {
        private const val IDLE = Long.MIN_VALUE
        private const val NANOS_PER_MILLI = 1_000_000L
        private val POISON = Task("poison") {}

        /** Số luồng đã bị bỏ mà vẫn kẹt trong một lời gọi binder (chung cho cả tiến trình). */
        private val stuckAbandoned = AtomicInteger()

        fun stuckAbandonedCount(): Int = stuckAbandoned.get()
    }
}

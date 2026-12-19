package com.example.vnscreenreader.core

/**
 * Hộp thông báo: giữ [capacity] thông báo gần nhất để nghe lại bằng cử chỉ ("đọc lại thông báo gần nhất", cũ hơn, mới hơn, xóa).
 *
 * - CHỈ nằm trong RAM: không ghi đĩa, không vào bản sao lưu, không vào nhật ký chẩn đoán; mất khi dịch vụ dừng.
 * - Bộ nhớ bị chặn: tối đa [capacity] mục, mỗi mục tối đa [MAX_APP_CHARS] + [MAX_TEXT_CHARS] ký tự.
 * - Thông báo y hệt thông báo mới nhất (cùng ứng dụng, cùng chữ) không thêm mục mới, chỉ cập nhật giờ: ứng dụng nhạc/tải về đăng lại
 *   thông báo liên tục sẽ không đẩy hết các mục khác ra khỏi hộp.
 * - Con trỏ duyệt ([older]/[newer]) tự đặt lại về "chưa duyệt" mỗi khi có thông báo mới hoặc khi xóa, nên lần "cũ hơn" kế tiếp bắt đầu từ
 *   thông báo mới nhất.
 *
 * An toàn khi gọi từ nhiều luồng (mọi hàm công khai đều đồng bộ).
 */
class NotificationLog(val capacity: Int = DEFAULT_CAPACITY) {

    /** Một thông báo đã lưu. [timeMs] là giờ hệ thống (epoch) lúc nhận. */
    data class Entry(val timeMs: Long, val app: String, val text: String)

    /** Kết quả một lần duyệt. */
    sealed interface Pick {
        /** Hộp đang trống. */
        data object Empty : Pick

        /** Đã tới đầu/cuối: [newest] = true nghĩa là đang ở thông báo mới nhất và không có thông báo mới hơn; false = đã ở cũ nhất. */
        data class Edge(val newest: Boolean) : Pick

        /** Mục tìm được; [number] tính từ mới nhất (1 = mới nhất), [total] là số mục hiện có. */
        data class Found(val entry: Entry, val number: Int, val total: Int) : Pick
    }

    init {
        require(capacity in 1..MAX_CAPACITY) { "capacity phải trong 1..$MAX_CAPACITY" }
    }

    // Đầu hàng = cũ nhất, cuối hàng = mới nhất.
    private val items = ArrayDeque<Entry>()

    // Vị trí tính từ mới nhất (0 = mới nhất); NOT_BROWSING = chưa duyệt.
    private var cursor = NOT_BROWSING

    val size: Int
        @Synchronized get() = items.size

    /** Thêm một thông báo; chữ được cắt theo giới hạn. Mục rỗng (không có chữ) bị bỏ. */
    @Synchronized
    fun add(entry: Entry) {
        val text = entry.text.trim().take(MAX_TEXT_CHARS)
        if (text.isEmpty()) return
        val clean = Entry(entry.timeMs, entry.app.trim().take(MAX_APP_CHARS), text)
        val newest = items.lastOrNull()
        if (newest != null && newest.app == clean.app && newest.text == clean.text) {
            items[items.lastIndex] = clean
        } else {
            items.addLast(clean)
            while (items.size > capacity) items.removeFirst()
        }
        cursor = NOT_BROWSING
    }

    /** Thông báo mới nhất; đặt con trỏ ở đó. */
    @Synchronized
    fun latest(): Pick {
        if (items.isEmpty()) return Pick.Empty
        cursor = 0
        return found()
    }

    /** Thông báo cũ hơn mục đang duyệt; chưa duyệt thì bắt đầu từ mới nhất. */
    @Synchronized
    fun older(): Pick {
        if (items.isEmpty()) return Pick.Empty
        if (cursor == NOT_BROWSING) {
            cursor = 0
        } else {
            if (cursor + 1 >= items.size) return Pick.Edge(newest = false)
            cursor++
        }
        return found()
    }

    /** Thông báo mới hơn mục đang duyệt; chưa duyệt thì bắt đầu từ mới nhất. */
    @Synchronized
    fun newer(): Pick {
        if (items.isEmpty()) return Pick.Empty
        if (cursor == NOT_BROWSING) {
            cursor = 0
        } else {
            if (cursor == 0) return Pick.Edge(newest = true)
            cursor--
        }
        return found()
    }

    /** Xóa hết; trả về số mục đã xóa. */
    @Synchronized
    fun clear(): Int {
        val removed = items.size
        items.clear()
        cursor = NOT_BROWSING
        return removed
    }

    // Gọi khi đã giữ khóa và chắc chắn cursor hợp lệ.
    private fun found(): Pick.Found = Pick.Found(items[items.lastIndex - cursor], cursor + 1, items.size)

    companion object {
        const val DEFAULT_CAPACITY = 50
        const val MAX_CAPACITY = 500
        const val MAX_APP_CHARS = 60
        const val MAX_TEXT_CHARS = 500
        private const val NOT_BROWSING = -1
    }
}

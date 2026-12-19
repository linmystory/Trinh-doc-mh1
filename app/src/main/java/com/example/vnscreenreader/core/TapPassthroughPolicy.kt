package com.example.vnscreenreader.core

/**
 * Hộp chữ nhật theo pixel màn hình, cùng quy ước với `android.graphics.Rect`: nửa mở `[left, right)` và `[top, bottom)`.
 * Tách riêng (không dùng Rect) để phần tính toán chạy được trong bài kiểm thử JVM thuần.
 */
data class TapBox(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val isEmpty: Boolean get() = right <= left || bottom <= top

    fun contains(x: Int, y: Int): Boolean = x >= left && x < right && y >= top && y < bottom
}

/** Một cú chạm cần phát: điểm chạm (pixel, có thể lẻ nửa) và vùng chạm xuyên nhỏ bao quanh điểm đó. */
data class TapPlan(val x: Float, val y: Float, val region: TapBox)

/**
 * Kế hoạch cho một cú chạm giả lập vào giữa một phần tử, khi chế độ khám phá bằng chạm đang bật. Thuần Kotlin để kiểm thử bằng JVM.
 *
 * Vì sao cần "vùng chạm xuyên": cú chạm do dịch vụ phát bằng `dispatchGesture` đi qua bộ khám phá bằng chạm của hệ thống như một cú chạm của người dùng
 * (tài liệu `dispatchGesture`: "the events may be affected by features such as magnification and explore by touch"; mã nguồn Android 17,
 * `TouchExplorer`: không có nhánh riêng cho sự kiện do dịch vụ phát, và một cú chạm đơn nhanh thành hover vào rồi hover ra). Nghĩa là cú chạm đó chỉ làm
 * "rê tay tới phím" chứ KHÔNG gõ phím. Nhật ký thật trên Samsung Galaxy A34 sau khi khởi động lại cho thấy đúng vậy: sau mỗi cú chạm dự phòng khoảng
 * 0,36 giây lại có một sự kiện rê tay vào một phím. Cách chính thức để một cú chạm tới thẳng ứng dụng là `setTouchExplorationPassthroughRegion`
 * (API 30): các tương tác BẮT ĐẦU trong vùng đó bỏ qua bộ khám phá. Vùng được mở ngay trước cú chạm và đóng ngay sau đó.
 *
 * Vùng chạm xuyên chỉ rộng quanh điểm chạm ([MAX_HALF_SIDE_PX] mỗi phía, và không vượt khỏi phần nhìn thấy của phần tử) để trong lúc mở, ngón tay
 * người dùng chạm sang phím bên cạnh vẫn được khám phá như thường.
 */
object TapPassthroughPolicy {

    /** Nửa cạnh tối đa (pixel) của vùng chạm xuyên quanh điểm chạm. Phím bàn phím thường rộng khoảng 100 px nên vùng nằm gọn trong phím. */
    const val MAX_HALF_SIDE_PX = 48

    /** Thời gian ngón tay giả lập đặt trên màn hình: đủ ngắn để không thành nhấn giữ. */
    const val TAP_DURATION_MS = 50L

    /** Chờ sau khi đặt vùng và trước khi chạm, để hệ thống kịp áp vùng (API không có tín hiệu báo xong). */
    const val SETTLE_MS = 40L

    /** Hết hạn tự đóng vùng dù không nhận được kết quả của cú chạm: mở vùng quá lâu sẽ làm mất khám phá bằng chạm ở chỗ đó. */
    const val HOLD_MAX_MS = 600L

    /** Chờ bao lâu sau khi cú chạm xong thì xem có sự kiện đổi văn bản không (để nhật ký biết cú chạm có gõ ra ký tự). */
    const val PROBE_DELAY_MS = 600L

    /**
     * Tính điểm chạm và vùng chạm xuyên cho phần tử có khung [bounds] trên màn hình rộng [screenWidth] x [screenHeight].
     * Chạm vào giữa PHẦN NHÌN THẤY của phần tử (phần tử cuộn ra một nửa thì tâm của cả khung có thể nằm ngoài màn hình, khi đó chạm
     * vào mép sẽ trúng phần tử khác). null nếu phần nhìn thấy rỗng; kích thước màn hình không hợp lệ (0 hoặc âm) cũng cho phần nhìn thấy rỗng
     * nên không cần kiểm riêng. Thời gian và bộ nhớ O(1).
     */
    fun plan(bounds: TapBox, screenWidth: Int, screenHeight: Int): TapPlan? {
        val left = maxOf(bounds.left, 0)
        val top = maxOf(bounds.top, 0)
        val right = minOf(bounds.right, screenWidth)
        val bottom = minOf(bounds.bottom, screenHeight)
        if (right <= left || bottom <= top) return null
        val x = (left + right) / 2f
        val y = (top + bottom) / 2f
        // Số nguyên của điểm chạm: hệ thống kiểm tra vùng bằng toạ độ nguyên cắt bớt phần lẻ.
        val cx = x.toInt()
        val cy = y.toInt()
        val region = TapBox(
            left = maxOf(left, cx - MAX_HALF_SIDE_PX),
            top = maxOf(top, cy - MAX_HALF_SIDE_PX),
            right = minOf(right, cx + MAX_HALF_SIDE_PX + 1),
            bottom = minOf(bottom, cy + MAX_HALF_SIDE_PX + 1),
        )
        return TapPlan(x, y, region)
    }
}

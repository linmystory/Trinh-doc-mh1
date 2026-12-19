package com.example.vnscreenreader.core

/**
 * Lịch thử dựng lại phiên đọc khi dựng hoặc khởi động phiên thất bại. Thuần Kotlin để kiểm thử bằng JVM.
 *
 * Vì sao thử lại thay vì chờ máy mở khóa: lúc máy vừa khởi động (Direct Boot) dịch vụ trợ năng được gắn rất sớm, khi một số dịch vụ hệ thống (âm thanh, đọc văn bản,
 * cửa sổ) có thể chưa sẵn sàng; lỗi kiểu đó tự hết sau vài giây. Không thử lại thì người dùng nghe câm ở màn hình nhập mã cho tới khi có người mở khóa giúp.
 * Độ trễ tăng dần để không dồn việc lúc hệ thống còn bận khởi động; có giới hạn số lần để lỗi cố định không lặp mãi (mỗi lần thử đều ghi nhật ký).
 */
object SessionRetryPolicy {

    /** Độ trễ (ms) trước lần thử thứ 1, 2, 3...; tổng cộng khoảng hai phút. */
    val DELAYS_MS: List<Long> = listOf(1_000L, 2_000L, 4_000L, 8_000L, 15_000L, 30_000L, 60_000L)

    /** Độ trễ trước lần thử số [attempt] (đếm từ 0), hoặc null khi đã hết lượt hoặc [attempt] không hợp lệ (khi đó chỉ còn chờ máy mở khóa). */
    fun delayBefore(attempt: Int): Long? = DELAYS_MS.getOrNull(attempt)
}

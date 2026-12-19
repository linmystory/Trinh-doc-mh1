package com.example.vnscreenreader.vision

/**
 * Cách đưa ảnh về đứng thẳng theo thẻ Orientation của EXIF (ảnh chụp từ thư viện thường nằm ngang kèm thẻ xoay). Cần xoay THẬT điểm ảnh chứ không
 * chỉ truyền góc cho ML Kit, vì ảnh gửi AI đám mây được nén lại (xóa EXIF) và mô hình phải thấy ảnh đúng chiều.
 *
 * Thứ tự áp dụng: LẬT NGANG trước (nếu [Transform.flipHorizontal]) rồi mới xoay [Transform.degrees] độ thuận chiều kim đồng hồ.
 * Giá trị Orientation theo chuẩn EXIF: 1 bình thường, 2 lật ngang, 3 xoay 180, 4 lật dọc, 5 chuyển vị, 6 xoay 90, 7 chuyển vị ngược, 8 xoay 270.
 */
object ExifRotation {
    data class Transform(val degrees: Int, val flipHorizontal: Boolean) {
        val isIdentity: Boolean get() = degrees == 0 && !flipHorizontal

        /** Xoay 90/270 độ thì rộng và cao đổi chỗ. */
        val swapsAxes: Boolean get() = degrees == 90 || degrees == 270
    }

    val IDENTITY = Transform(0, false)

    /** Giá trị lạ (0, âm, quá 8) coi như không cần xoay: ảnh hiện nguyên trạng còn hơn bị xoay sai. */
    fun transform(orientation: Int): Transform = when (orientation) {
        2 -> Transform(0, true)
        3 -> Transform(180, false)
        4 -> Transform(180, true)
        5 -> Transform(270, true)
        6 -> Transform(90, false)
        7 -> Transform(90, true)
        8 -> Transform(270, false)
        else -> IDENTITY
    }
}

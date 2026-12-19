package com.example.vnscreenreader.core

/**
 * Đọc giá trị `Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES`: danh sách dịch vụ trợ năng người dùng đã bật, các mục cách nhau bằng dấu hai chấm, mỗi mục là
 * `gói/lớp` (lớp có thể viết tắt `.Lớp` so với gói). Thuần hàm để kiểm thử.
 *
 * Dùng cho nhật ký chẩn đoán: khi hệ thống gỡ liên kết dịch vụ ([android.accessibilityservice.AccessibilityService.onUnbind]), biết dịch vụ còn nằm trong danh sách
 * đã bật hay không là cách duy nhất phân biệt "người dùng tắt" (phím tắt âm lượng, cài đặt) với "hệ thống tự gỡ" (tiến trình bị dừng, cập nhật ứng dụng).
 */
object AccessibilitySetting {

    /** Dịch vụ [className] của gói [packageName] có nằm trong danh sách [setting] không? null hoặc rỗng = chưa bật dịch vụ nào. */
    fun isEnabled(setting: String?, packageName: String, className: String): Boolean {
        if (setting == null) return false
        return setting.split(SEPARATOR).any { matches(it.trim(), packageName, className) }
    }

    private fun matches(entry: String, packageName: String, className: String): Boolean {
        val slash = entry.indexOf('/')
        // Không có dấu gạch chéo: không phải mục `gói/lớp`. Thiếu gói hoặc thiếu lớp thì không bao giờ bằng tên gói/lớp thật nên không khớp nhầm.
        if (slash < 0) return false
        val pkg = entry.substring(0, slash)
        val cls = entry.substring(slash + 1).let { if (it.startsWith('.')) pkg + it else it }
        return pkg == packageName && cls == className
    }

    private const val SEPARATOR = ':'
}

package com.example.vnscreenreader.service

/**
 * Cầu nối trong cùng tiến trình giữa màn hình camera ([com.example.vnscreenreader.camera.CameraActivity]) và giọng đọc của phiên
 * đang chạy, để kết quả nhận diện được đọc bằng ĐÚNG giọng/tốc độ người dùng đã chọn. Phiên đăng ký khi bắt đầu và PHẢI gỡ khi
 * đóng để không giữ tham chiếu tới dịch vụ đã hủy (rò rỉ bộ nhớ).
 */
object CameraSpeechBridge {

    @Volatile private var speaker: ((String, Boolean) -> Unit)? = null

    fun register(newSpeaker: (String, Boolean) -> Unit) {
        speaker = newSpeaker
    }

    fun clear() {
        speaker = null
    }

    /** Có phiên đọc đang chạy để nhận lời nói không (màn hình camera dùng để quyết định có cần tự thông báo bằng chữ). */
    val isAvailable: Boolean get() = speaker != null

    /** @return false nếu dịch vụ không chạy (không có ai đọc). */
    fun speak(text: String, interrupt: Boolean = true): Boolean {
        val current = speaker ?: return false
        current(text, interrupt)
        return true
    }
}

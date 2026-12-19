package com.example.vnscreenreader.core

/**
 * Quyết định "nghe/cúp máy" từ chế độ âm thanh hiện tại của hệ thống ([android.media.AudioManager.getMode]).
 *
 * Vì sao dùng chế độ âm thanh thay vì trạng thái điện thoại: không cần thêm quyền nào và không cần bộ nhận PHONE_STATE (bộ nhận đó chỉ có khi
 * người dùng bật "đọc người gọi" và đã cấp quyền). Telecom đặt MODE_RINGTONE lúc đổ chuông và MODE_IN_CALL khi đang đàm thoại; ứng dụng gọi
 * qua mạng đặt MODE_IN_COMMUNICATION. Thuần hàm để kiểm thử JVM; mã Android chỉ việc đọc `audio.mode` rồi hỏi ở đây.
 *
 * Quy tắc an toàn: cử chỉ phát/tạm dừng nhạc CHỈ được nghe máy (lúc đang đổ chuông), KHÔNG BAO GIỜ cúp máy, vì hai ngón chạm hai lần rất dễ
 * lỡ tay; muốn cúp máy phải gán cử chỉ riêng cho "Nghe hoặc cúp máy" ([forExplicit]).
 */
object CallActionPolicy {
    // Hằng AudioManager.MODE_*, khai báo lại để kiểm thử JVM không phụ thuộc Android (cùng cách [VolumeStreamPolicy]).
    const val MODE_NORMAL = 0
    const val MODE_RINGTONE = 1
    const val MODE_IN_CALL = 2
    const val MODE_IN_COMMUNICATION = 3

    /** Tình trạng cuộc gọi suy ra từ chế độ âm thanh. [OTHER] gồm cả "không có cuộc gọi" lẫn "không biết" (ví dụ chuông im lặng). */
    enum class CallState { RINGING, IN_CALL, OTHER }

    /** Việc cử chỉ phát/tạm dừng nhạc phải làm. */
    enum class MediaGesture { PLAY_PAUSE, ANSWER }

    /** Việc cử chỉ "Nghe hoặc cúp máy" phải làm; [SEND] = không rõ trạng thái, vẫn gửi nút tai nghe vì người dùng đã yêu cầu rõ. */
    enum class Explicit { ANSWER, END, SEND }

    fun stateOf(audioMode: Int): CallState = when (audioMode) {
        MODE_RINGTONE -> CallState.RINGING
        MODE_IN_CALL, MODE_IN_COMMUNICATION -> CallState.IN_CALL
        else -> CallState.OTHER
    }

    /** Đang đổ chuông thì cử chỉ phát/tạm dừng nhạc nghe máy; mọi trường hợp khác vẫn là phát/tạm dừng nhạc như trước. */
    fun forMediaGesture(state: CallState): MediaGesture =
        if (state == CallState.RINGING) MediaGesture.ANSWER else MediaGesture.PLAY_PAUSE

    fun forExplicit(state: CallState): Explicit = when (state) {
        CallState.RINGING -> Explicit.ANSWER
        CallState.IN_CALL -> Explicit.END
        CallState.OTHER -> Explicit.SEND
    }
}

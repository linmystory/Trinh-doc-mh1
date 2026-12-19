package com.example.vnscreenreader.core

/**
 * Quản lý gói ngôn ngữ dịch trên máy (cổng trừu tượng: cài đặt thật dùng ML Kit nằm ở `ai/mlkit`, tách ra để phần còn lại biên dịch và kiểm thử được
 * mà không cần thư viện). Mọi hàm CHẶN luồng gọi (đĩa, mạng): chỉ gọi từ luồng nền, ví dụ `Dispatchers.IO`.
 */
interface TranslationModels {
    /** Mã ngôn ngữ của các gói đã tải. */
    fun downloaded(): Result<Set<String>>

    /**
     * Tải gói cho [languages] (đã bỏ trùng). [cellular] = cho phép dùng dữ liệu di động, ngược lại chỉ Wi-Fi.
     * Chặn tới khi tải xong hoặc lỗi; tên gói lỗi nằm trong ngoại lệ của [Result].
     */
    fun download(languages: List<String>, cellular: Boolean): Result<Unit>

    fun delete(language: String): Result<Unit>
}

/** Tải/xóa gói lỗi. [languages] là MÃ ngôn ngữ của các gói lỗi (không bao giờ chứa văn bản của người dùng). */
class TranslationModelException(val languages: List<String>, cause: Throwable? = null) :
    Exception("model:" + languages.joinToString(","), cause)

/** Việc cần tải khi bấm "tải gói cho các ngôn ngữ đã chọn". */
object TranslationModelPlan {
    /**
     * Các ngôn ngữ cần có gói cho cặp ([source], [target]). Nguồn cố định: nguồn + đích. Nguồn tự động: đích + tiếng Anh (cầu nối của ML Kit cho mọi cặp
     * không có tiếng Anh, và là nguồn phổ biến nhất); các gói khác tự tải ở lần đầu cần dùng. Kết quả không trùng, giữ thứ tự.
     */
    fun languagesFor(source: String, target: String): List<String> {
        val wanted = if (source == TranslationLanguages.AUTO) listOf(target, TranslationLanguages.ENGLISH) else listOf(source, target)
        return wanted.filter { TranslationLanguages.isSupported(it) }.distinct()
    }
}

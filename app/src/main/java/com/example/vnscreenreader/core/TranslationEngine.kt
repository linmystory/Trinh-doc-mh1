package com.example.vnscreenreader.core

/** Hai nguồn dịch: mô hình ML Kit chạy trên máy, và AI đám mây dùng khóa API của người dùng. */
enum class EngineKind { ON_DEVICE, CLOUD }

/** Thứ tự dùng các engine. Mặc định [ON_DEVICE_ONLY]: không có gì rời khỏi máy nếu người dùng không tự đổi VÀ đồng ý riêng cho việc dịch. */
enum class TranslationEngineMode(val pref: Int) {
    ON_DEVICE_ONLY(0),
    ON_DEVICE_THEN_CLOUD(1),
    CLOUD_THEN_ON_DEVICE(2),
    CLOUD_ONLY(3);

    /** Thứ tự engine được thử. [cloudAllowed] = đã bật AI đám mây, có khóa và người dùng đã đồng ý dịch bằng đám mây. Rỗng = không engine nào được dùng. */
    fun chain(cloudAllowed: Boolean): List<EngineKind> = when (this) {
        ON_DEVICE_ONLY -> listOf(EngineKind.ON_DEVICE)
        ON_DEVICE_THEN_CLOUD -> if (cloudAllowed) listOf(EngineKind.ON_DEVICE, EngineKind.CLOUD) else listOf(EngineKind.ON_DEVICE)
        CLOUD_THEN_ON_DEVICE -> if (cloudAllowed) listOf(EngineKind.CLOUD, EngineKind.ON_DEVICE) else listOf(EngineKind.ON_DEVICE)
        CLOUD_ONLY -> if (cloudAllowed) listOf(EngineKind.CLOUD) else emptyList()
    }

    companion object {
        fun fromPref(value: Int): TranslationEngineMode = entries.firstOrNull { it.pref == value } ?: ON_DEVICE_ONLY
    }
}

/** Cách đọc khi có bản dịch. */
enum class TranslationReadMode(val pref: Int) {
    /** Chỉ đọc bản dịch (chờ ngắn cho bản dịch xong). */
    TRANSLATION_ONLY(0),

    /** Đọc ngay bản gốc, rồi đọc bản dịch khi xong (không bao giờ phải chờ). */
    ORIGINAL_THEN_TRANSLATION(1);

    companion object {
        fun fromPref(value: Int): TranslationReadMode = entries.firstOrNull { it.pref == value } ?: TRANSLATION_ONLY
    }
}

/** Vì sao một engine chưa dùng được lúc này. Không phải lỗi dịch nên không làm engine bị tạm nghỉ. */
enum class UnavailableReason {
    /** Gói ngôn ngữ đang tải. */
    MODEL_DOWNLOADING,

    /** Chưa có gói ngôn ngữ và việc tải vừa thất bại (sẽ thử lại sau). */
    MODEL_MISSING,

    /** Cài đặt không cho dùng engine này (chưa đồng ý gửi đám mây, hoặc chế độ chỉ-đám-mây mà đám mây chưa sẵn sàng). */
    NOT_ALLOWED,

    OFFLINE,

    /** Cặp ngôn ngữ ngoài danh sách. */
    UNSUPPORTED_PAIR,

    /** Chưa sẵn sàng nói chung: thiếu khóa/mô hình, đang tạm nghỉ sau lỗi liên tiếp. */
    NOT_READY,

    /** Chạm trần số lần gọi đám mây mỗi phút. */
    RATE_LIMITED,
}

/** Kết quả của MỘT engine cho MỘT đoạn văn bản. */
sealed interface EngineResult {
    data class Ok(val text: String) : EngineResult

    /** Chưa dùng được lúc này; thử engine kế tiếp. [languages] = các ngôn ngữ liên quan (để báo "đang tải gói ...") */
    data class Unavailable(val reason: UnavailableReason, val languages: List<String> = emptyList()) : EngineResult

    /** Lỗi thoáng qua (hết giờ, nhà cung cấp lỗi, kết quả hỏng): thử engine kế tiếp và cho engine này nghỉ một lúc. [reason] chỉ để ghi nhật ký, KHÔNG chứa nội dung văn bản. */
    data class Failed(val reason: String) : EngineResult
}

/** Một engine dịch. Hàm CHẶN luồng gọi (mạng, mô hình): chỉ [TranslationCoordinator] gọi, ở luồng nền của nó. */
interface TranslationEngine {
    val kind: EngineKind

    /** [source] = null khi chưa chắc ngôn ngữ nguồn (chỉ engine đám mây dịch được trong trường hợp đó; engine trên máy trả Unavailable). */
    fun translate(text: String, source: String?, target: String): EngineResult

    /** Giải phóng tài nguyên giữ lâu (mô hình đã nạp vào RAM). Mặc định không có gì. Gọi một lần khi phiên đọc kết thúc. */
    fun close() {}
}

/** Nhận diện ngôn ngữ của một đoạn chữ; trả mã ML Kit hoặc null nếu không chắc. Chặn luồng gọi (ngắn). */
fun interface LanguageDetector {
    fun detect(text: String): String?
}

/** Sự kiện về gói ngôn ngữ trên máy, để báo cho người dùng nghe được (họ không nhìn thấy tiến trình tải). [languages] là mã ngôn ngữ. */
sealed interface ModelEvent {
    val languages: List<String>

    data class Downloading(override val languages: List<String>) : ModelEvent
    data class Ready(override val languages: List<String>) : ModelEvent
    data class Failed(override val languages: List<String>) : ModelEvent
}

fun interface ModelEventListener {
    fun onModelEvent(event: ModelEvent)
}

/** Cài đặt dịch tại thời điểm gọi (ảnh chụp bất biến). */
data class TranslationConfig(
    /** [TranslationLanguages.AUTO] hoặc một mã ngôn ngữ. */
    val source: String,
    val target: String,
    val mode: TranslationEngineMode,
    /** Đã bật AI đám mây + có khóa + người dùng đã đồng ý RIÊNG việc dịch bằng đám mây cho nhà cung cấp hiện tại. */
    val cloudAllowed: Boolean,
)

enum class NotNeededReason {
    /** Chữ không đáng dịch (số, mã, địa chỉ, từ viết tắt...). */
    NOT_TEXT,

    /** Đã là ngôn ngữ đích. */
    SAME_LANGUAGE,

    /** Chữ viết/ngôn ngữ không khớp ngôn ngữ nguồn mà người dùng đã cố định. */
    SOURCE_MISMATCH,
}

sealed interface TranslationResult {
    /** [engine] = null khi lấy từ bộ nhớ đệm mà engine gốc không còn được ghi nhận. */
    data class Translated(val text: String, val engine: EngineKind?, val fromCache: Boolean) : TranslationResult

    data class NotNeeded(val reason: NotNeededReason) : TranslationResult

    /** Chưa engine nào dùng được. [reason]/[languages] của engine đầu tiên báo "chưa dùng được". */
    data class Unavailable(val reason: UnavailableReason, val languages: List<String> = emptyList()) : TranslationResult

    data class Failed(val reason: String) : TranslationResult

    /** Người chờ đã hủy (cử chỉ mới, đổi phần tử) hoặc bộ điều phối đã đóng. */
    data object Cancelled : TranslationResult
}

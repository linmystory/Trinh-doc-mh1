package com.example.vnscreenreader.core

import java.text.Collator
import java.util.Locale

/** Một ngôn ngữ trong danh sách chọn: [tag] là mã ML Kit (BCP-47 rút gọn), [name] là tên theo ngôn ngữ giao diện. */
data class LanguageOption(val tag: String, val name: String)

/**
 * Ngôn ngữ dịch. Danh sách là 59 ngôn ngữ của ML Kit Translation (trang "Language support" của Google, đối chiếu 2026-12).
 * Engine đám mây dịch được nhiều hơn, nhưng cả hai engine dùng chung MỘT danh sách để đổi chỗ cho nhau mà không đổi cài đặt.
 */
object TranslationLanguages {
    /** Giá trị cài đặt "ngôn ngữ nguồn = tự động"; không bao giờ trùng một mã ngôn ngữ thật. */
    const val AUTO = "auto"
    const val VIETNAMESE = "vi"
    const val DEFAULT_TARGET = VIETNAMESE
    const val ENGLISH = "en"

    /** Mã → tên tiếng Anh (cũng là tên đưa vào lời nhắc đám mây). Thứ tự = thứ tự bảng của Google. */
    private val ENGLISH_NAMES: Map<String, String> = linkedMapOf(
        "af" to "Afrikaans", "ar" to "Arabic", "be" to "Belarusian", "bg" to "Bulgarian", "bn" to "Bengali", "ca" to "Catalan",
        "cs" to "Czech", "cy" to "Welsh", "da" to "Danish", "de" to "German", "el" to "Greek", "en" to "English",
        "eo" to "Esperanto", "es" to "Spanish", "et" to "Estonian", "fa" to "Persian", "fi" to "Finnish", "fr" to "French",
        "ga" to "Irish", "gl" to "Galician", "gu" to "Gujarati", "he" to "Hebrew", "hi" to "Hindi", "hr" to "Croatian",
        "ht" to "Haitian Creole", "hu" to "Hungarian", "id" to "Indonesian", "is" to "Icelandic", "it" to "Italian",
        "ja" to "Japanese", "ka" to "Georgian", "kn" to "Kannada", "ko" to "Korean", "lt" to "Lithuanian", "lv" to "Latvian",
        "mk" to "Macedonian", "mr" to "Marathi", "ms" to "Malay", "mt" to "Maltese", "nl" to "Dutch", "no" to "Norwegian",
        "pl" to "Polish", "pt" to "Portuguese", "ro" to "Romanian", "ru" to "Russian", "sk" to "Slovak", "sl" to "Slovenian",
        "sq" to "Albanian", "sv" to "Swedish", "sw" to "Swahili", "ta" to "Tamil", "te" to "Telugu", "th" to "Thai",
        "tl" to "Tagalog", "tr" to "Turkish", "uk" to "Ukrainian", "ur" to "Urdu", "vi" to "Vietnamese", "zh" to "Chinese",
    )

    val TAGS: List<String> = ENGLISH_NAMES.keys.toList()
    private val SUPPORTED: Set<String> = TAGS.toHashSet()

    /** Ngôn ngữ dùng chữ không phải La-tinh: mã dạng "xx-Latn" của chúng là chữ phiên âm, không có mô hình dịch riêng. */
    private val NON_LATIN: Set<String> = setOf(
        "ar", "be", "bg", "bn", "el", "fa", "gu", "he", "hi", "ja", "ka", "kn", "ko", "mk", "mr", "ru", "ta", "te", "th", "uk", "ur", "zh",
    )

    fun isSupported(tag: String?): Boolean = tag != null && tag in SUPPORTED

    /** Ngôn ngữ đích hợp lệ; giá trị lạ (cài đặt cũ/hỏng, tệp sao lưu sửa tay) rơi về tiếng Việt. */
    fun normalizeTarget(raw: String?): String = raw?.trim()?.lowercase(Locale.ROOT)?.takeIf { it in SUPPORTED } ?: DEFAULT_TARGET

    /** Ngôn ngữ nguồn hợp lệ: [AUTO] hoặc một mã trong danh sách; giá trị lạ rơi về [AUTO]. */
    fun normalizeSource(raw: String?): String = raw?.trim()?.lowercase(Locale.ROOT)?.takeIf { it == AUTO || it in SUPPORTED } ?: AUTO

    /** Tên tiếng Anh dùng trong lời nhắc đám mây; mã lạ trả lại chính mã đã lọc (không bao giờ chứa ký tự ngoài chữ cái). */
    fun englishName(tag: String): String = ENGLISH_NAMES[tag] ?: tag.filter { it.isLetter() }.take(8).ifEmpty { "English" }

    /**
     * Đưa mã do bộ nhận diện ngôn ngữ trả về về mã ML Kit. null = không dịch được: không rõ ("und"), chữ phiên âm của ngôn ngữ không
     * dùng chữ La-tinh ("ja-Latn"), hoặc ngôn ngữ ngoài danh sách.
     */
    fun fromDetected(raw: String?): String? {
        val s = raw?.trim()?.lowercase(Locale.ROOT)?.replace('_', '-') ?: return null
        if (s.isEmpty() || s == "und") return null
        val parts = s.split('-')
        val primary = when (val p = parts[0]) {
            "iw" -> "he"
            "in" -> "id"
            "nb", "nn" -> "no"
            "fil" -> "tl"
            else -> p
        }
        if (primary in NON_LATIN && parts.drop(1).any { it == "latn" }) return null
        return primary.takeIf { it in SUPPORTED }
    }

    /** Tên hiển thị theo [locale]; hệ thống không có tên thì dùng tên tiếng Anh. */
    fun displayName(tag: String, locale: Locale): String {
        val localized = Locale.forLanguageTag(tag).getDisplayLanguage(locale).trim()
        return if (localized.isEmpty() || localized.equals(tag, ignoreCase = true)) ENGLISH_NAMES[tag] ?: tag else localized
    }

    /** Danh sách để chọn, xếp theo tên hiển thị (so sánh theo quy tắc của [locale]). */
    fun options(locale: Locale): List<LanguageOption> {
        val collator = Collator.getInstance(locale)
        return TAGS.map { LanguageOption(it, displayName(it, locale)) }.sortedWith { a, b -> collator.compare(a.name, b.name) }
    }
}

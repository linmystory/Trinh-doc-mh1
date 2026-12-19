package com.example.vnscreenreader.core

import java.text.Normalizer
import java.util.EnumMap

/** Nhóm chữ viết đủ để phân biệt các ngôn ngữ trong danh sách dịch. */
enum class ScriptClass { LATIN, CYRILLIC, ARABIC, HAN, KANA, HANGUL, DEVANAGARI, THAI, HEBREW, GREEK, GEORGIAN, BENGALI, GUJARATI, KANNADA, TAMIL, TELUGU, OTHER }

/**
 * Đoán ngôn ngữ từ chữ viết, rẻ và không cần mô hình: loại sớm văn bản chắc chắn không thuộc ngôn ngữ nguồn đã chọn, nhận ra tiếng Việt
 * (để không dịch ngược), và nhận diện các ngôn ngữ mà chữ viết đã đủ phân biệt. Phần còn lại (La-tinh, Kirin, Ả Rập...) nhờ bộ nhận
 * diện ngôn ngữ của ML Kit quyết định.
 */
object LanguageGuess {
    /** Tỷ lệ chữ cái tối thiểu thuộc chữ viết mong đợi để coi văn bản "hợp" một ngôn ngữ nguồn đã cố định (văn bản trộn La-tinh/Hán vẫn hợp). */
    private const val COMPATIBLE_SHARE = 0.3

    /** Chữ Hán/Kana/Hàn chiếm từ ngần này tổng chữ cái trở lên thì coi văn bản là CJK dù có lẫn chữ La-tinh ("WiFi 设置"). */
    private const val CJK_SHARE = 0.3

    private fun classOf(cp: Int): ScriptClass = when (Character.UnicodeScript.of(cp)) {
        Character.UnicodeScript.LATIN -> ScriptClass.LATIN
        Character.UnicodeScript.CYRILLIC -> ScriptClass.CYRILLIC
        Character.UnicodeScript.ARABIC -> ScriptClass.ARABIC
        Character.UnicodeScript.HAN -> ScriptClass.HAN
        Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA -> ScriptClass.KANA
        Character.UnicodeScript.HANGUL -> ScriptClass.HANGUL
        Character.UnicodeScript.DEVANAGARI -> ScriptClass.DEVANAGARI
        Character.UnicodeScript.THAI -> ScriptClass.THAI
        Character.UnicodeScript.HEBREW -> ScriptClass.HEBREW
        Character.UnicodeScript.GREEK -> ScriptClass.GREEK
        Character.UnicodeScript.GEORGIAN -> ScriptClass.GEORGIAN
        Character.UnicodeScript.BENGALI -> ScriptClass.BENGALI
        Character.UnicodeScript.GUJARATI -> ScriptClass.GUJARATI
        Character.UnicodeScript.KANNADA -> ScriptClass.KANNADA
        Character.UnicodeScript.TAMIL -> ScriptClass.TAMIL
        Character.UnicodeScript.TELUGU -> ScriptClass.TELUGU
        else -> ScriptClass.OTHER
    }

    /** Số chữ cái theo từng chữ viết (bỏ số, dấu câu, khoảng trắng, biểu tượng). */
    fun letterCounts(text: String): Map<ScriptClass, Int> {
        val counts = EnumMap<ScriptClass, Int>(ScriptClass::class.java)
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            if (!Character.isLetter(cp)) continue
            val cls = classOf(cp)
            counts[cls] = (counts[cls] ?: 0) + 1
        }
        return counts
    }

    /** Chữ viết chủ đạo của văn bản; null nếu không có chữ cái nào. */
    fun dominantScript(text: String): ScriptClass? {
        val counts = letterCounts(text)
        val total = counts.values.sum()
        if (total == 0) return null
        val kana = counts[ScriptClass.KANA] ?: 0
        val hangul = counts[ScriptClass.HANGUL] ?: 0
        val han = counts[ScriptClass.HAN] ?: 0
        // Kana chỉ có trong tiếng Nhật, Hangul chỉ có trong tiếng Hàn: chỉ cần xuất hiện là đủ, vì Hán tự đứng chung không nói được gì.
        if ((kana + han + hangul).toDouble() / total >= CJK_SHARE) {
            return when {
                kana > 0 -> ScriptClass.KANA
                hangul > 0 -> ScriptClass.HANGUL
                else -> ScriptClass.HAN
            }
        }
        return counts.entries.maxWith(compareBy<Map.Entry<ScriptClass, Int>> { it.value }.thenBy { -it.key.ordinal }).key
    }

    /** Ngôn ngữ duy nhất dùng chữ viết này trong danh sách dịch; null nếu chữ viết dùng chung cho nhiều ngôn ngữ. */
    fun certainLanguage(script: ScriptClass): String? = when (script) {
        ScriptClass.KANA -> "ja"
        ScriptClass.HANGUL -> "ko"
        ScriptClass.THAI -> "th"
        ScriptClass.HEBREW -> "he"
        ScriptClass.GREEK -> "el"
        ScriptClass.GEORGIAN -> "ka"
        ScriptClass.BENGALI -> "bn"
        ScriptClass.GUJARATI -> "gu"
        ScriptClass.KANNADA -> "kn"
        ScriptClass.TAMIL -> "ta"
        ScriptClass.TELUGU -> "te"
        else -> null
    }

    /** Ngôn ngữ phổ biến nhất của chữ viết dùng chung, chỉ để dự phòng khi bộ nhận diện không chắc. La-tinh/khác: null (người gọi tự chọn). */
    fun defaultLanguage(script: ScriptClass): String? = certainLanguage(script) ?: when (script) {
        ScriptClass.CYRILLIC -> "ru"
        ScriptClass.ARABIC -> "ar"
        ScriptClass.HAN -> "zh"
        ScriptClass.DEVANAGARI -> "hi"
        else -> null
    }

    private val ARABIC_SCRIPT_LANGS = setOf("ar", "fa", "ur")
    private val CYRILLIC_LANGS = setOf("be", "bg", "mk", "ru", "uk")

    /** Chữ viết mà một ngôn ngữ nguồn đã cố định được kỳ vọng dùng. Mọi ngôn ngữ còn lại trong danh sách dùng chữ La-tinh. */
    fun expectedScripts(tag: String): Set<ScriptClass> = when {
        tag in ARABIC_SCRIPT_LANGS -> setOf(ScriptClass.ARABIC)
        tag in CYRILLIC_LANGS -> setOf(ScriptClass.CYRILLIC)
        tag == "zh" -> setOf(ScriptClass.HAN)
        tag == "ja" -> setOf(ScriptClass.KANA, ScriptClass.HAN)
        tag == "ko" -> setOf(ScriptClass.HANGUL, ScriptClass.HAN)
        tag == "hi" || tag == "mr" -> setOf(ScriptClass.DEVANAGARI)
        tag == "th" -> setOf(ScriptClass.THAI)
        tag == "he" -> setOf(ScriptClass.HEBREW)
        tag == "el" -> setOf(ScriptClass.GREEK)
        tag == "ka" -> setOf(ScriptClass.GEORGIAN)
        tag == "bn" -> setOf(ScriptClass.BENGALI)
        tag == "gu" -> setOf(ScriptClass.GUJARATI)
        tag == "kn" -> setOf(ScriptClass.KANNADA)
        tag == "ta" -> setOf(ScriptClass.TAMIL)
        tag == "te" -> setOf(ScriptClass.TELUGU)
        else -> setOf(ScriptClass.LATIN)
    }

    /** Chữ viết của [text] có hợp với ngôn ngữ nguồn [tag] đã cố định không? Văn bản không có chữ cái thì không hợp. */
    fun compatible(tag: String, text: String): Boolean {
        val counts = letterCounts(text)
        val total = counts.values.sum()
        if (total == 0) return false
        val expected = expectedScripts(tag)
        val matching = counts.entries.sumOf { if (it.key in expected) it.value else 0 }
        return matching.toDouble() / total >= COMPATIBLE_SHARE
    }

    /**
     * Có dấu hiệu chắc chắn của tiếng Việt: đ/Đ, ơ/Ơ, ư/Ư hoặc một nguyên âm có dấu thanh/dấu mũ kép (khối Latin mở rộng bổ sung U+1EA0..U+1EF9).
     * Các chữ â, ê, ô, ă dùng chung với ngôn ngữ khác nên KHÔNG tính. Tiếng Việt viết không dấu không nhận ra được ở đây.
     */
    fun looksVietnamese(text: String): Boolean {
        // Chữ viết ở dạng tổ hợp (e + dấu rời) được chuẩn hóa về dạng dựng sẵn trước khi so, nhưng chỉ khi thật sự có dấu rời (rẻ).
        val s = if (text.any { it in '\u0300'..'\u036F' }) Normalizer.normalize(text, Normalizer.Form.NFC) else text
        return s.any { c -> c == 'đ' || c == 'Đ' || c == 'ơ' || c == 'Ơ' || c == 'ư' || c == 'Ư' || c in 'Ạ'..'ỹ' }
    }
}

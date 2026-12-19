package com.example.vnscreenreader.core

import java.text.Collator
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslationLanguagesTest {

    @Test
    fun hasExactlyFiftyNineUniqueLanguagesAndTheRequiredOnes() {
        assertEquals(59, TranslationLanguages.TAGS.size)
        assertEquals("mã ngôn ngữ không được trùng", 59, TranslationLanguages.TAGS.toSet().size)
        // Yêu cầu của người dùng: ngôn ngữ đích phải chọn được, và phải có tiếng Việt.
        for (tag in listOf("vi", "en", "zh", "ja", "ko", "fr", "es", "ru", "ar", "de")) {
            assertTrue("thiếu $tag", TranslationLanguages.isSupported(tag))
        }
        val shape = Regex("[a-z]{2}")
        TranslationLanguages.TAGS.forEach { assertTrue("mã lạ: $it", shape.matches(it)) }
    }

    @Test
    fun autoIsNeverARealLanguage() {
        assertFalse(TranslationLanguages.isSupported(TranslationLanguages.AUTO))
        assertFalse(TranslationLanguages.isSupported(null))
        assertFalse(TranslationLanguages.isSupported(""))
    }

    @Test
    fun targetNormalizationFallsBackToVietnamese() {
        assertEquals("vi", TranslationLanguages.DEFAULT_TARGET)
        for (raw in listOf(null, "", " ", "xx", "auto", "english", "vi-VN")) {
            assertEquals("giá trị $raw", "vi", TranslationLanguages.normalizeTarget(raw))
        }
        assertEquals("en", TranslationLanguages.normalizeTarget("EN"))
        assertEquals("ja", TranslationLanguages.normalizeTarget(" ja "))
    }

    @Test
    fun sourceNormalizationKeepsAutoAndFallsBackToAuto() {
        for (raw in listOf(null, "", "auto", "AUTO", " Auto ", "xx", "vi-VN")) {
            assertEquals("giá trị $raw", TranslationLanguages.AUTO, TranslationLanguages.normalizeSource(raw))
        }
        assertEquals("fr", TranslationLanguages.normalizeSource("FR"))
        assertEquals("vi", TranslationLanguages.normalizeSource("vi"))
    }

    @Test
    fun detectedCodesAreMappedToMlKitCodes() {
        assertEquals("en", TranslationLanguages.fromDetected("en"))
        assertEquals("he", TranslationLanguages.fromDetected("iw"))
        assertEquals("id", TranslationLanguages.fromDetected("in"))
        assertEquals("no", TranslationLanguages.fromDetected("nb"))
        assertEquals("no", TranslationLanguages.fromDetected("nn"))
        assertEquals("tl", TranslationLanguages.fromDetected("fil"))
        assertEquals("pt", TranslationLanguages.fromDetected("pt-BR"))
        assertEquals("zh", TranslationLanguages.fromDetected("zh_CN"))
        assertEquals("en", TranslationLanguages.fromDetected(" EN_us "))
    }

    @Test
    fun unknownOrTransliteratedDetectionsGiveNull() {
        assertNull(TranslationLanguages.fromDetected(null))
        assertNull(TranslationLanguages.fromDetected(""))
        assertNull(TranslationLanguages.fromDetected("und"))
        assertNull(TranslationLanguages.fromDetected("UND"))
        // Chữ phiên âm La-tinh của ngôn ngữ không dùng chữ La-tinh không có mô hình dịch riêng.
        for (code in listOf("ja-Latn", "zh-Latn", "ru-Latn", "hi-Latn", "ar-Latn", "el-Latn", "bg-Latn", "ko-Latn")) {
            assertNull(code, TranslationLanguages.fromDetected(code))
        }
        // Ngôn ngữ ngoài danh sách.
        assertNull(TranslationLanguages.fromDetected("sr"))
        assertNull(TranslationLanguages.fromDetected("xx"))
    }

    @Test
    fun latinScriptLanguagesKeepTheirLatinTag() {
        // Tiếng Hindi viết bằng chữ La-tinh bị loại, nhưng tiếng Serbia/Bosnia "sr-Latn" không nằm trong danh sách nên cũng null; ngôn ngữ La-tinh thật thì giữ.
        assertEquals("tr", TranslationLanguages.fromDetected("tr-Latn"))
        assertEquals("vi", TranslationLanguages.fromDetected("vi"))
    }

    @Test
    fun displayNamesFollowTheLocaleAndFallBackToEnglishNames() {
        assertEquals("Vietnamese", TranslationLanguages.displayName("vi", Locale.ENGLISH))
        assertEquals("French", TranslationLanguages.displayName("fr", Locale.ENGLISH))
        // Mã không có tên trong hệ thống: không trả chuỗi rỗng.
        assertEquals("xx", TranslationLanguages.displayName("xx", Locale.ENGLISH))
        for (tag in TranslationLanguages.TAGS) {
            assertTrue("tên của $tag rỗng", TranslationLanguages.displayName(tag, Locale.ENGLISH).isNotBlank())
        }
    }

    @Test
    fun optionsListEveryLanguageOnceSortedByName() {
        val options = TranslationLanguages.options(Locale.ENGLISH)
        assertEquals(59, options.size)
        assertEquals(TranslationLanguages.TAGS.toSet(), options.map { it.tag }.toSet())
        assertTrue(options.any { it.tag == "vi" })
        val collator = Collator.getInstance(Locale.ENGLISH)
        for (i in 1 until options.size) {
            assertTrue("sai thứ tự: ${options[i - 1].name} / ${options[i].name}", collator.compare(options[i - 1].name, options[i].name) <= 0)
        }
    }

    @Test
    fun englishNamesForThePromptAreSafe() {
        assertEquals("Vietnamese", TranslationLanguages.englishName("vi"))
        assertEquals("English", TranslationLanguages.englishName("en"))
        // Mã lạ không được đem ký tự điều khiển lời nhắc vào chuỗi: chỉ giữ chữ cái, cắt ngắn.
        assertEquals("ab", TranslationLanguages.englishName("a\"b\n"))
        assertEquals("English", TranslationLanguages.englishName("\"\n<>"))
        assertTrue(TranslationLanguages.englishName("x".repeat(50)).length <= 8)
    }

    @Test
    fun modelPlanForAutoSourceDownloadsTargetAndEnglish() {
        assertEquals(listOf("vi", "en"), TranslationModelPlan.languagesFor("auto", "vi"))
        assertEquals(listOf("en"), TranslationModelPlan.languagesFor("auto", "en"))
        assertEquals(listOf("ja", "vi"), TranslationModelPlan.languagesFor("ja", "vi"))
        assertEquals(listOf("en", "vi"), TranslationModelPlan.languagesFor("en", "vi"))
        assertEquals("nguồn trùng đích chỉ tải một gói", listOf("vi"), TranslationModelPlan.languagesFor("vi", "vi"))
    }

    @Test
    fun modelPlanIgnoresUnsupportedTags() {
        assertEquals(listOf("vi"), TranslationModelPlan.languagesFor("xx", "vi"))
        assertTrue(TranslationModelPlan.languagesFor("xx", "yy").isEmpty())
    }
}

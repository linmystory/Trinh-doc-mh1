package com.example.vnscreenreader.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LanguageGuessTest {

    @Test
    fun lettersAreCountedPerScriptAndIgnoreDigitsAndPunctuation() {
        val counts = LanguageGuess.letterCounts("Hi, 12:30! Привет")
        assertEquals(2, counts[ScriptClass.LATIN])
        assertEquals(6, counts[ScriptClass.CYRILLIC])
        assertEquals(2, counts.size)
        assertTrue(LanguageGuess.letterCounts("123 !?").isEmpty())
    }

    @Test
    fun dominantScriptOfPlainTexts() {
        assertEquals(ScriptClass.LATIN, LanguageGuess.dominantScript("Hello world"))
        assertEquals(ScriptClass.CYRILLIC, LanguageGuess.dominantScript("Привет мир"))
        assertEquals(ScriptClass.ARABIC, LanguageGuess.dominantScript("مرحبا بالعالم"))
        assertEquals(ScriptClass.HAN, LanguageGuess.dominantScript("你好,世界"))
        assertEquals(ScriptClass.KANA, LanguageGuess.dominantScript("こんにちは"))
        assertEquals(ScriptClass.HANGUL, LanguageGuess.dominantScript("안녕하세요"))
        assertEquals(ScriptClass.THAI, LanguageGuess.dominantScript("สวัสดี"))
        assertNull(LanguageGuess.dominantScript("12345 !?"))
        assertNull(LanguageGuess.dominantScript(""))
    }

    @Test
    fun kanaOrHangulWinOverSharedHanCharacters() {
        // Hán tự đứng chung với kana là tiếng Nhật, với Hangul là tiếng Hàn; chỉ Hán tự thì chưa biết (mặc định Trung).
        assertEquals(ScriptClass.KANA, LanguageGuess.dominantScript("日本語のテキスト"))
        assertEquals(ScriptClass.KANA, LanguageGuess.dominantScript("漢字とひらがな"))
        assertEquals(ScriptClass.HANGUL, LanguageGuess.dominantScript("韓国語 한국어"))
        assertEquals(ScriptClass.HAN, LanguageGuess.dominantScript("设置"))
    }

    @Test
    fun cjkMixedWithLatinStillCountsAsCjkOnlyAboveTheShare() {
        assertEquals(ScriptClass.HAN, LanguageGuess.dominantScript("WiFi 设置"))
        assertEquals(ScriptClass.LATIN, LanguageGuess.dominantScript("Press the button 你"))
    }

    @Test
    fun certainLanguageOnlyForScriptsUsedByOneLanguage() {
        assertEquals("ja", LanguageGuess.certainLanguage(ScriptClass.KANA))
        assertEquals("ko", LanguageGuess.certainLanguage(ScriptClass.HANGUL))
        assertEquals("th", LanguageGuess.certainLanguage(ScriptClass.THAI))
        assertEquals("he", LanguageGuess.certainLanguage(ScriptClass.HEBREW))
        assertEquals("el", LanguageGuess.certainLanguage(ScriptClass.GREEK))
        assertEquals("ka", LanguageGuess.certainLanguage(ScriptClass.GEORGIAN))
        assertEquals("bn", LanguageGuess.certainLanguage(ScriptClass.BENGALI))
        assertEquals("gu", LanguageGuess.certainLanguage(ScriptClass.GUJARATI))
        assertEquals("kn", LanguageGuess.certainLanguage(ScriptClass.KANNADA))
        assertEquals("ta", LanguageGuess.certainLanguage(ScriptClass.TAMIL))
        assertEquals("te", LanguageGuess.certainLanguage(ScriptClass.TELUGU))
        for (shared in listOf(ScriptClass.LATIN, ScriptClass.CYRILLIC, ScriptClass.ARABIC, ScriptClass.HAN, ScriptClass.DEVANAGARI, ScriptClass.OTHER)) {
            assertNull("$shared dùng chung nhiều ngôn ngữ", LanguageGuess.certainLanguage(shared))
        }
    }

    @Test
    fun certainLanguagesAreAllSupportedByTheTranslator() {
        for (script in ScriptClass.entries) {
            val tag = LanguageGuess.certainLanguage(script) ?: continue
            assertTrue("$tag không có trong danh sách dịch", TranslationLanguages.isSupported(tag))
        }
    }

    @Test
    fun defaultLanguageFallsBackForSharedScripts() {
        assertEquals("ru", LanguageGuess.defaultLanguage(ScriptClass.CYRILLIC))
        assertEquals("ar", LanguageGuess.defaultLanguage(ScriptClass.ARABIC))
        assertEquals("zh", LanguageGuess.defaultLanguage(ScriptClass.HAN))
        assertEquals("hi", LanguageGuess.defaultLanguage(ScriptClass.DEVANAGARI))
        assertEquals("ja", LanguageGuess.defaultLanguage(ScriptClass.KANA))
        assertNull(LanguageGuess.defaultLanguage(ScriptClass.LATIN))
        assertNull(LanguageGuess.defaultLanguage(ScriptClass.OTHER))
        for (script in ScriptClass.entries) {
            val tag = LanguageGuess.defaultLanguage(script) ?: continue
            assertTrue(TranslationLanguages.isSupported(tag))
        }
    }

    @Test
    fun everyTranslatorLanguageExpectsAtLeastOneScript() {
        for (tag in TranslationLanguages.TAGS) {
            assertTrue("$tag không có chữ viết mong đợi", LanguageGuess.expectedScripts(tag).isNotEmpty())
        }
        assertEquals(setOf(ScriptClass.LATIN), LanguageGuess.expectedScripts("en"))
        assertEquals(setOf(ScriptClass.LATIN), LanguageGuess.expectedScripts("vi"))
        assertEquals(setOf(ScriptClass.KANA, ScriptClass.HAN), LanguageGuess.expectedScripts("ja"))
        assertEquals(setOf(ScriptClass.CYRILLIC), LanguageGuess.expectedScripts("uk"))
        assertEquals(setOf(ScriptClass.ARABIC), LanguageGuess.expectedScripts("ur"))
    }

    @Test
    fun compatibilityWithAFixedSourceLanguage() {
        assertTrue(LanguageGuess.compatible("en", "Hello world"))
        assertTrue(LanguageGuess.compatible("fr", "Paramètres"))
        assertTrue(LanguageGuess.compatible("ru", "Привет мир"))
        assertTrue(LanguageGuess.compatible("zh", "设置"))
        assertTrue(LanguageGuess.compatible("ja", "日本語"))
        assertTrue(LanguageGuess.compatible("ko", "한국어"))
        assertTrue(LanguageGuess.compatible("fa", "سلام"))
        assertFalse(LanguageGuess.compatible("en", "Привет"))
        assertFalse(LanguageGuess.compatible("ru", "Hello"))
        assertFalse(LanguageGuess.compatible("zh", "Hello world"))
        assertFalse("không có chữ cái thì không hợp", LanguageGuess.compatible("en", "12345"))
        assertFalse(LanguageGuess.compatible("en", ""))
    }

    @Test
    fun mixedScriptTextIsCompatibleOnlyAboveTheShare() {
        // "WiFi" (4 La-tinh) + "设置" (2 Hán) = 2/6 Hán: hợp với tiếng Trung (>= 30%), và 4/6 La-tinh hợp với tiếng Anh.
        assertTrue(LanguageGuess.compatible("zh", "WiFi 设置"))
        assertTrue(LanguageGuess.compatible("en", "WiFi 设置"))
        // 2 La-tinh trên 8 chữ cái = 25% < 30%: không hợp tiếng Anh.
        assertFalse(LanguageGuess.compatible("en", "设置设置设置 OK"))
    }

    @Test
    fun vietnameseIsRecognizedByItsOwnLetters() {
        assertTrue(LanguageGuess.looksVietnamese("Cài đặt"))
        assertTrue(LanguageGuess.looksVietnamese("Tiếng Việt"))
        assertTrue(LanguageGuess.looksVietnamese("Ngôn ngữ"))
        assertTrue(LanguageGuess.looksVietnamese("Ơn trời"))
        assertTrue(LanguageGuess.looksVietnamese("ĐÀ NẴNG"))
        assertTrue(LanguageGuess.looksVietnamese("Mưa"))
    }

    @Test
    fun accentedLettersSharedWithOtherLanguagesDoNotCount() {
        for (text in listOf("Hello", "Bonjour à tous", "café", "Zażółć gęślą jaźń", "Român", "über", "Cai dat", "naïve", "Ça va", "ăn")) {
            assertFalse("không phải tiếng Việt: $text", LanguageGuess.looksVietnamese(text))
        }
    }

    @Test
    fun decomposedVietnameseIsNormalizedBeforeTheCheck() {
        // "Tiếng" viết dạng tổ hợp: e + dấu mũ + dấu sắc rời.
        assertTrue(LanguageGuess.looksVietnamese("Tie\u0302\u0301ng"))
        // "ạ" tổ hợp: a + dấu chấm dưới.
        assertTrue(LanguageGuess.looksVietnamese("a\u0323"))
        // Dấu rời trên chữ không thành chữ Việt vẫn không đúng.
        assertFalse(LanguageGuess.looksVietnamese("cafe\u0301"))
    }
}

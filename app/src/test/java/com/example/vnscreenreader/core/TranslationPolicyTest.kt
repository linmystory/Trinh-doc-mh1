package com.example.vnscreenreader.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslationPolicyTest {

    @Test
    fun normalizeCollapsesSpacesAndTrims() {
        assertEquals("Hello world", TranslationPolicy.normalize("  Hello   world  "))
        assertEquals("a b", TranslationPolicy.normalize("a\t\t b"))
        assertEquals("a b", TranslationPolicy.normalize("a\u00A0\u00A0b"))
        assertEquals("a b", TranslationPolicy.normalize("a\u2007b"))
        assertEquals("a b", TranslationPolicy.normalize("a\u202Fb"))
        assertEquals("", TranslationPolicy.normalize("   \n \t "))
    }

    @Test
    fun normalizeUnifiesNewlinesAndLimitsBlankLines() {
        assertEquals("a\nb", TranslationPolicy.normalize("a\r\nb"))
        assertEquals("a\nb", TranslationPolicy.normalize("a\n b"))
        assertEquals("a\n\nb", TranslationPolicy.normalize("a\n\n\n\n\nb"))
        assertEquals("a\nb", TranslationPolicy.normalize("\n\na\nb\n\n"))
    }

    @Test
    fun normalizeDropsInvisibleAndControlCharacters() {
        assertEquals("hello", TranslationPolicy.normalize("he\u200Bllo"))
        assertEquals("hello", TranslationPolicy.normalize("hel\u200C\u200Dlo"))
        assertEquals("hello", TranslationPolicy.normalize("\uFEFFhello"))
        // Ký tự điều khiển chiều chữ có thể giấu hoặc đảo chữ: bỏ hết.
        assertEquals("abc", TranslationPolicy.normalize("a\u202Eb\u202Cc"))
        assertEquals("abc", TranslationPolicy.normalize("a\u2066b\u2069c"))
        assertEquals("ab", TranslationPolicy.normalize("a\u0007b"))
        assertEquals("ab", TranslationPolicy.normalize("a\u0000b"))
    }

    @Test
    fun normalizeKeepsRealTextIntact() {
        for (text in listOf("Cài đặt Wi-Fi", "設定", "Настройки", "مرحبا", "😀 ok", "Tiếng Việt: 100%")) {
            assertEquals(text, TranslationPolicy.normalize(text))
        }
    }

    @Test
    fun normalizeIsIdempotent() {
        for (text in listOf("  a \t b\r\n\r\n\r\n c  ", "x\u200By\u202Ez", "\n\n\n", "a\n b \n\n\n c")) {
            val once = TranslationPolicy.normalize(text)
            assertEquals(once, TranslationPolicy.normalize(once))
        }
    }

    @Test
    fun ordinaryTextIsWorthTranslating() {
        for (text in listOf("Settings", "Wi-Fi", "Hello world", "Cài đặt", "Page 1 of 10", "HELLO", "Привет", "مرحبا", "Don't show again", "Sign in with Google")) {
            assertTrue("nên dịch: $text", TranslationPolicy.shouldTranslate(text))
        }
    }

    @Test
    fun aSingleCjkCharacterIsAWord() {
        assertTrue(TranslationPolicy.shouldTranslate("设"))
        assertTrue(TranslationPolicy.shouldTranslate("字"))
        assertTrue(TranslationPolicy.shouldTranslate("あ"))
        assertTrue(TranslationPolicy.shouldTranslate("한"))
        assertFalse("một chữ La-tinh đơn lẻ không phải từ", TranslationPolicy.shouldTranslate("A"))
        assertFalse(TranslationPolicy.shouldTranslate("x"))
    }

    @Test
    fun numbersTimesAndSymbolsAreNotTranslated() {
        for (text in listOf("", "   ", "123", "12:30", "\$19.99", "100%", "+84 912 345 678", "😀😀", "---", "1 / 10", "12345 ab")) {
            assertFalse("không dịch: '$text'", TranslationPolicy.shouldTranslate(text))
        }
    }

    @Test
    fun linksAddressesAndIdentifiersAreNotTranslated() {
        for (text in listOf(
            "https://example.com/a?b=c", "www.example.com", "ftp://host/file", "user@example.com", "first.last+tag@mail.example.org",
            "com.example.app", "snake_case_name", "v2.36.0", "abc123", "path/to/file", "C:\\Windows\\System32", "build.gradle.kts",
        )) {
            assertFalse("không dịch: $text", TranslationPolicy.shouldTranslate(text))
        }
    }

    @Test
    fun shortAcronymsAreNotTranslatedButLongCapsAre() {
        for (text in listOf("OK", "GPS", "USB", "SMS", "PIN", "OKAY", "ID")) {
            assertFalse("không dịch: $text", TranslationPolicy.shouldTranslate(text))
        }
        assertTrue(TranslationPolicy.shouldTranslate("HELLO"))
        assertTrue(TranslationPolicy.shouldTranslate("Ok"))
        assertTrue(TranslationPolicy.shouldTranslate("OK, got it"))
    }

    @Test
    fun hyphenatedWordsAndSentencesWithPunctuationStillCount() {
        assertTrue(TranslationPolicy.shouldTranslate("Wi-Fi"))
        assertTrue(TranslationPolicy.shouldTranslate("e-mail"))
        assertTrue(TranslationPolicy.shouldTranslate("Hello, world!"))
        assertTrue(TranslationPolicy.shouldTranslate("Version 2 available"))
    }

    // ---- TranslationChunker ----

    private fun squash(s: String) = s.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")

    @Test
    fun shortTextIsASingleChunk() {
        assertEquals(listOf("Hello world"), TranslationChunker.split("Hello world"))
        assertEquals(listOf("Hello"), TranslationChunker.split("  Hello  "))
        assertTrue(TranslationChunker.split("   ").isEmpty())
        assertTrue(TranslationChunker.split("").isEmpty())
    }

    @Test
    fun longTextIsSplitIntoBoundedChunksWithoutLosingWords() {
        val sentence = "The quick brown fox jumps over the lazy dog."
        val text = List(80) { sentence }.joinToString(" ")
        val chunks = TranslationChunker.split(text, 200)
        assertTrue(chunks.size > 1)
        chunks.forEach {
            assertTrue("đoạn quá dài: ${it.length}", it.length <= 200)
            assertTrue(it.isNotBlank())
        }
        assertEquals(squash(text), squash(chunks.joinToString(" ")))
    }

    @Test
    fun chunksPreferSentenceBoundariesOverMidSentenceCuts() {
        val text = "First sentence here. Second sentence follows. Third one is the last."
        val chunks = TranslationChunker.split(text, 48)
        assertEquals(squash(text), squash(chunks.joinToString(" ")))
        chunks.dropLast(1).forEach { assertTrue("đoạn nên kết thúc ở hết câu: $it", it.endsWith(".")) }
    }

    @Test
    fun chunksPreferNewlines() {
        val text = "line one is here\nline two is here\nline three is here\nline four is here"
        val chunks = TranslationChunker.split(text, 40)
        assertEquals(squash(text), squash(chunks.joinToString(" ")))
        chunks.forEach { assertFalse("không cắt giữa dòng: $it", it.contains("line three") && it.contains("line one")) }
    }

    @Test
    fun aNewlineIsPreferredOverALaterSpace() {
        // Không có dấu câu: nếu bỏ ưu tiên xuống dòng thì đoạn đầu sẽ kéo thêm chữ "delta" của dòng sau.
        val chunks = TranslationChunker.split("alpha beta gamma\ndelta epsilon zeta eta theta", 30)
        assertEquals("alpha beta gamma", chunks.first())
        assertEquals(squash("alpha beta gamma delta epsilon zeta eta theta"), squash(chunks.joinToString(" ")))
    }

    @Test
    fun aVeryLongWordIsHardCutWithoutLoopingForever() {
        val chunks = TranslationChunker.split("a".repeat(100), 20)
        assertEquals(5, chunks.size)
        chunks.forEach { assertEquals(20, it.length) }
    }

    @Test
    fun hardCutsNeverSplitASurrogatePair() {
        val emoji = "😀".repeat(30) // 60 đơn vị UTF-16
        val chunks = TranslationChunker.split(emoji, 17)
        assertTrue(chunks.size > 1)
        chunks.forEach {
            assertTrue(it.length <= 17)
            assertFalse("đoạn bắt đầu bằng nửa cặp thay thế", Character.isLowSurrogate(it.first()))
            assertFalse("đoạn kết thúc bằng nửa cặp thay thế", Character.isHighSurrogate(it.last()))
        }
        assertEquals(emoji, chunks.joinToString(""))
    }

    @Test
    fun cjkTextIsCutAtFullWidthSentenceEnders() {
        val text = "你好世界。".repeat(20)
        val chunks = TranslationChunker.split(text, 40)
        assertTrue(chunks.size > 1)
        chunks.forEach { assertTrue(it.length <= 40) }
        chunks.dropLast(1).forEach { assertTrue("nên cắt ở dấu câu: $it", it.endsWith("。")) }
        assertEquals(text, chunks.joinToString(""))
    }

    @Test
    fun maxCharsBelowTheMinimumIsRejected() {
        val failure = runCatching { TranslationChunker.split("hello", 8) }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)
    }

    @Test
    fun theBudgetsAreSane() {
        assertTrue(TranslationPolicy.MAX_CHARS in 500..4_000)
        assertTrue(TranslationPolicy.MAX_TOTAL_CHARS >= TranslationPolicy.MAX_CHARS)
    }
}

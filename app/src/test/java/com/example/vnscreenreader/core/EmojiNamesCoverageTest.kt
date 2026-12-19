package com.example.vnscreenreader.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Bảng tên phải phủ MỌI emoji. Hai ký tự khác nhau CÓ THỂ trùng tên (CLDR không đảm bảo duy nhất; EN: ✓ và ✔ cùng
 * "check mark"): việc gộp "N lần" dựa vào chính emoji nên không còn đọc sai, xem EmojiSpeechPlanTest.
 */
class EmojiNamesCoverageTest {

    @Test
    fun everyPresentationEmoji_hasNamesInBothLanguages() {
        val missing = ArrayList<String>()
        EmojiData.forEachPresentation { cp ->
            val key = String(Character.toChars(cp))
            if (EmojiNames.VI[key].isNullOrBlank()) missing.add("vi U+%X".format(cp))
            if (EmojiNames.EN[key].isNullOrBlank()) missing.add("en U+%X".format(cp))
        }
        assertTrue("Thiếu tên: $missing", missing.isEmpty())
    }

    @Test
    fun namedSymbols_areNotEmoji_andHaveNames() {
        for (cp in EmojiNames.SYMBOL_CODE_POINTS) {
            val key = String(Character.toChars(cp))
            assertFalse("U+%X là emoji nên không phải ký hiệu".format(cp), EmojiData.isEmoji(cp))
            assertTrue(EmojiNames.VI.containsKey(key) && EmojiNames.EN.containsKey(key))
        }
    }

    @Test
    fun tables_areLargeAndNamesAreNotBlank() {
        assertTrue(EmojiNames.VI.size > 1700)
        assertTrue(EmojiNames.EN.size > 1700)
        assertTrue(EmojiNames.VI.values.none { it.isBlank() || it != it.trim() })
        assertTrue(EmojiNames.EN.values.none { it.isBlank() || it != it.trim() })
    }

    @Test
    fun vietnameseAndEnglishCoverTheSameKeys() {
        assertTrue(EmojiNames.VI.keys == EmojiNames.EN.keys)
    }
}

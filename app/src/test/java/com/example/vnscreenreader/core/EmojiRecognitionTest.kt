package com.example.vnscreenreader.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Nhận diện đúng emoji, tên đúng cho chuỗi ghép, cờ, khung phím và ký hiệu giao diện. */
class EmojiRecognitionTest {

    private val vi = VietnameseDictionary
    private val en = EnglishDictionary

    private fun cps(vararg codePoints: Int): String = buildString { codePoints.forEach { appendCodePoint(it) } }
    private fun speak(text: String, dictionary: LanguageDictionary = vi) = EmojiText.forSpeech(text, dictionary)

    // Tên lấy từ bảng chứ không viết cứng: bảng được sinh từ Unicode CLDR nên đổi theo từng bản CLDR. Các bài dưới đây
    // kiểm tra việc NHẬN DIỆN, tra bảng và ghép tên; việc bảng khớp dữ liệu CLDR do EmojiPackSyncTest kiểm tra.
    private fun nameVi(emoji: String): String = requireNotNull(vi.emojiName(emoji)) { "thiếu tên Việt: $emoji" }
    private fun nameEn(emoji: String): String = requireNotNull(en.emojiName(emoji)) { "thiếu tên Anh: $emoji" }

    @Test
    fun interfaceSymbols_areNotReadAsEmoji() {
        val text = "Mũi tên → ⇒ ™ © ▶ và 5% • —"
        assertEquals(text, speak(text))
    }

    @Test
    fun namedSymbols_areReadByName() {
        assertEquals("${nameVi("●")}, Online", speak("● Online"))
        assertEquals("${nameVi("✓")}, Đã giao", speak("✓ Đã giao"))
        assertEquals("${nameVi("☐")}, Việc cần làm", speak("☐ Việc cần làm"))
        assertNotEquals(vi.emojiGeneric, nameVi("●")) // có tên riêng, không phải từ chung
    }

    @Test
    fun textStyleEmoji_needsSelectorOrIsFamiliar() {
        assertEquals(vi.emojiName("▶"), speak("▶\uFE0F")) // có U+FE0F: là emoji
        assertEquals("▶", speak("▶")) // không có: chỉ là ký tự chữ
        assertEquals(nameVi("\u2764"), speak("\u2764")) // ❤ quen thuộc nên đọc cả khi không có U+FE0F
    }

    @Test
    fun keycaps_areReadAsKeys() {
        assertEquals("phím số 1", speak("1\uFE0F\u20E3"))
        assertEquals("phím số 7", speak("7\u20E3"))
        assertEquals("phím thăng", speak("#\uFE0F\u20E3"))
        assertEquals("phím sao", speak("*\uFE0F\u20E3"))
        assertEquals("keycap 5", speak("5\uFE0F\u20E3", en))
        assertEquals("5", speak("5")) // chữ số thường không phải emoji
    }

    @Test
    fun flags_useTheCountryNameOfTheLanguage() {
        assertEquals("cờ Việt Nam", speak(cps(0x1F1FB, 0x1F1F3)))
        assertEquals("cờ Pháp", speak(cps(0x1F1EB, 0x1F1F7)))
        assertEquals("flag of France", speak(cps(0x1F1EB, 0x1F1F7), en))
    }

    @Test
    fun regionalFlags_haveNames() {
        // 🏴 + thẻ "gbeng" + thẻ kết thúc
        val england = cps(0x1F3F4, 0xE0067, 0xE0062, 0xE0065, 0xE006E, 0xE0067, 0xE007F)
        val scotland = cps(0x1F3F4, 0xE0067, 0xE0062, 0xE0073, 0xE0063, 0xE0074, 0xE007F)
        assertEquals(nameVi("tag:gbeng"), speak(england))
        assertEquals(nameEn("tag:gbeng"), speak(england, en))
        assertNotEquals(speak(england), speak(scotland))
    }

    @Test
    fun knownJoinedSequences_useTheirOwnNameFromTheTable() {
        val sequences = listOf(
            cps(0x1F468, 0x200D, 0x1F469, 0x200D, 0x1F467), // gia đình
            cps(0x1F469, 0x200D, 0x1F4BB), // nghề nghiệp
            cps(0x1F3F3, 0xFE0F, 0x200D, 0x1F308), // cờ cầu vồng
            cps(0x2764, 0xFE0F, 0x200D, 0x1F525), // trái tim bốc lửa
            cps(0x1F3C3, 0x200D, 0x2642, 0xFE0F), // người chạy bộ nam: CLDR đặt tên riêng cho cả chuỗi giới tính
        )
        for (sequence in sequences) {
            val key = sequence.replace("\uFE0F", "") // khóa bảng đã bỏ U+FE0F
            assertEquals(nameVi(key), speak(sequence))
            assertEquals(nameEn(key), speak(sequence, en))
            assertNotEquals(vi.emojiGeneric, speak(sequence))
        }
    }

    @Test
    fun genderSuffix_isAppendedToTheBaseName_forSequencesNotInTheTable() {
        // 🦉 + ZWJ + ♂/♀ không phải chuỗi emoji chuẩn nên không có trong bảng: dựng từ tên gốc + hậu tố giới tính.
        val owl = cps(0x1F989)
        assertEquals("${nameVi(owl)} nam", speak(cps(0x1F989, 0x200D, 0x2642, 0xFE0F)))
        assertEquals("${nameVi(owl)} nữ", speak(cps(0x1F989, 0x200D, 0x2640, 0xFE0F)))
        assertEquals("man ${nameEn(owl)}", speak(cps(0x1F989, 0x200D, 0x2642, 0xFE0F), en))
    }

    @Test
    fun unknownJoinedSequence_isReadComponentByComponent_withCommas() {
        // 🐘 + ZWJ + 🎄 không phải chuỗi emoji chuẩn: đọc tên từng thành phần, cách nhau bằng dấu phẩy.
        assertEquals("${nameVi("🐘")}, ${nameVi("🎄")}", speak(cps(0x1F418, 0x200D, 0x1F384)))
    }

    @Test
    fun skinToneAlone_hasAName() {
        assertEquals(nameVi(cps(0x1F3FD)), speak(cps(0x1F3FD)))
    }

    @Test
    fun skinToneOnAnEmoji_isIgnoredForTheName() {
        assertEquals(speak(cps(0x1F44D)), speak(cps(0x1F44D, 0x1F3FD)))
    }

    @Test
    fun newestEmoji_haveNames_andFutureOnesAreStillRead() {
        assertEquals(nameVi(cps(0x1FAE0)), speak(cps(0x1FAE0)))
        assertEquals(nameVi(cps(0x1FAE9)), speak(cps(0x1FAE9))) // Emoji 16.0
        assertEquals(nameVi(cps(0x1FAEB)), speak(cps(0x1FAEB))) // Emoji 18.0
        assertEquals("biểu tượng cảm xúc", speak(cps(0x1FAFF))) // chưa gán: vẫn đọc, không im lặng
    }

    @Test
    fun englishDictionary_usesEnglishNames() {
        assertEquals(nameEn("😂"), speak("😂", en))
        assertNotEquals(nameVi("😂"), nameEn("😂"))
        assertEquals("and 3 more", en.emojiMore(3))
        assertEquals("và 3 biểu tượng khác", vi.emojiMore(3))
    }

    @Test
    fun emojiData_matchesUnicodeProperties() {
        assertTrue(EmojiData.isPresentation(0x1F602))
        assertTrue(EmojiData.isEmoji(0x2764))
        assertFalse(EmojiData.isPresentation(0x2764)) // ❤ mặc định hiển thị dạng chữ
        assertFalse(EmojiData.isEmoji(0x25CF)) // ● không phải emoji
        assertFalse(EmojiData.isEmoji(0x2713)) // ✓ không phải emoji
        assertTrue(EmojiData.isPlainTextEmoji(0x2764))
        assertFalse(EmojiData.isPlainTextEmoji(0x2122))
    }
}

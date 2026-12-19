package com.example.vnscreenreader.core

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Gói tên emoji (EmojiNames.kt, EmojiData.kt) phải KHỚP dữ liệu nguồn nằm trong tools/emoji: tên Unicode CLDR chép nguyên
 * văn (cldr/names_vi.tsv, names_en.tsv) và danh mục emoji-test.txt. Bắt lỗi sửa tay tệp sinh tự động, hoặc quên chạy lại
 * tools/emoji/build_emoji.py sau khi cập nhật dữ liệu.
 */
class EmojiPackSyncTest {

    private val vi = VietnameseDictionary
    private val en = EnglishDictionary

    /** Bài kiểm thử chạy với thư mục làm việc là app/ (Gradle) hoặc gốc dự án. */
    private fun repoFile(relative: String): File =
        listOf(File("../$relative"), File(relative)).firstOrNull { it.isFile }
            ?: error("Không thấy $relative (cần chạy từ thư mục app/ hoặc gốc dự án)")

    private fun isSkin(cp: Int) = cp in 0x1F3FB..0x1F3FF
    private fun isTag(cp: Int) = cp in 0xE0020..0xE007F
    private fun isRegional(cp: Int) = cp in 0x1F1E6..0x1F1FF

    private fun codePoints(hexes: String): List<Int> = hexes.trim().split(Regex("[-\\s]+")).map { it.toInt(16) }

    /**
     * Khóa bảng tên của một chuỗi emoji, đúng quy tắc của build_emoji.py và EmojiText.normalize: bỏ U+FE0F; bỏ màu da khi
     * còn ký tự khác (màu da đứng một mình thì giữ). Trả null cho mục EmojiText tự dựng (cờ quốc gia, khung phím) hoặc
     * có thẻ (cờ vùng có khóa riêng "tag:...").
     */
    private fun tableKey(cps: List<Int>): String? {
        val core = cps.filter { it != 0xFE0F }
        if (core.any { isTag(it) } || core.contains(0x20E3)) return null
        if (core.size == 2 && core.all { isRegional(it) }) return null
        val kept = if (core.size > 1) core.filterNot { isSkin(it) } else core
        return buildString { kept.forEach { appendCodePoint(it) } }
    }

    /** cldr/names_<lang>.tsv -> danh sách (mã hex, tên) đúng thứ tự tệp. */
    private fun readCldr(language: String): List<Pair<String, String>> =
        repoFile("tools/emoji/cldr/names_$language.tsv").readLines(Charsets.UTF_8)
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .map { it.substringBefore('\t') to it.substringAfter('\t') }

    /** emoji-test.txt -> mã của từng dòng (đúng thứ tự tệp), kèm phiên bản Emoji của dòng. */
    private fun readEmojiTest(): List<Pair<List<Int>, String>> =
        repoFile("tools/emoji/emoji-test.txt").readLines(Charsets.UTF_8)
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .map { line ->
                val version = Regex("# \\S+ E(\\d+\\.\\d+) ").find(line)?.groupValues?.get(1) ?: error("Dòng lạ: $line")
                codePoints(line.substringBefore(';')) to version
            }

    private fun hex(cps: List<Int>) = cps.joinToString("-") { "%04X".format(it) }

    @Test
    fun pack_equalsCldr_forEveryKeyTheCldrCovers() {
        for ((language, table) in listOf("vi" to EmojiNames.VI, "en" to EmojiNames.EN)) {
            var compared = 0
            for ((hexes, name) in readCldr(language)) {
                val key = tableKey(codePoints(hexes)) ?: continue
                val packed = table[key] ?: continue // khóa ngoài emoji-test (dấu câu, ký hiệu) không đưa vào gói
                assertEquals("$language $hexes", name, packed)
                compared++
            }
            assertTrue("$language: chỉ so khớp được $compared khóa", compared > 1500)
        }
    }

    @Test
    fun regionalFlagNames_equalCldr() {
        val tags = mapOf(
            "gbeng" to "1F3F4-E0067-E0062-E0065-E006E-E0067-E007F",
            "gbsct" to "1F3F4-E0067-E0062-E0073-E0063-E0074-E007F",
            "gbwls" to "1F3F4-E0067-E0062-E0077-E006C-E0073-E007F",
        )
        for ((language, table) in listOf("vi" to EmojiNames.VI, "en" to EmojiNames.EN)) {
            val cldr = readCldr(language).toMap()
            for ((code, hexes) in tags) {
                assertEquals("$language $code", cldr[hexes], table["tag:$code"])
            }
        }
    }

    @Test
    fun everyEmojiOfEmojiTest_hasNamesInBothLanguages() {
        val seen = HashSet<String>()
        val missing = ArrayList<String>()
        for ((cps, _) in readEmojiTest()) {
            val core = cps.filter { it != 0xFE0F }
            if (core.size > 1 && core.any { isSkin(it) }) continue // EmojiText bỏ màu da trước khi tra bảng
            val key = tableKey(cps) ?: continue // cờ quốc gia, khung phím, cờ vùng: kiểm riêng
            if (!seen.add(key)) continue
            if (EmojiNames.VI[key].isNullOrBlank()) missing.add("vi ${hex(cps)}")
            if (EmojiNames.EN[key].isNullOrBlank()) missing.add("en ${hex(cps)}")
        }
        assertTrue("Thiếu tên: ${missing.take(30)} (tổng ${missing.size})", missing.isEmpty())
        assertTrue("Chỉ đọc được ${seen.size} emoji từ emoji-test", seen.size > 1600)
    }

    @Test
    fun everyRegionalFlagOfEmojiTest_hasNamesInBothLanguages() {
        var found = 0
        for ((cps, _) in readEmojiTest()) {
            if (cps.none { isTag(it) }) continue
            val code = cps.filter { it in 0xE0061..0xE007A }.joinToString("") { ('a'.code + it - 0xE0061).toChar().toString() }
            assertTrue("vi tag:$code", !EmojiNames.VI["tag:$code"].isNullOrBlank())
            assertTrue("en tag:$code", !EmojiNames.EN["tag:$code"].isNullOrBlank())
            found++
        }
        assertEquals(3, found) // Anh, Scotland, Wales
    }

    @Test
    fun emoji18_areRecognisedNamedAndSpoken() {
        // Chín emoji mới của Emoji 18.0: mặt nứt, hai ngón cái chỉ trái/phải, bướm vua, dưa chuột muối, hải đăng,
        // sao băng, cục tẩy, vợt lưới.
        val newest = listOf(0x1FAEB, 0x1FAF9, 0x1FAFA, 0x1FACC, 0x1FADD, 0x1F6D9, 0x1FA8B, 0x1FA8C, 0x1FA8D)
        for (cp in newest) {
            val emoji = String(Character.toChars(cp))
            assertTrue("U+%X chưa được nhận là emoji".format(cp), EmojiData.isEmoji(cp) && EmojiData.isPresentation(cp))
            val viName = requireNotNull(EmojiNames.VI[emoji]) { "thiếu tên Việt U+%X".format(cp) }
            val enName = requireNotNull(EmojiNames.EN[emoji]) { "thiếu tên Anh U+%X".format(cp) }
            assertEquals(viName, EmojiText.forSpeech(emoji, vi))
            assertEquals(enName, EmojiText.forSpeech(emoji, en))
            assertNotEquals(vi.emojiGeneric, viName)
        }
    }

    @Test
    fun versionConstants_matchTheDataFiles() {
        val version = repoFile("tools/emoji/cldr/VERSION.txt").readLines()
            .filter { it.contains('=') }
            .associate { it.substringBefore('=') to it.substringAfter('=') }
        assertEquals(version["CLDR"], EmojiNames.CLDR_VERSION)
        assertEquals(version["EMOJI"], EmojiNames.EMOJI_VERSION)
        val header = repoFile("tools/emoji/emoji-test.txt").useLines { lines ->
            lines.take(10).firstOrNull { it.startsWith("# Version:") }
        }
        assertEquals("# Version: ${EmojiNames.EMOJI_VERSION}", header)
    }
}

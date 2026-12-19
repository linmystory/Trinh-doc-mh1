package com.example.vnscreenreader.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.Normalizer

class SpeechRulesTest {

    private fun apply(rules: String, text: String): String = SpeechRules.parse(rules).apply(text)

    @Test fun emptyAndBlankInputGiveNoRulesAndLeaveTextUntouched() {
        for (raw in listOf(null, "", "   ", "\n\n", "# chỉ có ghi chú\n\n# thêm")) {
            val r = SpeechRules.parse(raw)
            assertEquals(0, r.ruleCount)
            assertEquals(0, r.ignoredLines)
            assertTrue(r.isEmpty)
            val text = "Xin chào"
            assertSame(text, r.apply(text))
        }
    }

    @Test fun simpleReplacement() {
        assertEquals("Mở da lô ngay", apply("zalo=da lô", "Mở Zalo ngay"))
    }

    @Test fun noMatchReturnsTheSameInstance() {
        val text = "Không có gì để đổi"
        assertSame(text, SpeechRules.parse("zalo=da lô").apply(text))
    }

    @Test fun allLowercasePatternIgnoresCase() {
        val rules = SpeechRules.parse("zalo=da lô")
        assertEquals("da lô", rules.apply("zalo"))
        assertEquals("da lô", rules.apply("Zalo"))
        assertEquals("da lô", rules.apply("ZALO"))
    }

    @Test fun patternWithACapitalMatchesCaseExactly() {
        val rules = SpeechRules.parse("US=Hoa Kỳ")
        assertEquals("Hoa Kỳ", rules.apply("US"))
        assertEquals("us", rules.apply("us"))
        assertEquals("Us", rules.apply("Us"))
    }

    @Test fun lettersNeverMatchInsideALongerWord() {
        val rules = SpeechRules.parse("ok=ô kê")
        assertEquals("book", rules.apply("book"))
        assertEquals("okay", rules.apply("okay"))
        assertEquals("ô kê", rules.apply("ok"))
        assertEquals("ô kê, được", rules.apply("OK, được"))
        assertEquals("nói ô kê.", rules.apply("nói ok."))
    }

    @Test fun vietnameseLettersCountAsLettersForBoundaries() {
        // "ơn" nằm trong "cảm ơn" nhưng không được đổi giữa một từ liền: "ơn" khác từ "mơn".
        val rules = SpeechRules.parse("ơn=ƠN")
        assertEquals("mơn", rules.apply("mơn"))
        assertEquals("cảm ƠN", rules.apply("cảm ơn"))
    }

    @Test fun digitsBeforeLettersAreNotAWordBoundaryViolation() {
        // Mép là chữ cái nhưng ký tự liền trước là chữ số (khác loại): vẫn đổi, như "5km".
        assertEquals("5ki lô mét", apply("km=ki lô mét", "5km"))
        // Cả hai cùng là chữ số thì không đổi giữa một số.
        assertEquals("1234", apply("23=hai ba", "1234"))
        assertEquals("số hai ba", apply("23=hai ba", "số 23"))
    }

    @Test fun symbolEdgesNeedNoBoundary() {
        assertEquals("asangb", apply("→=sang", "a→b"))
    }

    @Test fun emptyRightSideFiltersTheTextOut() {
        assertEquals("xin chào  bạn", apply("🙂=", "xin chào 🙂 bạn"))
        assertEquals("", apply("🙂=", "🙂"))
        assertEquals("", apply("🙂=", "🙂🙂🙂"))
    }

    @Test fun longestMatchWinsAtTheSamePosition() {
        val rules = SpeechRules.parse("a=1\nab=2\nabc=3")
        assertEquals("3", rules.apply("abc"))
        assertEquals("2", rules.apply("ab"))
        assertEquals("1", rules.apply("a"))
        // Thứ tự dòng không quan trọng.
        assertEquals("3", SpeechRules.parse("abc=3\nab=2\na=1").apply("abc"))
    }

    /** Quy tắc ngắn cũng qua được ranh giới (dấu cách, ký hiệu) thì quy tắc dài hơn vẫn phải thắng, bất kể thứ tự dòng. */
    @Test fun longestMatchWinsEvenWhenTheShorterRuleFitsTheWordBoundaries() {
        val words = SpeechRules.parse("new=mới\nnew york=Niu Ióc")
        assertEquals("Niu Ióc", words.apply("new york"))
        assertEquals("mới", words.apply("new"))
        // "new york" dính liền chữ "er" nên không khớp; chỉ còn "new" đứng riêng.
        assertEquals("mới yorker", words.apply("new yorker"))
        assertEquals("Niu Ióc", SpeechRules.parse("new york=Niu Ióc\nnew=mới").apply("new york"))
        val symbols = SpeechRules.parse(":-)=cười\n:-))=cười to")
        assertEquals("cười to", symbols.apply(":-))"))
        assertEquals("cười", symbols.apply(":-)"))
    }

    @Test fun replacedTextIsNeverRescanned() {
        val rules = SpeechRules.parse("a=b\nb=c")
        assertEquals("b", rules.apply("a"))
        assertEquals("c", rules.apply("b"))
        // Quy tắc tự chứa chính nó không lặp vô tận.
        assertEquals("x x", SpeechRules.parse("x=x x").apply("x"))
    }

    @Test fun laterLineOverridesAnEarlierOneWithTheSamePattern() {
        assertEquals("2", apply("zalo=1\nzalo=2", "zalo"))
        assertEquals("2", apply("Zalo=1\nZalo=2", "Zalo"))
        // Cùng chữ nhưng khác kiểu hoa thường: hai quy tắc riêng.
        assertEquals(2, SpeechRules.parse("zalo=1\nZALO=2").ruleCount)
    }

    @Test fun onATieTheCaseSensitiveRuleBeatsTheInsensitiveOne() {
        val rules = SpeechRules.parse("zalo=thường\nZALO=viết hoa")
        assertEquals("viết hoa", rules.apply("ZALO"))
        assertEquals("thường", rules.apply("Zalo"))
        assertEquals("thường", rules.apply("zalo"))
        // Đảo thứ tự dòng không đổi kết quả.
        assertEquals("viết hoa", SpeechRules.parse("ZALO=viết hoa\nzalo=thường").apply("ZALO"))
    }

    @Test fun commentsAndBlankLinesAreSkippedAndNotCounted() {
        val r = SpeechRules.parse("# ghi chú\n\n   \nzalo=da lô\n  # lùi dòng vẫn là ghi chú\n")
        assertEquals(1, r.ruleCount)
        assertEquals(0, r.ignoredLines)
    }

    @Test fun whitespaceAroundBothSidesIsTrimmed() {
        assertEquals("da lô", apply("   zalo   =   da lô   ", "zalo"))
    }

    @Test fun onlyTheFirstEqualsSplits() {
        assertEquals("a=b", apply("eq=a=b", "eq"))
    }

    @Test fun badLinesAreIgnoredAndCounted() {
        val tooLongPattern = "p".repeat(SpeechRules.MAX_PATTERN_CHARS + 1)
        val tooLongReplacement = "r".repeat(SpeechRules.MAX_REPLACEMENT_CHARS + 1)
        val raw = listOf(
            "không có dấu bằng",
            "=thiếu vế trái",
            "   =cũng thiếu vế trái",
            "re:(a+)+b=x",
            "RE:abc=x",
            "$tooLongPattern=x",
            "ok=$tooLongReplacement",
            "tốt=tốt lắm",
        ).joinToString("\n")
        val r = SpeechRules.parse(raw)
        assertEquals(1, r.ruleCount)
        assertEquals(7, r.ignoredLines)
        assertEquals("tốt lắm", r.apply("tốt"))
    }

    @Test fun ruleCountIsCappedAndTheExcessIsCounted() {
        val raw = (0 until SpeechRules.MAX_RULES + 5).joinToString("\n") { "w$it=x$it" }
        val r = SpeechRules.parse(raw)
        assertEquals(SpeechRules.MAX_RULES, r.ruleCount)
        assertEquals(5, r.ignoredLines)
        // Dòng trùng khóa với quy tắc đã có vẫn được ghi đè khi đã đủ số quy tắc.
        val full = (0 until SpeechRules.MAX_RULES).joinToString("\n") { "w$it=x$it" } + "\nw0=mới"
        val f = SpeechRules.parse(full)
        assertEquals(SpeechRules.MAX_RULES, f.ruleCount)
        assertEquals(0, f.ignoredLines)
        assertEquals("mới", f.apply("w0"))
    }

    @Test fun oversizedRawTextIsTruncatedAndReported() {
        val line = "w=x\n"
        val raw = line.repeat(SpeechRules.MAX_RAW_CHARS / line.length + 100)
        val r = SpeechRules.parse(raw)
        assertEquals(1, r.ruleCount)
        assertEquals(1, r.ignoredLines)
    }

    /** Biên dưới giới hạn: đúng bằng giới hạn thì vẫn nhận, chỉ vượt mới bỏ. */
    @Test fun patternAndReplacementExactlyAtTheLimitAreAccepted() {
        val pattern = "p".repeat(SpeechRules.MAX_PATTERN_CHARS)
        val replacement = "r".repeat(SpeechRules.MAX_REPLACEMENT_CHARS)
        val r = SpeechRules.parse("$pattern=$replacement")
        assertEquals(1, r.ruleCount)
        assertEquals(0, r.ignoredLines)
        assertEquals(replacement, r.apply(pattern))
    }

    @Test fun rawTextExactlyAtTheLimitIsReadWhole() {
        val head = "k=v\n"
        val raw = head + "#".repeat(SpeechRules.MAX_RAW_CHARS - head.length)
        assertEquals(SpeechRules.MAX_RAW_CHARS, raw.length)
        val r = SpeechRules.parse(raw)
        assertEquals(1, r.ruleCount)
        assertEquals(0, r.ignoredLines)
    }

    /** Phần vượt giới hạn thật sự bị cắt bỏ chứ không chỉ bị đếm. */
    @Test fun aRuleBeyondTheRawLimitIsNotRead() {
        val raw = "#" + " ".repeat(SpeechRules.MAX_RAW_CHARS) + "\nmuộn=đã đọc"
        val r = SpeechRules.parse(raw)
        assertEquals(0, r.ruleCount)
        assertEquals(1, r.ignoredLines)
        assertEquals("muộn", r.apply("muộn"))
    }

    @Test fun patternsTypedInDecomposedFormStillMatchNormalText() {
        val decomposed = Normalizer.normalize("café", Normalizer.Form.NFD)
        assertTrue(decomposed.length > 4)
        assertEquals("cà phê", apply("$decomposed=cà phê", "café"))
    }

    @Test fun replacementTypedInDecomposedFormIsSpokenComposed() {
        val decomposed = Normalizer.normalize("cà phê", Normalizer.Form.NFD)
        assertTrue(decomposed.length > "cà phê".length)
        assertEquals(Normalizer.normalize("cà phê", Normalizer.Form.NFC), apply("cf=$decomposed", "cf"))
    }

    /** Biểu thức chính quy bị từ chối có chủ ý; mẫu độc hại chỉ là chữ thường, không bao giờ làm treo. */
    @Test fun regexLookingPatternsAreJustLiteralText() {
        val rules = SpeechRules.parse("(a+)+b=x")
        val evil = "a".repeat(5000) + "c"
        val start = System.nanoTime()
        assertSame(evil, rules.apply(evil))
        assertTrue("phải xong tức thì", System.nanoTime() - start < 2_000_000_000L)
        assertEquals("x", rules.apply("(a+)+b"))
    }

    @Test fun outputBudgetBoundsMemoryOnHugeInput() {
        val rules = SpeechRules.parse("a=" + "x".repeat(SpeechRules.MAX_REPLACEMENT_CHARS))
        val text = "a ".repeat(300_000)
        val out = rules.apply(text)
        assertTrue(out.length <= SpeechRules.MAX_OUTPUT_CHARS + text.length)
        // Phần sau khi hết ngân sách được giữ nguyên, không bị cắt.
        assertTrue(out.endsWith("a a a "))
        assertTrue(out.startsWith("x"))
    }

    @Test fun manyRulesOnLongTextStayFast() {
        val raw = (0 until SpeechRules.MAX_RULES).joinToString("\n") { "từ$it=đọc$it" }
        val rules = SpeechRules.parse(raw)
        val text = "Đây là một đoạn văn dài để thử tốc độ. ".repeat(5000) + "từ7"
        val start = System.nanoTime()
        val out = rules.apply(text)
        assertTrue(out.endsWith("đọc7"))
        assertTrue("quá chậm: ${(System.nanoTime() - start) / 1_000_000} ms", System.nanoTime() - start < 10_000_000_000L)
    }

    @Test fun parseNeverThrowsOnHostileInput() {
        val hostile = listOf(
            "=", "==", "====", "\u0000=\u0000", "\uD83D=x", "x=\uDE42", "\r\n\r\n=a\r\nb=c\r\n",
            "a".repeat(100_000), "=".repeat(100_000), "\n".repeat(100_000),
        )
        for (raw in hostile) {
            val r = SpeechRules.parse(raw)
            r.apply("thử \uD83D lẻ \uDE42 nữa")
        }
    }
}

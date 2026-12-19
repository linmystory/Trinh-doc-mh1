package com.example.vnscreenreader.core

/**
 * Văn bản nào đáng dịch, và chuẩn hóa/cắt nhỏ trước khi dịch. Thuần Kotlin để kiểm thử được.
 * Mục tiêu: không tốn một lần dịch (và không gửi gì ra ngoài) cho số, giờ, địa chỉ, mã, từ viết tắt quen thuộc.
 */
object TranslationPolicy {
    /** Độ dài tối đa của MỘT lần gọi engine; văn bản dài hơn được cắt thành các đoạn (xem [TranslationChunker]). */
    const val MAX_CHARS = 1_500

    /** Tổng độ dài tối đa một văn bản được dịch; phần vượt quá bị bỏ (một nút trợ năng dài hơn mức này gần như không có). */
    const val MAX_TOTAL_CHARS = 8_000

    private const val MIN_LETTERS = 2
    private const val MIN_LETTER_PERCENT = 40

    private val URL = Regex("^(?:[a-z][a-z0-9+.-]*://|www\\.)\\S+$", RegexOption.IGNORE_CASE)
    private val EMAIL = Regex("^[\\w.+-]+@[\\w-]+(?:\\.[\\w-]+)+$")
    private val LETTERS_THEN_DIGITS = Regex("^[A-Za-z]+\\d+[A-Za-z0-9]*$")

    /**
     * Chuẩn hóa: bỏ ký tự điều khiển và ký tự định hướng/chiều rộng-0 (có thể làm sai nhận diện hoặc giấu lời chèn), thống nhất xuống dòng,
     * gộp dấu cách/tab liền nhau, bỏ dòng trống thừa, cắt hai đầu. Cùng một chữ trên màn hình luôn cho cùng một khóa bộ nhớ đệm.
     */
    fun normalize(text: String): String {
        val sb = StringBuilder(text.length)
        var lastWasSpace = false
        var newlines = 0
        for (c in text) {
            when {
                c == '\r' -> continue
                c == '\n' -> {
                    newlines++
                    lastWasSpace = false
                }
                // Khoảng trắng thường, tab và các khoảng trắng không ngắt dòng (NBSP, figure space, narrow NBSP) đều thành một dấu cách.
                c == ' ' || c == '\t' || c == '\u00A0' || c == '\u2007' || c == '\u202F' -> {
                    if (!lastWasSpace && newlines == 0) sb.append(' ')
                    lastWasSpace = true
                }
                isInvisible(c) -> continue
                else -> {
                    if (newlines > 0) {
                        sb.append('\n')
                        if (newlines > 1) sb.append('\n')
                        newlines = 0
                    }
                    sb.append(c)
                    lastWasSpace = false
                }
            }
        }
        return sb.toString().trim()
    }

    /** Ký tự điều khiển, độ rộng bằng không, điều khiển chiều chữ (bidi) và BOM: không phát âm được, chỉ làm hỏng nhận diện/dịch. Viết bằng mã thoát Unicode. */
    private fun isInvisible(c: Char): Boolean =
        c.isISOControl() || c in '\u200B'..'\u200F' || c in '\u202A'..'\u202E' || c in '\u2060'..'\u2064' || c in '\u2066'..'\u2069' || c == '\uFEFF'

    /** Có nên dịch văn bản (đã [normalize]) không. */
    fun shouldTranslate(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty()) return false
        var letters = 0
        var nonSpace = 0
        var cjk = false
        var i = 0
        while (i < t.length) {
            val cp = t.codePointAt(i)
            i += Character.charCount(cp)
            if (Character.isWhitespace(cp)) continue
            nonSpace++
            if (Character.isLetter(cp)) {
                letters++
                if (!cjk) {
                    val script = Character.UnicodeScript.of(cp)
                    cjk = script == Character.UnicodeScript.HAN || script == Character.UnicodeScript.HIRAGANA ||
                        script == Character.UnicodeScript.KATAKANA || script == Character.UnicodeScript.HANGUL
                }
            }
        }
        // Một chữ Hán/Hàn/Kana đã là một từ; chữ La-tinh đơn lẻ ("A", "x") thì không.
        if (letters < (if (cjk) 1 else MIN_LETTERS)) return false
        if (letters * 100 < nonSpace * MIN_LETTER_PERCENT) return false
        return !isLinkOrAddress(t) && !isIdentifierLike(t) && !isShortAcronym(t)
    }

    private fun isLinkOrAddress(t: String): Boolean = t.none { it.isWhitespace() } && (URL.matches(t) || EMAIL.matches(t))

    /** Một "từ" ASCII dính liền kiểu tên tệp/gói/biến: com.example.app, snake_case, v2.36.0, abc123. Chữ có dấu gạch ngang thường ("Wi-Fi") thì không. */
    private fun isIdentifierLike(t: String): Boolean {
        if (t.any { it.isWhitespace() }) return false
        if (!t.all { it.code < 128 && (it.isLetterOrDigit() || it in "_.:/\\-") }) return false
        return '_' in t || '/' in t || '\\' in t ||
            ('.' in t && t.any { it.isDigit() }) || t.split('.').size >= 3 || LETTERS_THEN_DIGITS.matches(t)
    }

    /** OK, GPS, USB, SMS, PIN...: viết hoa toàn bộ, tối đa 4 ký tự, một từ. Dịch ra chỉ thành nhiễu. */
    private fun isShortAcronym(t: String): Boolean = t.length <= 4 && t.all { it in 'A'..'Z' }
}

/** Cắt văn bản dài thành các đoạn ngắn để mỗi lần gọi engine có độ dài vừa phải mà không làm đứt câu. */
object TranslationChunker {
    private const val SENTENCE_ENDERS = ".!?。！？؟।…"
    private const val CJK_ENDERS = "。！？"

    /** Các đoạn không rỗng, mỗi đoạn dài tối đa [maxChars]; ghép lại (cách nhau bằng dấu cách) đủ nội dung. Ưu tiên cắt ở xuống dòng, rồi hết câu, rồi dấu cách. */
    fun split(text: String, maxChars: Int = TranslationPolicy.MAX_CHARS): List<String> {
        require(maxChars >= 16) { "maxChars quá nhỏ: $maxChars" }
        val out = ArrayList<String>()
        var rest = text.trim()
        while (rest.length > maxChars) {
            val cut = bestCut(rest, maxChars)
            val chunk = rest.substring(0, cut).trim()
            if (chunk.isNotEmpty()) out += chunk
            rest = rest.substring(cut).trimStart()
        }
        if (rest.isNotEmpty()) out += rest
        return out
    }

    /** Vị trí cắt trong (0, maxChars]; luôn tiến được ít nhất một ký tự và không cắt giữa cặp thay thế (surrogate). */
    private fun bestCut(s: String, maxChars: Int): Int {
        val minCut = maxChars / 4
        val window = s.substring(0, maxChars)
        val newline = window.lastIndexOf('\n')
        if (newline >= minCut) return newline + 1
        for (i in window.length - 1 downTo minCut) {
            val c = window[i]
            if (c in SENTENCE_ENDERS) {
                val next = if (i + 1 < window.length) window[i + 1] else ' '
                if (next.isWhitespace() || c in CJK_ENDERS || i + 1 == window.length) return i + 1
            }
        }
        val space = window.lastIndexOf(' ')
        if (space >= minCut) return space + 1
        // Không có chỗ cắt đẹp (một "từ" dài, chữ CJK không dấu câu): cắt cứng, tránh tách cặp thay thế.
        return if (Character.isHighSurrogate(window[maxChars - 1])) maxChars - 1 else maxChars
    }
}

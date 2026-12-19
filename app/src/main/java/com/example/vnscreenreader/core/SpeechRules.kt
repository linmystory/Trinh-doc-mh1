package com.example.vnscreenreader.core

import java.text.Normalizer

/**
 * Từ điển phát âm của người dùng: đổi chữ viết thành chữ đọc TRƯỚC khi đưa vào giọng đọc (ví dụ "Zalo=da lô", "VNPT=vê en pê tê").
 * Vế phải để trống = LỌC BỎ chữ đó khỏi lời đọc ("🙂=").
 *
 * Định dạng (mỗi dòng một quy tắc, [parse]):
 * - `chữ viết=chữ đọc`; tách ở dấu `=` ĐẦU TIÊN, hai vế được cắt khoảng trắng hai đầu.
 * - Dòng trống hoặc bắt đầu bằng `#` là chú thích. Dòng sai (không có `=`, vế trái rỗng, quá dài, quá số lượng, hoặc vế trái bắt
 *   đầu bằng `re:`) bị BỎ QUA và được đếm ở [ignoredLines] để giao diện báo cho người dùng.
 * - Vế trái viết thường toàn bộ: không phân biệt hoa thường ("zalo" khớp Zalo, ZALO). Có chữ hoa: khớp đúng chữ hoa ("US" không khớp
 *   "us"). Hai dòng cùng vế trái (cùng kiểu hoa thường): dòng sau ghi đè dòng trước.
 * - Ranh giới thông minh: chữ cái/chữ số ở mép quy tắc không được dính liền với chữ cùng loại bên ngoài ("ok" không đổi trong "book",
 *   nhưng "km" vẫn đổi trong "5km"). Mép là dấu câu/ký hiệu thì không kiểm ranh giới ("→=sang").
 * - Mọi quy tắc cùng áp lên văn bản GỐC trong MỘT lượt: tại mỗi vị trí chọn quy tắc dài nhất khớp (cùng độ dài thì quy tắc phân biệt
 *   hoa thường thắng), chữ đã thay không bị quy tắc nào khác thay tiếp. Nhờ vậy thứ tự dòng không quan trọng và không có vòng lặp vô tận.
 *
 * Cố ý KHÔNG hỗ trợ biểu thức chính quy: engine regex của Android không cho đặt giới hạn thời gian, một mẫu độc hại hoặc gõ nhầm kiểu
 * `(a+)+` có thể treo luồng đọc của trình đọc màn hình. Khớp nguyên chữ có độ phức tạp O(độ dài văn bản × số quy tắc cùng chữ đầu).
 *
 * Bất biến sau khi tạo; an toàn gọi từ mọi luồng.
 */
class SpeechRules private constructor(
    private val byFirst: Map<Char, List<Rule>>,
    /** Số quy tắc đang dùng. */
    val ruleCount: Int,
    /** Số dòng bị bỏ qua vì sai hoặc vượt giới hạn (không tính chú thích và dòng trống). */
    val ignoredLines: Int,
) {

    private class Rule(val pattern: String, val replacement: String, val ignoreCase: Boolean) {
        // Chỉ kiểm ranh giới ở mép là chữ cái/chữ số.
        val checkStart = pattern.first().isLetterOrDigit()
        val checkEnd = pattern.last().isLetterOrDigit()
    }

    /** true khi không có quy tắc nào: [apply] trả nguyên văn bản. */
    val isEmpty: Boolean get() = ruleCount == 0

    /**
     * Áp các quy tắc lên [text]. Không có chỗ nào khớp thì trả lại ĐÚNG đối tượng [text] (không cấp phát). Kết quả có thể rỗng
     * (đã lọc hết); người gọi quyết định có đọc hay không.
     */
    fun apply(text: String): String {
        if (ruleCount == 0 || text.isEmpty()) return text
        val n = text.length
        var out: StringBuilder? = null
        var copied = 0 // text[0 until copied] đã được chép sang [out]
        var i = 0
        while (i < n) {
            val candidates = byFirst[text[i].lowercaseChar()]
            if (candidates != null) {
                val rule = candidates.firstOrNull { matchesAt(text, i, it) }
                if (rule != null) {
                    val sb = out ?: StringBuilder(minOf(n + EXTRA_CAPACITY, MAX_OUTPUT_CHARS)).also { out = it }
                    // Chặn bộ nhớ: văn bản khổng lồ + quy tắc dài không được phình vô hạn; hết ngân sách thì giữ nguyên phần còn lại.
                    if (sb.length + (i - copied) + rule.replacement.length > MAX_OUTPUT_CHARS) break
                    sb.append(text, copied, i).append(rule.replacement)
                    i += rule.pattern.length
                    copied = i
                    continue
                }
            }
            i++
        }
        val sb = out ?: return text
        sb.append(text, copied, n)
        return sb.toString()
    }

    private fun matchesAt(text: String, start: Int, rule: Rule): Boolean {
        val p = rule.pattern
        if (!text.regionMatches(start, p, 0, p.length, ignoreCase = rule.ignoreCase)) return false
        if (rule.checkStart && start > 0 && sameClass(text[start - 1], p.first())) return false
        val end = start + p.length
        if (rule.checkEnd && end < text.length && sameClass(text[end], p.last())) return false
        return true
    }

    /** Hai ký tự cùng là chữ cái hoặc cùng là chữ số (dính liền nhau thì là một từ). */
    private fun sameClass(a: Char, b: Char): Boolean =
        (a.isLetter() && b.isLetter()) || (a.isDigit() && b.isDigit())

    companion object {
        const val MAX_RULES = 300
        const val MAX_PATTERN_CHARS = 80
        const val MAX_REPLACEMENT_CHARS = 200
        const val MAX_RAW_CHARS = 30_000

        /** Ngân sách độ dài phần đã thay của một lần [apply]; hết ngân sách thì giữ nguyên phần văn bản còn lại (không thay nữa). */
        const val MAX_OUTPUT_CHARS = 400_000
        private const val EXTRA_CAPACITY = 64
        private const val REGEX_PREFIX = "re:"

        val EMPTY = SpeechRules(emptyMap(), 0, 0)

        /** Đọc văn bản người dùng gõ thành bộ quy tắc. Không ném lỗi với bất kỳ đầu vào nào. */
        fun parse(raw: String?): SpeechRules {
            if (raw.isNullOrBlank()) return EMPTY
            var ignored = 0
            val text = if (raw.length > MAX_RAW_CHARS) {
                ignored++ // phần vượt giới hạn bị cắt, tính là một lần bỏ qua để người dùng biết
                raw.take(MAX_RAW_CHARS)
            } else raw
            // Khóa = cờ hoa thường + chữ đã hạ chữ thường (nếu không phân biệt hoa thường): dòng sau ghi đè dòng trước.
            val rules = LinkedHashMap<String, Rule>()
            for (rawLine in text.lineSequence()) {
                val line = rawLine.trim()
                if (line.isEmpty() || line.startsWith('#')) continue
                val eq = line.indexOf('=')
                if (eq <= 0) {
                    ignored++
                    continue
                }
                val pattern = Normalizer.normalize(line.substring(0, eq).trim(), Normalizer.Form.NFC)
                val replacement = Normalizer.normalize(line.substring(eq + 1).trim(), Normalizer.Form.NFC)
                val ignoreCase = pattern.none { it.isUpperCase() }
                val key = (if (ignoreCase) "i:" else "s:") + (if (ignoreCase) pattern.lowercase() else pattern)
                val bad = pattern.isEmpty() ||
                    pattern.length > MAX_PATTERN_CHARS ||
                    replacement.length > MAX_REPLACEMENT_CHARS ||
                    pattern.startsWith(REGEX_PREFIX, ignoreCase = true) ||
                    (key !in rules && rules.size >= MAX_RULES)
                if (bad) {
                    ignored++
                    continue
                }
                rules[key] = Rule(pattern, replacement, ignoreCase)
            }
            if (rules.isEmpty()) return SpeechRules(emptyMap(), 0, ignored)
            // Chữ đầu đã hạ chữ thường làm khóa tra nhanh; mỗi nhóm xếp dài trước để "quy tắc dài nhất thắng". Cùng độ dài thì quy tắc
            // PHÂN BIỆT hoa thường đứng trước (cụ thể hơn): "ZALO=a" thắng "zalo=b" khi gặp đúng "ZALO". sortedWith ổn định.
            val grouped = rules.values.groupBy { it.pattern.first().lowercaseChar() }
                .mapValues { (_, list) ->
                    list.sortedWith(compareByDescending<Rule> { it.pattern.length }.thenBy { it.ignoreCase })
                }
            return SpeechRules(grouped, rules.size, ignored)
        }
    }
}

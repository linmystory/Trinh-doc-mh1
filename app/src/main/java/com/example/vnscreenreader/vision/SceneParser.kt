package com.example.vnscreenreader.vision

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Chặn JSON lồng quá sâu TRƯỚC khi đưa cho `org.json` (bộ phân tích đệ quy: chuỗi `[[[[...` vài chục nghìn cấp làm tràn ngăn xếp
 * và sập cả tiến trình, mà `StackOverflowError` không phải `Exception` nên `catch (e: Exception)` không bắt được).
 */
object JsonGuard {
    const val MAX_DEPTH = 24

    /** true nếu độ sâu ngoặc `{`/`[` (không tính trong chuỗi ký tự) không vượt [maxDepth]. */
    fun depthWithin(json: String, maxDepth: Int = MAX_DEPTH): Boolean {
        var depth = 0
        var inString = false
        var escaped = false
        for (ch in json) {
            if (inString) {
                when {
                    escaped -> escaped = false
                    ch == '\\' -> escaped = true
                    ch == '"' -> inString = false
                }
                continue
            }
            when (ch) {
                '"' -> inString = true
                '{', '[' -> if (++depth > maxDepth) return false
                '}', ']' -> if (depth > 0) depth--
            }
        }
        return true
    }
}

/** Đọc trường JSON an toàn: JSON null, thiếu khóa hoặc sai kiểu đều cho "" (tránh `optString` trả về chữ "null"). */
internal object JsonRead {
    fun str(o: JSONObject, key: String): String = if (!o.has(key) || o.isNull(key)) "" else (o.opt(key) as? String).orEmpty()

    fun strAt(a: JSONArray, index: Int): String = if (a.isNull(index)) "" else (a.opt(index) as? String).orEmpty()
}

/**
 * Đọc câu trả lời của mô hình thành [SceneResult]. Đầu vào là DỮ LIỆU KHÔNG TIN CẬY (mô hình có thể bị chữ trong ảnh dẫn dắt), nên:
 * giới hạn độ dài/số lượng, bỏ ký tự điều khiển và ký tự đảo chiều chữ, chặn JSON lồng sâu, và chỉ ĐỌC lên (không bao giờ làm theo).
 */
object SceneParser {
    const val MAX_DESCRIPTION = 1_500
    const val MAX_NAME = 80
    const val MAX_TEXT = 3_000
    const val MAX_WARNING = 200
    const val MAX_OBJECTS = 12
    const val MAX_WARNINGS = 4
    const val MAX_INPUT = 200_000

    fun parse(modelText: String?): SceneResult? {
        if (modelText == null || modelText.isBlank() || modelText.length > MAX_INPUT) return null
        val json = extractJsonObject(modelText)
        if (json == null) {
            // Mô hình trả lời bằng văn xuôi: đọc nguyên văn (đã làm sạch). Nhưng nếu trông như JSON hỏng thì KHÔNG đọc dấu ngoặc ra loa.
            if (modelText.contains('{') || modelText.contains('[')) return null
            val prose = clean(stripFence(modelText), MAX_DESCRIPTION)
            return if (prose.isEmpty()) null else SceneResult(prose, emptyList(), "", emptyList())
        }
        if (!JsonGuard.depthWithin(json)) return null
        val root = try {
            JSONObject(json)
        } catch (e: JSONException) {
            return null
        }
        val result = SceneResult(
            description = clean(str(root, "description"), MAX_DESCRIPTION),
            objects = objects(root.optJSONArray("objects")),
            text = clean(str(root, "text"), MAX_TEXT),
            warnings = warnings(root.optJSONArray("warnings")),
        )
        return if (result.isEmpty) null else result
    }

    private fun objects(array: JSONArray?): List<SceneObject> {
        if (array == null) return emptyList()
        val out = ArrayList<SceneObject>()
        var i = 0
        while (i < array.length() && i < MAX_OBJECTS * 2 && out.size < MAX_OBJECTS) {
            val o = array.optJSONObject(i++) ?: continue
            val name = clean(str(o, "name"), MAX_NAME)
            if (name.isEmpty()) continue
            out += SceneObject(name, placementOf(o))
        }
        return out
    }

    private fun placementOf(o: JSONObject): Placement? {
        val box = o.optJSONArray("box_2d")
        if (box != null && box.length() == 4) {
            val v = DoubleArray(4) { idx -> box.optDouble(idx, Double.NaN) }
            Placement.ofBox1000(v[0], v[1], v[2], v[3])?.let { return it }
        }
        return Placement.fromWord(str(o, "position"))
    }

    private fun warnings(array: JSONArray?): List<String> {
        if (array == null) return emptyList()
        val out = ArrayList<String>()
        var i = 0
        while (i < array.length() && i < MAX_WARNINGS * 2 && out.size < MAX_WARNINGS) {
            val w = clean(strAt(array, i++), MAX_WARNING)
            if (w.isNotEmpty()) out += w
        }
        return out
    }

    private fun str(o: JSONObject, key: String): String = JsonRead.str(o, key)

    private fun strAt(a: JSONArray, index: Int): String = JsonRead.strAt(a, index)

    /** Bỏ hàng rào ```json ... ```. */
    internal fun stripFence(text: String): String {
        val t = text.trim()
        if (!t.startsWith("```")) return t
        val afterOpen = t.indexOf('\n').let { if (it < 0) return "" else t.substring(it + 1) }
        return afterOpen.removeSuffix("```").trim()
    }

    /** Đối tượng JSON đầu tiên trong [text] (ngoặc cân bằng, bỏ qua ngoặc trong chuỗi); null nếu không có hoặc chưa đóng. */
    internal fun extractJsonObject(text: String): String? {
        val start = text.indexOf('{')
        if (start < 0) return null
        var depth = 0
        var inString = false
        var escaped = false
        for (i in start until text.length) {
            val ch = text[i]
            if (inString) {
                when {
                    escaped -> escaped = false
                    ch == '\\' -> escaped = true
                    ch == '"' -> inString = false
                }
                continue
            }
            when (ch) {
                '"' -> inString = true
                '{' -> depth++
                '}' -> if (--depth == 0) return text.substring(start, i + 1)
            }
        }
        return null
    }

    /**
     * Làm sạch để đọc thành tiếng: bỏ ký tự điều khiển, ký tự độ rộng 0 và ký tự đảo chiều chữ (có thể dùng để giấu hoặc đảo nội dung),
     * gộp khoảng trắng và xuống dòng thành một dấu cách, rồi cắt ở [max] ký tự (không cắt đôi cặp thay thế).
     */
    fun clean(input: String, max: Int): String {
        val sb = StringBuilder(minOf(input.length, max + 2))
        var pendingSpace = false
        for (ch in input) {
            // Ký tự vô hình viết bằng dạng thoát Unicode, không để ký tự ẩn nguyên văn trong mã nguồn (lint báo lỗi
            // ByteOrderMark với U+FEFF): U+200B..U+200F khoảng trắng và dấu độ rộng 0, dấu hướng; U+202A..U+202E nhúng và
            // ghi đè hướng chữ; U+2066..U+2069 cô lập hướng chữ; U+FEFF khoảng trắng không ngắt độ rộng 0 (còn gọi là BOM).
            val drop = Character.isISOControl(ch) && !ch.isWhitespace() ||
                ch in '\u200B'..'\u200F' || ch in '\u202A'..'\u202E' || ch in '\u2066'..'\u2069' || ch == '\uFEFF'
            if (drop) continue
            if (ch.isWhitespace()) {
                pendingSpace = true
                continue
            }
            if (pendingSpace && sb.isNotEmpty()) sb.append(' ')
            pendingSpace = false
            sb.append(ch)
            if (sb.length >= max) break
        }
        var out = sb.toString()
        if (out.length > max) out = out.substring(0, max)
        if (out.isNotEmpty() && Character.isHighSurrogate(out.last())) out = out.dropLast(1)
        return out.trim()
    }
}

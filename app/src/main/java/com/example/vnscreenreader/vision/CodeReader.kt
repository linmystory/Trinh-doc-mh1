package com.example.vnscreenreader.vision

import com.example.vnscreenreader.core.S
import com.example.vnscreenreader.core.t
import java.io.ByteArrayOutputStream
import java.util.Locale

/**
 * Loại mã do bộ quét báo. Đây là kiểu của RIÊNG ứng dụng: phép đổi từ hằng số của ML Kit nằm ở `ai/mlkit/MlKitBarcodeScanner` và dùng chính các hằng của
 * thư viện (`Barcode.FORMAT_QR_CODE`...), nên không thể lệch số; phần logic ở đây thuần Kotlin và kiểm thử được trên máy.
 */
enum class CodeFormat(val spokenName: String?, val isProduct: Boolean = false) {
    QR(null),
    AZTEC("Aztec"),
    DATA_MATRIX("Data Matrix"),
    PDF417("PDF417"),
    CODE_128(null),
    CODE_39(null),
    CODE_93(null),
    CODABAR(null),
    ITF(null),
    EAN_13(null, true),
    EAN_8(null, true),
    UPC_A(null, true),
    UPC_E(null, true),
    UNKNOWN(null),
}

/** Loại nội dung do bộ quét suy ra (chỉ là gợi ý: [CodeReader] tự nhận dạng lại từ chuỗi thô để không phụ thuộc thư viện). */
enum class CodeType { UNKNOWN, CONTACT, EMAIL, ISBN, PHONE, PRODUCT, SMS, TEXT, URL, WIFI, GEO, EVENT, LICENSE }

/** Một mã đọc được. [raw] là chuỗi thô, [display] là chuỗi hiển thị của thư viện (dùng khi không có [raw]). */
data class ScannedCode(val format: CodeFormat, val type: CodeType, val raw: String?, val display: String?)

/**
 * Chuyển mã QR/mã vạch thành lời đọc. Dữ liệu trong mã là KHÔNG TIN CẬY (ai cũng in được mã), nên:
 * chỉ ĐỌC lên, không bao giờ mở đường dẫn/gọi số/gửi tin; mật khẩu Wi-Fi không được đọc ra (chỉ nói là có); chuỗi bị làm sạch (ký tự điều khiển, đảo chiều chữ)
 * và giới hạn độ dài; đường dẫn chỉ đọc phần máy chủ thật (bỏ phần "tên:mật-khẩu@" thường dùng để giả mạo) cộng đường dẫn rút gọn.
 */
object CodeReader {
    const val MAX_CODES = 3
    const val MAX_URL = 100
    const val MAX_TEXT = 300
    private const val MAX_RAW = 4_000

    /** Câu đọc cho các mã trong khung (tối đa [MAX_CODES], bỏ mã trùng); rỗng nếu không có mã nào đọc được. */
    fun describe(codes: List<ScannedCode>): String =
        codes.asSequence().mapNotNull { one(it) }.distinct().take(MAX_CODES).joinToString(". ") { it.trimEnd('.', ' ') }

    internal fun one(code: ScannedCode): String? {
        val raw = (code.raw?.takeIf { it.isNotBlank() } ?: code.display).orEmpty().take(MAX_RAW).trim()
        if (raw.isEmpty()) return null
        return container(code.format) + ": " + content(code, raw)
    }

    private fun container(format: CodeFormat): String {
        val named = format.spokenName
        return when {
            format == CodeFormat.QR -> t(S.CODE_FMT_QR)
            named != null -> t(S.CODE_FMT_NAMED, named)
            else -> t(S.CODE_FMT_BAR)
        }
    }

    /** Nhận dạng theo tiền tố của chuỗi thô trước (không tin hoàn toàn vào loại do thư viện báo), rồi mới tới gợi ý của thư viện. */
    private fun content(code: ScannedCode, raw: String): String {
        val lower = raw.lowercase(Locale.ROOT)
        // Không viết sẵn địa chỉ http không mã hóa trong mã (bài kiểm thử cấm): so tên giao thức đứng trước dấu hai chấm và hai gạch chéo.
        val scheme = if (lower.indexOf("://") in 1..10) lower.substringBefore("://") else ""
        return when {
            lower.startsWith("wifi:") -> wifi(raw)
            lower.startsWith("begin:vcard") || lower.startsWith("mecard:") -> contact(raw)
            lower.startsWith("begin:vevent") || lower.startsWith("begin:vcalendar") -> event(raw)
            lower.startsWith("tel:") -> phone(raw.substring(4), raw)
            lower.startsWith("mailto:") -> email(raw.substring(7), raw)
            lower.startsWith("smsto:") -> sms(raw.substring(6), raw)
            lower.startsWith("sms:") -> sms(raw.substring(4), raw)
            lower.startsWith("geo:") -> geo(raw.substring(4), raw)
            scheme == "http" || scheme == "https" || lower.startsWith("www.") -> url(raw)
            code.type == CodeType.URL -> url(raw)
            code.format.isProduct || code.type == CodeType.PRODUCT || code.type == CodeType.ISBN -> product(code, raw)
            else -> text(raw)
        }
    }

    private fun wifi(raw: String): String {
        val wifi = WifiPayload.parse(raw) ?: return t(S.CODE_WIFI_BAD)
        val security = when {
            wifi.open -> t(S.CODE_SEC_OPEN)
            wifi.type.isEmpty() -> t(S.CODE_SEC_PASSWORD)
            else -> wifi.type.uppercase(Locale.ROOT)
        }
        val head = t(S.CODE_WIFI, SceneParser.clean(wifi.ssid, 64), SceneParser.clean(security, 24))
        // Mật khẩu KHÔNG bao giờ được đọc hay hiện ra: người xung quanh nghe được, và màn hình kết quả cũng được đọc bởi trình đọc khác.
        return if (wifi.hasPassword) head + ". " + t(S.CODE_WIFI_PASS_HIDDEN) else head
    }

    private fun contact(raw: String): String {
        val c = ContactPayload.parse(raw) ?: return text(raw)
        val parts = ArrayList<String>()
        if (c.name.isNotEmpty()) parts += SceneParser.clean(c.name, 80)
        Digits.spoken(c.phone).takeIf { it.isNotEmpty() }?.let { parts += t(S.CODE_CONTACT_PHONE, it) }
        if (c.email.isNotEmpty()) parts += t(S.CODE_CONTACT_EMAIL, SceneParser.clean(c.email, 100))
        if (c.org.isNotEmpty()) parts += t(S.CODE_CONTACT_ORG, SceneParser.clean(c.org, 80))
        return t(S.CODE_CONTACT, parts.joinToString(", "))
    }

    private fun event(raw: String): String {
        val e = EventPayload.parse(raw) ?: return text(raw)
        val parts = ArrayList<String>()
        if (e.summary.isNotEmpty()) parts += SceneParser.clean(e.summary, 100)
        if (e.start.isNotEmpty()) parts += t(S.CODE_EVENT_START, SceneParser.clean(e.start, 40))
        if (e.place.isNotEmpty()) parts += t(S.CODE_EVENT_PLACE, SceneParser.clean(e.place, 80))
        return t(S.CODE_EVENT, parts.joinToString(", "))
    }

    private fun phone(rest: String, raw: String): String {
        val spoken = Digits.spoken(PercentDecode.decode(rest.substringBefore('?')))
        return if (spoken.isEmpty()) text(raw) else t(S.CODE_PHONE, spoken)
    }

    private fun email(rest: String, raw: String): String {
        val address = PercentDecode.decode(rest.substringBefore('?')).trim()
        return if (address.isEmpty()) text(raw) else t(S.CODE_EMAIL, SceneParser.clean(address, 120))
    }

    /** Hai dạng: `SMSTO:số:nội dung` và `sms:số?body=nội dung`. */
    private fun sms(rest: String, raw: String): String {
        val head = rest.substringBefore('?')
        val query = rest.substringAfter('?', "")
        val colon = head.indexOf(':')
        val number = if (colon >= 0) head.substring(0, colon) else head
        val body = if (colon >= 0) head.substring(colon + 1) else QueryString.param(query, "body")
        val spoken = Digits.spoken(PercentDecode.decode(number))
        if (spoken.isEmpty()) return text(raw)
        val message = SceneParser.clean(PercentDecode.decode(body), 160)
        return if (message.isEmpty()) t(S.CODE_SMS, spoken) else t(S.CODE_SMS_BODY, spoken, message)
    }

    private fun geo(rest: String, raw: String): String {
        val coords = rest.substringBefore('?').substringBefore(';').split(',')
        val lat = coords.getOrNull(0)?.trim()?.toDoubleOrNull()
        val lon = coords.getOrNull(1)?.trim()?.toDoubleOrNull()
        if (lat == null || lon == null || !lat.isFinite() || !lon.isFinite() || lat !in -90.0..90.0 || lon !in -180.0..180.0) return text(raw)
        return t(S.CODE_GEO, coordinate(lat), coordinate(lon))
    }

    private fun coordinate(value: Double): String = String.format(Locale.ROOT, "%.5f", value).trimEnd('0').trimEnd('.')

    private fun url(raw: String): String {
        val withScheme = if (raw.contains("://")) raw else "https://$raw"
        val shown = UrlParts.hostAndRest(withScheme) ?: raw
        return t(S.CODE_URL, SceneParser.clean(shown, MAX_URL))
    }

    private fun product(code: ScannedCode, raw: String): String {
        val digits = raw.filter { it in '0'..'9' }
        if (digits.isEmpty()) return text(raw)
        val isbn = code.type == CodeType.ISBN ||
            (code.format == CodeFormat.EAN_13 && (digits.startsWith("978") || digits.startsWith("979")))
        return t(if (isbn) S.CODE_ISBN else S.CODE_PRODUCT, Digits.spoken(digits))
    }

    /** Chuỗi chỉ gồm chữ số (mã kho, số hóa đơn) đọc từng chữ số để giọng đọc không đọc thành một con số khổng lồ. */
    private fun text(raw: String): String {
        val digitsOnly = raw.length >= 6 && raw.all { it in '0'..'9' }
        return t(S.CODE_TEXT, if (digitsOnly) Digits.spoken(raw) else SceneParser.clean(raw, MAX_TEXT))
    }
}

/** Chữ số cách nhau bằng dấu cách (giọng đọc đọc từng chữ số); giữ dấu cộng đứng đầu. Tối đa 40 ký tự. */
internal object Digits {
    private const val MAX = 40

    fun spoken(value: String): String {
        val sb = StringBuilder()
        var count = 0
        for (ch in value) {
            val keep = ch in '0'..'9' || (ch == '+' && sb.isEmpty())
            if (!keep) continue
            if (sb.isNotEmpty()) sb.append(' ')
            sb.append(ch)
            if (++count >= MAX) break
        }
        return sb.toString()
    }
}

/** Giải mã %XX (UTF-8). Dấu cộng giữ nguyên (số điện thoại `+84...`). */
internal object PercentDecode {
    fun decode(value: String): String {
        if (value.indexOf('%') < 0) return value
        val out = ByteArrayOutputStream(value.length)
        var i = 0
        while (i < value.length) {
            val hi = if (value[i] == '%' && i + 2 < value.length) Character.digit(value[i + 1], 16) else -1
            val lo = if (hi >= 0) Character.digit(value[i + 2], 16) else -1
            if (hi >= 0 && lo >= 0) {
                out.write(hi * 16 + lo)
                i += 3
            } else {
                val cp = value.codePointAt(i)
                out.write(String(Character.toChars(cp)).toByteArray(Charsets.UTF_8))
                i += Character.charCount(cp)
            }
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }
}

internal object QueryString {
    /** Giá trị đầu tiên của tham số [name] (không phân biệt hoa thường) trong chuỗi `a=1&b=2`; rỗng nếu không có. */
    fun param(query: String, name: String): String {
        for (pair in query.split('&').take(32)) {
            val eq = pair.indexOf('=')
            if (eq > 0 && pair.substring(0, eq).equals(name, ignoreCase = true)) return pair.substring(eq + 1)
        }
        return ""
    }
}

/**
 * Tách "máy chủ/đường dẫn" của một địa chỉ bằng xử lý chuỗi thuần (không dùng lớp mạng nào: chỉ CloudClient được chạm mạng).
 * Phần "tên:mật-khẩu@" trước máy chủ bị bỏ: `https://ngan-hang.vn@trang-gia.com/` thật ra đi tới `trang-gia.com`. Dấu `\` cũng kết thúc phần
 * máy chủ vì trình duyệt coi nó như `/`.
 */
internal object UrlParts {
    fun hostAndRest(url: String): String? {
        val s = url.trim()
        val schemeEnd = s.indexOf("://")
        if (schemeEnd <= 0) return null
        val after = s.substring(schemeEnd + 3)
        val authorityEnd = after.indexOfFirst { it == '/' || it == '\\' || it == '?' || it == '#' }.let { if (it < 0) after.length else it }
        val host = after.substring(0, authorityEnd).substringAfterLast('@')
        if (host.isEmpty()) return null
        val rest = after.substring(authorityEnd).let { if (it == "/") "" else it }
        return host.lowercase(Locale.ROOT) + rest
    }
}

/** Mã Wi-Fi `WIFI:T:WPA;S:tên;P:mật khẩu;H:false;;` (ký tự `\ ; , : "` được thoát bằng dấu `\`). */
internal object WifiPayload {
    class Wifi(val ssid: String, val type: String, val hasPassword: Boolean) {
        /** Mạng mở: khai báo `nopass`, hoặc không khai báo kiểu và không có mật khẩu. */
        val open: Boolean get() = type.equals("nopass", ignoreCase = true) || (type.isEmpty() && !hasPassword)
    }

    fun parse(raw: String): Wifi? {
        if (!raw.startsWith("WIFI:", ignoreCase = true)) return null
        var ssid = ""
        var type = ""
        var hasPassword = false
        for (field in splitUnescaped(raw.substring(5), ';').take(64)) {
            val colon = field.indexOf(':')
            if (colon <= 0) continue
            val value = unescape(field.substring(colon + 1))
            when (field.substring(0, colon).uppercase(Locale.ROOT)) {
                "S" -> ssid = value.removeSurrounding("\"")
                "T" -> type = value.trim()
                "P" -> hasPassword = value.isNotEmpty()
            }
        }
        return if (ssid.isEmpty()) null else Wifi(ssid, type, hasPassword)
    }

    /** Tách theo [sep] không bị thoát; GIỮ cặp thoát (`\x`) nguyên để [unescape] xử lý sau. */
    internal fun splitUnescaped(s: String, sep: Char): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        var escaped = false
        for (ch in s) {
            when {
                escaped -> {
                    sb.append('\\').append(ch)
                    escaped = false
                }
                ch == '\\' -> escaped = true
                ch == sep -> {
                    out += sb.toString()
                    sb.setLength(0)
                }
                else -> sb.append(ch)
            }
        }
        if (escaped) sb.append('\\')
        out += sb.toString()
        return out
    }

    internal fun unescape(s: String): String {
        val sb = StringBuilder(s.length)
        var escaped = false
        for (ch in s) {
            if (escaped) {
                sb.append(ch)
                escaped = false
            } else if (ch == '\\') {
                escaped = true
            } else {
                sb.append(ch)
            }
        }
        return sb.toString()
    }
}

/** Danh bạ dạng vCard (`BEGIN:VCARD`) hoặc MECARD (`MECARD:N:Họ,Tên;TEL:...;EMAIL:...;;`). Chỉ lấy tên, điện thoại, thư điện tử, tổ chức. */
internal object ContactPayload {
    class Contact(val name: String, val phone: String, val email: String, val org: String)

    fun parse(raw: String): Contact? = if (raw.startsWith("MECARD:", ignoreCase = true)) mecard(raw.substring(7)) else vcard(raw)

    private fun vcard(raw: String): Contact? {
        var fn = ""
        var n = ""
        var tel = ""
        var email = ""
        var org = ""
        for (line in raw.lineSequence().take(200)) {
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            // Bỏ tham số (`TEL;TYPE=CELL`) và tiền tố nhóm của Apple (`item1.TEL`).
            val name = line.substring(0, colon).substringBefore(';').substringAfterLast('.').uppercase(Locale.ROOT)
            val value = line.substring(colon + 1).trim()
            when (name) {
                "FN" -> if (fn.isEmpty()) fn = value
                "N" -> if (n.isEmpty()) n = nameFromN(value)
                "TEL" -> if (tel.isEmpty()) tel = value
                "EMAIL" -> if (email.isEmpty()) email = value
                "ORG" -> if (org.isEmpty()) org = value.replace(';', ' ').trim()
            }
        }
        return build(fn.ifEmpty { n }, tel, email, org)
    }

    /** `N:Họ;Tên;Đệm;Tiền tố;Hậu tố` -> "Tên Họ". */
    private fun nameFromN(value: String): String {
        val p = value.split(';')
        return ((p.getOrElse(1) { "" }) + " " + p[0]).trim()
    }

    private fun mecard(body: String): Contact? {
        var name = ""
        var tel = ""
        var email = ""
        var org = ""
        for (field in WifiPayload.splitUnescaped(body, ';').take(64)) {
            val colon = field.indexOf(':')
            if (colon <= 0) continue
            val value = WifiPayload.unescape(field.substring(colon + 1)).trim()
            when (field.substring(0, colon).uppercase(Locale.ROOT)) {
                "N" -> if (name.isEmpty()) name = value.split(',').let { if (it.size >= 2) (it[1] + " " + it[0]).trim() else value }
                "TEL" -> if (tel.isEmpty()) tel = value
                "EMAIL" -> if (email.isEmpty()) email = value
                "ORG" -> if (org.isEmpty()) org = value
            }
        }
        return build(name, tel, email, org)
    }

    private fun build(name: String, tel: String, email: String, org: String): Contact? =
        if (name.isEmpty() && tel.isEmpty() && email.isEmpty()) null else Contact(name, tel, email, org)
}

/** Lịch hẹn dạng iCalendar (`BEGIN:VEVENT`): tiêu đề, giờ bắt đầu, địa điểm. */
internal object EventPayload {
    class Event(val summary: String, val start: String, val place: String)

    private val DATE = Regex("^(\\d{4})(\\d{2})(\\d{2})(?:T(\\d{2})(\\d{2})(?:\\d{2})?Z?)?$")

    fun parse(raw: String): Event? {
        var summary = ""
        var start = ""
        var place = ""
        for (line in raw.lineSequence().take(200)) {
            val colon = line.indexOf(':')
            if (colon <= 0) continue
            val name = line.substring(0, colon).substringBefore(';').substringAfterLast('.').uppercase(Locale.ROOT)
            val value = line.substring(colon + 1).trim().replace("\\n", " ").replace("\\N", " ").replace("\\,", ",").replace("\\;", ";")
            when (name) {
                "SUMMARY" -> if (summary.isEmpty()) summary = value
                "DTSTART" -> if (start.isEmpty()) start = formatDate(value)
                "LOCATION" -> if (place.isEmpty()) place = value
            }
        }
        return if (summary.isEmpty() && start.isEmpty()) null else Event(summary, start, place)
    }

    /** `20261211T090000Z` -> `2026-12-11 09:00`; chỉ ngày -> `2026-12-11`; dạng lạ giữ nguyên. */
    internal fun formatDate(value: String): String {
        val m = DATE.matchEntire(value) ?: return value
        val g = m.groupValues
        val day = "${g[1]}-${g[2]}-${g[3]}"
        return if (g[4].isEmpty()) day else "$day ${g[4]}:${g[5]}"
    }
}

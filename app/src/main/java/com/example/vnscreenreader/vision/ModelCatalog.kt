package com.example.vnscreenreader.vision

import java.util.Locale
import org.json.JSONException
import org.json.JSONObject

/**
 * Một mô hình để người dùng chọn: [id] đi vào yêu cầu gọi AI, [label] để hiện và đọc, [created] (giây Unix, 0 nếu không biết) chỉ dùng để sắp xếp.
 */
data class ModelOption(val id: String, val label: String, val created: Long = 0L)

/** Một trang kết quả của lệnh liệt kê mô hình. [next] khác null = còn trang sau (mã trang của Gemini, id cuối của Anthropic). */
class ModelPage(val models: List<ModelOption>, val next: String?)

sealed interface ModelPageResult {
    data class Ok(val page: ModelPage) : ModelPageResult
    data class Failure(val kind: CloudFailure) : ModelPageResult
}

sealed interface ModelListOutcome {
    data class Success(val models: List<ModelOption>) : ModelListOutcome
    data class Failure(val kind: CloudFailure) : ModelListOutcome
}

/**
 * Danh sách mô hình theo nhà cung cấp: gợi ý dựng sẵn (hiện ngay khi chọn nhà cung cấp) và danh sách THẬT tải bằng khóa của người dùng
 * (nút "Tải danh sách mô hình"). Thuần Kotlin + org.json; việc gọi mạng nằm ở `camera/CloudClient` (nơi duy nhất được dùng mạng).
 *
 * Nguồn hợp đồng (đã đọc tài liệu chính thức, bản chép 11/2026):
 * - Gemini: `GET /v1beta/models?pageSize=&pageToken=` -> `{models:[{name:"models/...", displayName, supportedGenerationMethods[]}], nextPageToken}`.
 *   Tài liệu KHÔNG có trường cho biết mô hình nhận ảnh hay không, nên lọc theo phương thức sinh nội dung và tên (suy đoán, chưa xác minh với từng mô hình).
 * - Anthropic: `GET /v1/models?limit=&after_id=` -> `{data:[{id, display_name, capabilities?, lifecycle?}], has_more, last_id}`.
 * - OpenAI: `GET /v1/models` -> `{data:[{id, created}]}`; KHÔNG có thông tin khả năng nên lọc theo tên (suy đoán, chưa xác minh).
 * Mọi trường ngoài `id`/`name` đều được đọc dung sai: thiếu hoặc khác kiểu thì bỏ qua chứ không làm hỏng cả danh sách. Người dùng luôn có thể tự gõ tên mô hình.
 */
object ModelCatalog {
    const val MAX_PAGES = 6
    const val MAX_MODELS = 40
    private const val PAGE_SIZE = 100
    private const val MAX_ENTRIES_PER_PAGE = 1_000
    private const val MAX_LABEL = 120
    private const val ENVELOPE_DEPTH = 32
    private val CURSOR = Regex("^[A-Za-z0-9._~=+/:-]{1,512}$")
    private val OPENAI_REASONING = Regex("^o\\d[a-z0-9.-]*$")

    private val GEMINI_SKIP = listOf("embedding", "tts", "image", "live", "audio", "robotics", "computer-use")
    private val OPENAI_SKIP = listOf(
        "embedding", "whisper", "tts", "audio", "realtime", "transcribe", "image", "dall", "moderation",
        "instruct", "search", "codex", "davinci", "babbage", "computer-use", "deep-research", "sora",
    )

    /** Gợi ý dựng sẵn, chưa kiểm với tài khoản của người dùng. OpenAI để trống: chưa tra được mã hiện hành, người dùng tải danh sách hoặc tự gõ. */
    fun suggestions(provider: CloudProvider): List<ModelOption> = when (provider) {
        CloudProvider.GEMINI ->
            listOf("gemini-3.8-flash", "gemini-3.6-flash", "gemini-3.5-flash-lite", "gemini-3.1-flash-lite").map { ModelOption(it, it) }
        CloudProvider.ANTHROPIC -> listOf(
            option("claude-haiku-5-5", "Claude Haiku 5.5"),
            option("claude-sonnet-5-5", "Claude Sonnet 5.5"),
            option("claude-opus-5-5", "Claude Opus 5.5"),
            option("claude-fable-5-1", "Claude Fable 5.1"),
        ).filterNotNull()
        CloudProvider.OPENAI -> emptyList()
    }

    /**
     * Yêu cầu lấy một trang danh sách (GET, không thân). Khóa nằm ở header. [cursor] là mã trang/id cuối của trang trước; null nếu không hợp lệ
     * hoặc thiếu khóa. OpenAI không phân trang nên bỏ qua [cursor].
     */
    fun listRequest(provider: CloudProvider, apiKey: String, cursor: String? = null): HttpRequestSpec? {
        if (apiKey.isEmpty()) return null
        if (cursor != null && !CURSOR.matches(cursor)) return null
        val encoded = cursor?.let { UrlQuery.encode(it) }
        return when (provider) {
            CloudProvider.GEMINI -> HttpRequestSpec(
                url = "https://${provider.host}/v1beta/models?pageSize=$PAGE_SIZE" + (encoded?.let { "&pageToken=$it" } ?: ""),
                headers = mapOf("x-goog-api-key" to apiKey),
                body = "",
                method = "GET",
            )
            CloudProvider.ANTHROPIC -> HttpRequestSpec(
                url = "https://${provider.host}/v1/models?limit=$PAGE_SIZE" + (encoded?.let { "&after_id=$it" } ?: ""),
                headers = mapOf("x-api-key" to apiKey, "anthropic-version" to CloudCodec.ANTHROPIC_VERSION),
                body = "",
                method = "GET",
            )
            CloudProvider.OPENAI -> HttpRequestSpec(
                url = "https://${provider.host}/v1/models",
                headers = mapOf("Authorization" to "Bearer $apiKey"),
                body = "",
                method = "GET",
            )
        }
    }

    /** Đọc một trang phản hồi. Mã HTTP lỗi hoặc thân hỏng cho [ModelPageResult.Failure]; thân hợp lệ nhưng không có mô hình dùng được vẫn là trang rỗng. */
    fun parsePage(provider: CloudProvider, status: Int, body: String?): ModelPageResult {
        if (status !in 200..299) return ModelPageResult.Failure(CloudCodec.failureForStatus(status, body.orEmpty()))
        if (body.isNullOrEmpty() || body.length > CloudCodec.MAX_BODY_CHARS || !JsonGuard.depthWithin(body, ENVELOPE_DEPTH)) {
            return ModelPageResult.Failure(CloudFailure.EMPTY)
        }
        val root = try {
            JSONObject(body)
        } catch (e: JSONException) {
            return ModelPageResult.Failure(CloudFailure.EMPTY)
        }
        return ModelPageResult.Ok(
            when (provider) {
                CloudProvider.GEMINI -> geminiPage(root)
                CloudProvider.ANTHROPIC -> anthropicPage(root)
                CloudProvider.OPENAI -> openAiPage(root)
            },
        )
    }

    /** Gộp các trang: bỏ trùng, sắp xếp (bản ổn định mới nhất lên đầu) và cắt còn [MAX_MODELS]. */
    fun assemble(provider: CloudProvider, pages: List<ModelPage>): List<ModelOption> {
        val seen = HashSet<String>()
        val all = ArrayList<ModelOption>()
        for (page in pages) for (model in page.models) if (seen.add(model.id)) all += model
        val ordered = when (provider) {
            CloudProvider.GEMINI -> all.sortedWith(
                compareBy<ModelOption> { isPreview(it.id) }.thenComparator { a, b -> NaturalOrder.compare(b.id, a.id) },
            )
            // Tài liệu Anthropic trả theo thứ tự máy chủ chọn; giữ nguyên.
            CloudProvider.ANTHROPIC -> all
            CloudProvider.OPENAI -> all.sortedByDescending { it.created }
        }
        return ordered.take(MAX_MODELS)
    }

    private fun geminiPage(root: JSONObject): ModelPage {
        val array = root.optJSONArray("models")
        val out = ArrayList<ModelOption>()
        if (array != null) {
            for (i in 0 until minOf(array.length(), MAX_ENTRIES_PER_PAGE)) {
                val m = array.optJSONObject(i) ?: continue
                val id = JsonRead.str(m, "name").removePrefix("models/")
                if (!isGeminiChatId(id) || !generatesContent(m)) continue
                option(id, JsonRead.str(m, "displayName"))?.let { out += it }
            }
        }
        return ModelPage(out, JsonRead.str(root, "nextPageToken").takeIf { it.isNotEmpty() })
    }

    /** Thiếu trường phương thức thì không loại (không đủ căn cứ); có mà không phải sinh nội dung (nhúng, hội thoại trực tiếp...) thì loại. */
    private fun generatesContent(model: JSONObject): Boolean {
        val methods = model.optJSONArray("supportedGenerationMethods") ?: return true
        for (i in 0 until minOf(methods.length(), 32)) {
            val method = JsonRead.strAt(methods, i)
            if (method == "generateContent" || method.contains("nteraction")) return true
        }
        return false
    }

    private fun anthropicPage(root: JSONObject): ModelPage {
        val array = root.optJSONArray("data")
        val out = ArrayList<ModelOption>()
        if (array != null) {
            for (i in 0 until minOf(array.length(), MAX_ENTRIES_PER_PAGE)) {
                val m = array.optJSONObject(i) ?: continue
                if (!anthropicUsable(m)) continue
                option(JsonRead.str(m, "id"), JsonRead.str(m, "display_name"))?.let { out += it }
            }
        }
        val last = JsonRead.str(root, "last_id")
        return ModelPage(out, if (root.optBoolean("has_more", false) && last.isNotEmpty()) last else null)
    }

    /** Loại mô hình đã ngừng/sắp ngừng và mô hình khai báo rõ là KHÔNG nhận ảnh; thiếu thông tin thì giữ. */
    private fun anthropicUsable(model: JSONObject): Boolean {
        // Gán vào biến kiểu Any? tường minh: android.jar đánh dấu JSONObject.opt là @Nullable nên
        // `when (val v = model.opt(..))` bị cảnh báo "not exhaustive" dù đã có nhánh else.
        val raw: Any? = model.opt("lifecycle")
        val lifecycle = when (raw) {
            is String -> raw
            is JSONObject -> JsonRead.str(raw, "status").ifEmpty { JsonRead.str(raw, "state") }
            else -> ""
        }.lowercase(Locale.ROOT)
        if (lifecycle == "retired" || lifecycle == "deprecated") return false
        val image = model.optJSONObject("capabilities")?.optJSONObject("image_input")
        if (image != null && image.has("supported") && !image.optBoolean("supported", true)) return false
        return true
    }

    private fun openAiPage(root: JSONObject): ModelPage {
        val array = root.optJSONArray("data")
        val out = ArrayList<ModelOption>()
        if (array != null) {
            for (i in 0 until minOf(array.length(), MAX_ENTRIES_PER_PAGE)) {
                val m = array.optJSONObject(i) ?: continue
                val id = JsonRead.str(m, "id")
                if (!isOpenAiChatId(id)) continue
                option(id, "")?.let { out += it.copy(created = m.optLong("created", 0L).coerceAtLeast(0L)) }
            }
        }
        return ModelPage(out, null)
    }

    internal fun isGeminiChatId(id: String): Boolean {
        val low = id.lowercase(Locale.ROOT)
        return low.startsWith("gemini") && GEMINI_SKIP.none { low.contains(it) }
    }

    internal fun isOpenAiChatId(id: String): Boolean {
        val low = id.lowercase(Locale.ROOT)
        val chat = low.startsWith("gpt-") || low.startsWith("chatgpt-") || OPENAI_REASONING.matches(low)
        return chat && OPENAI_SKIP.none { low.contains(it) }
    }

    private fun isPreview(id: String): Boolean {
        val low = id.lowercase(Locale.ROOT)
        return low.contains("preview") || low.contains("-exp")
    }

    /** null nếu [id] không hợp lệ (id đi vào đường dẫn URL nên phải qua [ModelRules]). Nhãn: "Tên hiển thị (id)" hoặc chỉ id. */
    private fun option(id: String, display: String): ModelOption? {
        val clean = ModelRules.sanitize(id) ?: return null
        val name = SceneParser.clean(display, MAX_LABEL)
        return ModelOption(clean, if (name.isEmpty() || name.equals(clean, ignoreCase = true)) clean else "$name ($clean)")
    }
}

/** Mã hóa phần trăm cho giá trị tham số truy vấn: chỉ giữ ký tự không dành riêng (RFC 3986), mọi byte khác thành %XX. */
internal object UrlQuery {
    private const val HEX = "0123456789ABCDEF"

    fun encode(value: String): String {
        val sb = StringBuilder(value.length + 8)
        for (byte in value.toByteArray(Charsets.UTF_8)) {
            val c = byte.toInt() and 0xFF
            val plain = c in 'A'.code..'Z'.code || c in 'a'.code..'z'.code || c in '0'.code..'9'.code ||
                c == '-'.code || c == '.'.code || c == '_'.code || c == '~'.code
            if (plain) {
                sb.append(c.toChar())
            } else {
                sb.append('%').append(HEX[c shr 4]).append(HEX[c and 15])
            }
        }
        return sb.toString()
    }
}

/** So sánh "tự nhiên": cụm chữ số so theo giá trị (3.10 > 3.8), chữ số đứng trước chữ cái. */
internal object NaturalOrder {
    private fun isDigit(c: Char): Boolean = c in '0'..'9'

    fun compare(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            val ca = a[i]
            val cb = b[j]
            if (isDigit(ca) && isDigit(cb)) {
                var ie = i
                while (ie < a.length && isDigit(a[ie])) ie++
                var je = j
                while (je < b.length && isDigit(b[je])) je++
                val na = a.substring(i, ie).trimStart('0')
                val nb = b.substring(j, je).trimStart('0')
                if (na.length != nb.length) return na.length.compareTo(nb.length)
                val c = na.compareTo(nb)
                if (c != 0) return c
                i = ie
                j = je
            } else {
                if (ca != cb) {
                    if (isDigit(ca)) return -1
                    if (isDigit(cb)) return 1
                    return ca.compareTo(cb)
                }
                i++
                j++
            }
        }
        return (a.length - i).compareTo(b.length - j)
    }
}

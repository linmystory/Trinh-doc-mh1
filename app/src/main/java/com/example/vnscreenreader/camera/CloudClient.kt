package com.example.vnscreenreader.camera

import com.example.vnscreenreader.core.Diag
import com.example.vnscreenreader.core.LogLevel
import com.example.vnscreenreader.vision.AnswerOutcome
import com.example.vnscreenreader.vision.CloudCodec
import com.example.vnscreenreader.vision.CloudConfig
import com.example.vnscreenreader.vision.CloudFailure
import com.example.vnscreenreader.vision.CloudOutcome
import com.example.vnscreenreader.vision.CloudPolicy
import com.example.vnscreenreader.vision.CloudPrompt
import com.example.vnscreenreader.vision.CloudProvider
import com.example.vnscreenreader.vision.GeminiApi
import com.example.vnscreenreader.vision.HttpRequestSpec
import com.example.vnscreenreader.vision.ModelCatalog
import com.example.vnscreenreader.vision.ModelListOutcome
import com.example.vnscreenreader.vision.ModelPage
import com.example.vnscreenreader.vision.ModelPageResult
import com.example.vnscreenreader.vision.TextOutcome
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/**
 * Gửi MỘT ảnh tới nhà cung cấp AI đám mây (mô tả cảnh, hoặc hỏi thêm về ảnh), gửi MỘT đoạn chữ để dịch (khi người dùng đã đồng ý riêng) và tải danh sách mô hình.
 * Nơi duy nhất trong ứng dụng gọi mạng bằng mã của chính ứng dụng.
 *
 * - Chỉ HTTPS và đúng máy chủ của [CloudProvider] (bài kiểm thử `NetworkSecurityConfigTest` buộc network_security_config.xml khớp danh sách này).
 * - Khóa API nằm ở header; không theo chuyển hướng (không để khóa bị gửi sang máy chủ khác); giới hạn thời gian và dung lượng phản hồi.
 * - Hủy coroutine = ngắt kết nối ngay (không đợi hết thời gian chờ).
 * - Gemini gọi bằng Interactions API; nếu bị từ chối vì lược đồ/tên/phản hồi rỗng/máy chủ lỗi thì thử MỘT lần bằng generateContent ([CloudCodec.shouldFallBack]).
 * - Nhật ký (thẻ CLOUD) chỉ ghi thao tác, nhà cung cấp, cách gọi Gemini, mã trạng thái, thời gian, dung lượng: KHÔNG khóa, KHÔNG nội dung yêu cầu/phản hồi, KHÔNG ảnh.
 */
class CloudClient {

    /** @param languageName tên tiếng Anh của ngôn ngữ ứng dụng ("Vietnamese"), để mô hình viết kết quả đúng ngôn ngữ. */
    suspend fun describe(config: CloudConfig, jpeg: ByteArray, languageName: String): CloudOutcome {
        val prompt = CloudPrompt.build(languageName, config.provider)
        return CloudCodec.toScene(exchange(config, jpeg, prompt, json = true, op = "describe"))
    }

    /**
     * Dịch MỘT đoạn chữ: [prompt] do [com.example.vnscreenreader.vision.TranslationPrompt.build] dựng. Chỉ gửi chữ, KHÔNG ảnh. Gemini có đường lùi như [exchange].
     * Nhật ký chỉ ghi nhà cung cấp, cách gọi Gemini, độ dài, thời gian, kết quả: KHÔNG ghi nội dung chữ.
     */
    suspend fun translate(config: CloudConfig, prompt: String): TextOutcome {
        val started = System.nanoTime()
        var api = if (config.provider == CloudProvider.GEMINI) GeminiApi.INTERACTIONS else GeminiApi.GENERATE_CONTENT
        var result = onceText(config, prompt, api)
        val failed = result as? TextOutcome.Failure
        if (config.provider == CloudProvider.GEMINI && api == GeminiApi.INTERACTIONS && failed != null && CloudCodec.shouldFallBack(failed.kind)) {
            Diag.log("CLOUD", LogLevel.WARN) { "op=translate provider=${config.provider.id} api=${api.logName} result=${failed.kind.name.lowercase()} fallback=yes" }
            api = GeminiApi.GENERATE_CONTENT
            result = onceText(config, prompt, api)
        }
        val ms = (System.nanoTime() - started) / 1_000_000
        val via = if (config.provider == CloudProvider.GEMINI) api.logName else "-"
        Diag.log("CLOUD", levelFor(result is TextOutcome.Failure)) { "op=translate provider=${config.provider.id} chars=${prompt.length} ms=$ms api=$via result=${resultName(result)}" }
        return result
    }

    private suspend fun onceText(config: CloudConfig, prompt: String, api: GeminiApi): TextOutcome {
        val spec = CloudCodec.buildTextRequest(config, prompt, api) ?: return TextOutcome.Failure(CloudFailure.NOT_READY)
        val raw = fetch(config.provider, spec, CloudPolicy.TRANSLATE_CONNECT_TIMEOUT_MS, CloudPolicy.TRANSLATE_READ_TIMEOUT_MS)
        val transport = raw.failure
        return if (transport != null) TextOutcome.Failure(transport) else CloudCodec.extractText(config.provider, raw.status, raw.body)
    }

    /** Hỏi thêm MỘT câu về ảnh đã gửi: gửi lại ảnh kèm câu hỏi ([question] đã qua `QuestionRules.sanitize`), nhận câu trả lời văn xuôi. */
    suspend fun ask(config: CloudConfig, jpeg: ByteArray, question: String, languageName: String): AnswerOutcome {
        val prompt = CloudPrompt.buildQuestion(languageName, question)
        return CloudCodec.toAnswer(exchange(config, jpeg, prompt, json = false, op = "ask"))
    }

    /**
     * Tải danh sách mô hình của [provider] bằng khóa của người dùng (không gửi ảnh nào). Theo các trang tới tối đa [ModelCatalog.MAX_PAGES];
     * lỗi ở trang sau chỉ cắt danh sách chứ không bỏ những gì đã có.
     */
    suspend fun listModels(provider: CloudProvider, apiKey: String): ModelListOutcome {
        val started = System.nanoTime()
        val pages = ArrayList<ModelPage>()
        var cursor: String? = null
        var failure: CloudFailure? = null
        for (i in 0 until ModelCatalog.MAX_PAGES) {
            val spec = ModelCatalog.listRequest(provider, apiKey, cursor)
            if (spec == null) {
                if (pages.isEmpty()) failure = CloudFailure.NOT_READY
                break
            }
            val raw = fetch(provider, spec)
            val transport = raw.failure
            val parsed = if (transport != null) ModelPageResult.Failure(transport) else ModelCatalog.parsePage(provider, raw.status, raw.body)
            when (parsed) {
                is ModelPageResult.Failure -> {
                    if (pages.isEmpty()) failure = parsed.kind
                    break
                }
                is ModelPageResult.Ok -> {
                    pages += parsed.page
                    val next = parsed.page.next
                    if (next == null || next == cursor) break
                    cursor = next
                }
            }
        }
        val models = if (failure == null) ModelCatalog.assemble(provider, pages) else emptyList()
        val outcome: ModelListOutcome = when {
            failure != null -> ModelListOutcome.Failure(failure)
            models.isEmpty() -> ModelListOutcome.Failure(CloudFailure.EMPTY)
            else -> ModelListOutcome.Success(models)
        }
        val ms = (System.nanoTime() - started) / 1_000_000
        Diag.log("CLOUD", levelFor(outcome is ModelListOutcome.Failure)) { "op=models provider=${provider.id} pages=${pages.size} ms=$ms result=${resultName(outcome)}" }
        return outcome
    }

    /** Yêu cầu mạng thất bại là cảnh báo (nằm trong bản rút gọn của nhật ký); thành công chỉ là thông tin. */
    private fun levelFor(failed: Boolean): LogLevel = if (failed) LogLevel.WARN else LogLevel.INFO

    private fun resultName(outcome: ModelListOutcome): String = when (outcome) {
        is ModelListOutcome.Success -> "ok"
        is ModelListOutcome.Failure -> outcome.kind.name.lowercase()
    }

    private fun resultName(outcome: TextOutcome): String = when (outcome) {
        is TextOutcome.Text -> "ok"
        is TextOutcome.Failure -> outcome.kind.name.lowercase()
    }

    /** Một lượt gửi ảnh + lời nhắc, có đường lùi cho Gemini. Trả chữ của mô hình hoặc lý do thất bại. */
    private suspend fun exchange(config: CloudConfig, jpeg: ByteArray, prompt: String, json: Boolean, op: String): TextOutcome {
        val imageBase64 = Base64.getEncoder().encodeToString(jpeg)
        val started = System.nanoTime()
        val first = if (config.provider == CloudProvider.GEMINI) GeminiApi.INTERACTIONS else GeminiApi.GENERATE_CONTENT
        var api = first
        var result = once(config, imageBase64, prompt, json, api)
        val failed = result as? TextOutcome.Failure
        if (config.provider == CloudProvider.GEMINI && api == GeminiApi.INTERACTIONS && failed != null && CloudCodec.shouldFallBack(failed.kind)) {
            Diag.log("CLOUD", LogLevel.WARN) { "op=$op provider=${config.provider.id} api=${api.logName} result=${failed.kind.name.lowercase()} fallback=yes" }
            api = GeminiApi.GENERATE_CONTENT
            result = once(config, imageBase64, prompt, json, api)
        }
        val ms = (System.nanoTime() - started) / 1_000_000
        val via = if (config.provider == CloudProvider.GEMINI) api.logName else "-"
        Diag.log("CLOUD", levelFor(result is TextOutcome.Failure)) { "op=$op provider=${config.provider.id} imageBytes=${jpeg.size} ms=$ms api=$via result=${resultName(result)}" }
        return result
    }

    private suspend fun once(config: CloudConfig, imageBase64: String, prompt: String, json: Boolean, api: GeminiApi): TextOutcome {
        val spec = CloudCodec.buildRequest(config, imageBase64, prompt, api, json) ?: return TextOutcome.Failure(CloudFailure.NOT_READY)
        val raw = fetch(config.provider, spec)
        val transport = raw.failure
        return if (transport != null) TextOutcome.Failure(transport) else CloudCodec.extractText(config.provider, raw.status, raw.body)
    }

    /** Kết quả thô của một lần gọi: hoặc có mã trạng thái (kèm thân nếu đọc được), hoặc có [failure] do đường truyền. */
    private class Raw(val status: Int, val body: String?, val failure: CloudFailure?)

    private suspend fun fetch(
        provider: CloudProvider,
        spec: HttpRequestSpec,
        connectMs: Int = CloudPolicy.CONNECT_TIMEOUT_MS,
        readMs: Int = CloudPolicy.READ_TIMEOUT_MS,
    ): Raw {
        val url = try {
            URL(spec.url)
        } catch (e: java.net.MalformedURLException) {
            return Raw(0, null, CloudFailure.NOT_READY)
        }
        if (url.protocol != "https" || url.host != provider.host) return Raw(0, null, CloudFailure.NOT_READY)
        val connection = url.openConnection() as? HttpURLConnection ?: return Raw(0, null, CloudFailure.NOT_READY)
        return coroutineScope {
            val work = async(Dispatchers.IO) { execute(connection, spec, connectMs, readMs) }
            try {
                work.await()
            } catch (e: CancellationException) {
                // Việc chặn trong socket không tự dừng khi coroutine bị hủy: ngắt kết nối để nó thoát ngay.
                connection.disconnect()
                throw e
            }
        }
    }

    /** Chặn luồng: chỉ gọi trên Dispatchers.IO. */
    private fun execute(connection: HttpURLConnection, spec: HttpRequestSpec, connectMs: Int, readMs: Int): Raw {
        return try {
            connection.requestMethod = spec.method
            connection.connectTimeout = connectMs
            connection.readTimeout = readMs
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            spec.headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
            if (spec.method == "POST") {
                connection.doOutput = true
                val bytes = spec.body.toByteArray(Charsets.UTF_8)
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.outputStream.use { it.write(bytes) }
            }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            Raw(status, stream?.use { readCapped(it, CloudPolicy.MAX_RESPONSE_BYTES) }, null)
        } catch (e: SocketTimeoutException) {
            Raw(0, null, CloudFailure.TIMEOUT)
        } catch (e: UnknownHostException) {
            Raw(0, null, CloudFailure.OFFLINE)
        } catch (e: ConnectException) {
            Raw(0, null, CloudFailure.OFFLINE)
        } catch (e: NoRouteToHostException) {
            Raw(0, null, CloudFailure.OFFLINE)
        } catch (e: IOException) {
            // Gồm cả lỗi chứng chỉ TLS (cổng mạng chặn, máy chủ lạ) và kết nối bị ngắt: chỉ ghi tên lớp lỗi, không ghi thông điệp.
            Diag.log("CLOUD", LogLevel.WARN) { "io failure: ${e.javaClass.simpleName}" }
            Raw(0, null, CloudFailure.OFFLINE)
        } finally {
            connection.disconnect()
        }
    }

    /** Đọc tối đa [max] byte; vượt mức thì trả null (bỏ cả phản hồi, không cố phân tích một phần). */
    private fun readCapped(input: InputStream, max: Int): String? {
        val out = ByteArrayOutputStream(minOf(max, 16 * 1024))
        val buffer = ByteArray(8 * 1024)
        var total = 0
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            total += n
            if (total > max) return null
            out.write(buffer, 0, n)
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }
}

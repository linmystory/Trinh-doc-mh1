package com.example.vnscreenreader.camera

import com.example.vnscreenreader.core.EngineKind
import com.example.vnscreenreader.core.EngineResult
import com.example.vnscreenreader.core.TranslationEngine
import com.example.vnscreenreader.core.UnavailableReason
import com.example.vnscreenreader.vision.CloudFailure
import com.example.vnscreenreader.vision.CloudPolicy
import com.example.vnscreenreader.vision.TextOutcome
import com.example.vnscreenreader.vision.TranslationPrompt
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/**
 * Engine dịch bằng AI đám mây (khóa API của chính người dùng). Chặn luồng gọi: chỉ chạy ở luồng nền của `TranslationCoordinator`.
 *
 * Lớp chặn cuối: dù bộ điều phối đã kiểm cài đặt, engine này KIỂM LẠI đồng ý ngay trước khi ra mạng, nên một đường gọi nào quên kiểm cũng không gửi được chữ đi.
 */
class CloudTranslationEngine(
    private val store: CloudSettingsStore,
    private val client: CloudClient = CloudClient(),
    private val timeoutMs: Long = CloudPolicy.TRANSLATE_TOTAL_TIMEOUT_MS,
) : TranslationEngine {
    override val kind: EngineKind = EngineKind.CLOUD

    override fun translate(text: String, source: String?, target: String): EngineResult {
        if (!CloudPolicy.translationReady(store.state(), store.translationAllowed(store.provider))) {
            return EngineResult.Unavailable(UnavailableReason.NOT_ALLOWED)
        }
        val config = store.config() ?: return EngineResult.Unavailable(UnavailableReason.NOT_READY)
        val prompt = TranslationPrompt.build(text, source, target)
        val outcome = try {
            runBlocking { withTimeout(timeoutMs) { client.translate(config, prompt) } }
        } catch (e: TimeoutCancellationException) {
            return EngineResult.Failed("timeout")
        }
        return when (outcome) {
            is TextOutcome.Text -> TranslationPrompt.clean(outcome.value, text)?.let { EngineResult.Ok(it) } ?: EngineResult.Failed("bad_output")
            is TextOutcome.Failure -> when (outcome.kind) {
                CloudFailure.NOT_READY -> EngineResult.Unavailable(UnavailableReason.NOT_READY)
                CloudFailure.OFFLINE -> EngineResult.Unavailable(UnavailableReason.OFFLINE)
                else -> EngineResult.Failed(outcome.kind.name.lowercase())
            }
        }
    }
}

package com.example.vnscreenreader.ai.mlkit

import android.annotation.SuppressLint
import com.example.vnscreenreader.core.Diag
import com.example.vnscreenreader.core.LogLevel
import com.example.vnscreenreader.core.EngineKind
import com.example.vnscreenreader.core.EngineResult
import com.example.vnscreenreader.core.LanguageDetector
import com.example.vnscreenreader.core.ModelEvent
import com.example.vnscreenreader.core.ModelEventListener
import com.example.vnscreenreader.core.MonotonicClock
import com.example.vnscreenreader.core.TranslationEngine
import com.example.vnscreenreader.core.TranslationLanguages
import com.example.vnscreenreader.core.TranslationModelException
import com.example.vnscreenreader.core.TranslationModels
import com.example.vnscreenreader.core.UnavailableReason
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/*
 * Dịch trên máy bằng ML Kit Translation (mô hình tải một lần khoảng 30 MB mỗi ngôn ngữ, sau đó chạy offline) và nhận diện ngôn ngữ bằng ML Kit
 * Language Identification (mô hình gói sẵn trong APK).
 *
 * CHƯA XÁC MINH với tài liệu chính thức (trang tài liệu ML Kit Translation chặn công cụ tra cứu của tôi): tên lớp/hàm dưới đây theo hiểu biết về thư viện
 * com.google.mlkit:translate và language-id; lần biên dịch đầu tiên trên CI sẽ cho biết có khớp không. Không dùng gì ngoài các hàm cơ bản: Translation.getClient,
 * downloadModelIfNeeded, translate, close, RemoteModelManager (getDownloadedModels/download/deleteDownloadedModel), LanguageIdentification.getClient/identifyLanguage.
 *
 * Quyền riêng tư: văn bản KHÔNG BAO GIỜ rời máy qua lớp này. Chỉ việc tải gói mô hình dùng mạng, và chỉ khi người dùng bật dịch (hoặc bấm tải gói).
 * Mọi dòng nhật ký chỉ chứa mã ngôn ngữ và tên lớp lỗi, không chứa văn bản.
 */

/**
 * Engine dịch trên máy. Mọi lời gọi [translate] CHẶN luồng gọi (chỉ [com.example.vnscreenreader.core.TranslationCoordinator] gọi, ở luồng nền riêng).
 *
 * - Mỗi cặp ngôn ngữ có một [Translator]; giữ tối đa [MAX_TRANSLATORS] bộ (mỗi bộ giữ mô hình trong RAM), bộ ít dùng nhất bị đóng, nhưng không bao giờ đóng khi
 *   luồng khác đang dịch dở (đếm tham chiếu).
 * - Gói ngôn ngữ chưa có thì tải ngầm: chờ nhanh [QUICK_DOWNLOAD_WAIT_MS] (gói đã có thì xong ngay); tải thật thì trả "đang tải" để không chặn người dùng, và báo
 *   [events] khi xong/lỗi. Mỗi cặp chỉ có MỘT lần tải đang chạy; kẹt quá [DOWNLOAD_STUCK_MS] (thiết bị đang chờ Wi-Fi...) thì cho thử lại.
 */
class MlKitTranslationEngine(
    /** Cho phép tải gói bằng dữ liệu di động (mặc định chỉ Wi-Fi). Đọc ở mỗi lần tải nên đổi cài đặt có hiệu lực ngay. */
    private val allowCellular: () -> Boolean,
    private val clock: () -> Long = MonotonicClock.nowMs,
) : TranslationEngine {

    override val kind: EngineKind = EngineKind.ON_DEVICE

    /** Nơi nhận thông báo gói ngôn ngữ (đặt sau khi tạo vì bộ điều khiển cần chính engine này khi khởi tạo). Gọi ở luồng bất kỳ. */
    @Volatile
    var events: ModelEventListener? = null

    private class Entry(val translator: Translator) {
        var refs = 0
        var retired = false
    }

    private sealed interface PairState {
        data class Downloading(val sinceMs: Long) : PairState
        data class Failed(val atMs: Long) : PairState
        data object Ready : PairState
    }

    private val lock = Any()
    private val entries = LinkedHashMap<String, Entry>(4, 0.75f, true) // theo thứ tự truy cập: phần tử đầu là ít dùng nhất
    private val states = HashMap<String, PairState>()
    private var closed = false

    override fun translate(text: String, source: String?, target: String): EngineResult {
        // Engine trên máy không tự nhận diện được nguồn: bộ điều phối đã thử nhận diện, tới đây mà vẫn null thì chỉ đám mây mới dịch được.
        if (source == null) return EngineResult.Unavailable(UnavailableReason.NOT_READY)
        if (!TranslationLanguages.isSupported(source) || !TranslationLanguages.isSupported(target)) {
            return EngineResult.Unavailable(UnavailableReason.UNSUPPORTED_PAIR)
        }
        if (source == target) return EngineResult.Ok(text)
        val key = "$source>$target"
        val languages = languagesOf(source, target)
        val entry = acquire(key, source, target) ?: return EngineResult.Failed("closed")
        try {
            return ensureModel(key, entry.translator, languages) ?: runTranslate(key, entry.translator, text)
        } finally {
            release(entry)
        }
    }

    /**
     * null = gói đã sẵn sàng, được phép dịch ngay. Khác null = kết quả để trả thẳng (đang tải / lỗi).
     */
    private fun ensureModel(key: String, translator: Translator, languages: List<String>): EngineResult? {
        val now = clock()
        synchronized(lock) {
            when (val state = states[key]) {
                PairState.Ready -> return null
                is PairState.Downloading -> {
                    if (now - state.sinceMs < DOWNLOAD_STUCK_MS) return EngineResult.Unavailable(UnavailableReason.MODEL_DOWNLOADING, languages)
                    states.remove(key) // kẹt quá lâu: thử lại ở dưới
                }
                is PairState.Failed -> {
                    if (now - state.atMs < RETRY_AFTER_FAILURE_MS) return EngineResult.Unavailable(UnavailableReason.MODEL_MISSING, languages)
                    states.remove(key)
                }
                null -> Unit
            }
            states[key] = PairState.Downloading(now)
        }
        val task = try {
            translator.downloadModelIfNeeded(conditions())
        } catch (e: RuntimeException) {
            markFailed(key, e)
            return EngineResult.Failed("download-start:" + e.javaClass.simpleName)
        }
        try {
            Tasks.await(task, QUICK_DOWNLOAD_WAIT_MS, TimeUnit.MILLISECONDS)
            synchronized(lock) { states[key] = PairState.Ready }
            return null
        } catch (e: TimeoutException) {
            // Đang tải thật (vài chục MB): không chặn người dùng. Việc tải vẫn tiếp tục; xong thì báo và lần dịch sau chạy được.
            task.addOnSuccessListener { onDownloadFinished(key, languages, null) }
            task.addOnFailureListener { error -> onDownloadFinished(key, languages, error) }
            Diag.log("TRANSLATE") { "model download started pair=$key" }
            events?.onModelEvent(ModelEvent.Downloading(languages))
            return EngineResult.Unavailable(UnavailableReason.MODEL_DOWNLOADING, languages)
        } catch (e: ExecutionException) {
            markFailed(key, e.cause ?: e)
            events?.onModelEvent(ModelEvent.Failed(languages))
            return EngineResult.Unavailable(UnavailableReason.MODEL_MISSING, languages)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            synchronized(lock) { states.remove(key) }
            return EngineResult.Failed("interrupted")
        } catch (e: CancellationException) {
            synchronized(lock) { states.remove(key) }
            return EngineResult.Failed("canceled")
        }
    }

    private fun onDownloadFinished(key: String, languages: List<String>, error: Throwable?) {
        if (error == null) {
            synchronized(lock) { states[key] = PairState.Ready }
            Diag.log("TRANSLATE") { "model ready pair=$key" }
            events?.onModelEvent(ModelEvent.Ready(languages))
        } else {
            markFailed(key, error)
            events?.onModelEvent(ModelEvent.Failed(languages))
        }
    }

    private fun markFailed(key: String, error: Throwable) {
        synchronized(lock) { states[key] = PairState.Failed(clock()) }
        Diag.log("TRANSLATE", LogLevel.WARN) { "model failed pair=$key error=${error.javaClass.simpleName}" }
    }

    private fun runTranslate(key: String, translator: Translator, text: String): EngineResult {
        try {
            val out: String? = Tasks.await(translator.translate(text), TRANSLATE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            return if (out.isNullOrBlank()) EngineResult.Failed("empty") else EngineResult.Ok(out)
        } catch (e: TimeoutException) {
            return EngineResult.Failed("timeout")
        } catch (e: ExecutionException) {
            // Gói có thể vừa bị xóa trong màn hình cài đặt: bỏ trạng thái "sẵn sàng" để lần sau kiểm tra lại (tải lại nếu thiếu).
            synchronized(lock) { states.remove(key) }
            Diag.log("TRANSLATE", LogLevel.WARN) { "translate failed pair=$key error=${e.cause?.javaClass?.simpleName}" }
            return EngineResult.Failed("task:" + (e.cause?.javaClass?.simpleName ?: "?"))
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            return EngineResult.Failed("interrupted")
        } catch (e: CancellationException) {
            return EngineResult.Failed("canceled")
        }
    }

    private fun acquire(key: String, source: String, target: String): Entry? {
        synchronized(lock) {
            if (closed) return null
            val existing = entries[key]
            if (existing != null) {
                existing.refs++
                return existing
            }
            val entry = Entry(createTranslator(source, target))
            entry.refs = 1
            entries[key] = entry
            while (entries.size > MAX_TRANSLATORS) {
                val eldestKey = entries.keys.first()
                val eldest = entries.remove(eldestKey) ?: break
                retire(eldest)
            }
            return entry
        }
    }

    private fun release(entry: Entry) {
        synchronized(lock) {
            entry.refs--
            if (entry.retired && entry.refs <= 0) closeQuietly(entry.translator)
        }
    }

    /** Gọi khi giữ [lock]. Bộ đang được dùng thì đánh dấu, [release] sẽ đóng khi người dùng cuối xong. */
    private fun retire(entry: Entry) {
        if (entry.refs <= 0) closeQuietly(entry.translator) else entry.retired = true
    }

    override fun close() {
        synchronized(lock) {
            closed = true
            entries.values.forEach { retire(it) }
            entries.clear()
        }
    }

    private fun closeQuietly(translator: Translator) {
        try {
            translator.close()
        } catch (e: RuntimeException) {
            Diag.log("TRANSLATE") { "close failed error=${e.javaClass.simpleName}" }
        }
    }

    @SuppressLint("WrongConstant") // mã ngôn ngữ đã kiểm tra bằng TranslationLanguages (cùng danh sách 59 ngôn ngữ của ML Kit)
    private fun createTranslator(source: String, target: String): Translator = Translation.getClient(
        TranslatorOptions.Builder().setSourceLanguage(source).setTargetLanguage(target).build(),
    )

    private fun conditions(): DownloadConditions {
        val builder = DownloadConditions.Builder()
        if (!allowCellular()) builder.requireWifi()
        return builder.build()
    }

    /** Các gói cần cho một cặp: nguồn, đích và tiếng Anh (cầu nối của ML Kit khi cặp không có tiếng Anh). */
    private fun languagesOf(source: String, target: String): List<String> =
        listOf(source, target, TranslationLanguages.ENGLISH).distinct()

    companion object {
        /** Mỗi [Translator] giữ mô hình trong RAM: chỉ giữ vài bộ gần dùng nhất. */
        const val MAX_TRANSLATORS = 2

        /** Chờ nhanh xem gói đã có chưa; gói có sẵn thì xong trong vài chục mili giây. */
        const val QUICK_DOWNLOAD_WAIT_MS = 700L

        const val TRANSLATE_TIMEOUT_MS = 8_000L

        /** Một lần tải kẹt lâu hơn mức này (đang chờ Wi-Fi...) thì cho phép bắt đầu lại. */
        const val DOWNLOAD_STUCK_MS = 3 * 60_000L

        /** Sau một lần tải lỗi, chờ chừng này mới thử lại (tránh thử liên tục mỗi lần chuyển tiêu điểm). */
        const val RETRY_AFTER_FAILURE_MS = 30_000L
    }
}

/** Nhận diện ngôn ngữ bằng mô hình ML Kit gói sẵn (không dùng mạng). Chặn luồng gọi một chút (mô hình nhỏ). */
class MlKitLanguageDetector : LanguageDetector {
    private val clientLazy = lazy { LanguageIdentification.getClient() }

    override fun detect(text: String): String? {
        val sample = text.take(SAMPLE_CHARS)
        return try {
            TranslationLanguages.fromDetected(Tasks.await(clientLazy.value.identifyLanguage(sample), TIMEOUT_MS, TimeUnit.MILLISECONDS))
        } catch (e: TimeoutException) {
            null
        } catch (e: ExecutionException) {
            Diag.log("TRANSLATE") { "language-id failed error=${e.cause?.javaClass?.simpleName}" }
            null
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            null
        } catch (e: CancellationException) {
            null
        }
    }

    fun close() {
        if (clientLazy.isInitialized()) {
            try {
                clientLazy.value.close()
            } catch (e: RuntimeException) {
                Diag.log("TRANSLATE") { "language-id close failed error=${e.javaClass.simpleName}" }
            }
        }
    }

    private companion object {
        /** Đủ để nhận diện; chữ dài hơn không làm chính xác hơn mà chậm hơn. */
        const val SAMPLE_CHARS = 300
        const val TIMEOUT_MS = 2_000L
    }
}

/** Quản lý gói ngôn ngữ cho màn hình cài đặt: liệt kê, tải, xóa. Mọi hàm CHẶN luồng gọi: gọi từ luồng nền. */
class MlKitTranslationModels : TranslationModels {
    private val manager: RemoteModelManager get() = RemoteModelManager.getInstance()

    override fun downloaded(): Result<Set<String>> = attempt {
        val models = Tasks.await(manager.getDownloadedModels(TranslateRemoteModel::class.java), QUERY_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        models.mapTo(HashSet()) { it.language }
    }

    override fun download(languages: List<String>, cellular: Boolean): Result<Unit> {
        val builder = DownloadConditions.Builder()
        if (!cellular) builder.requireWifi()
        val conditions = builder.build()
        val failed = ArrayList<String>()
        var cause: Throwable? = null
        for (language in languages.distinct()) {
            if (!TranslationLanguages.isSupported(language)) continue
            try {
                Tasks.await(manager.download(remoteModel(language), conditions), DOWNLOAD_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                failed += language
                cause = cause ?: e
                break
            } catch (e: Exception) {
                // Hết giờ, bị hủy, không có mạng/Wi-Fi...: ghi nhận gói lỗi rồi tải tiếp các gói còn lại.
                failed += language
                cause = cause ?: (e.cause ?: e)
                Diag.log("TRANSLATE", LogLevel.WARN) { "model download failed lang=$language error=${(e.cause ?: e).javaClass.simpleName}" }
            }
        }
        return if (failed.isEmpty()) Result.success(Unit) else Result.failure(TranslationModelException(failed, cause))
    }

    override fun delete(language: String): Result<Unit> = attempt {
        if (!TranslationLanguages.isSupported(language)) throw IllegalArgumentException("unsupported language")
        Tasks.await(manager.deleteDownloadedModel(remoteModel(language)), QUERY_TIMEOUT_MS, TimeUnit.MILLISECONDS)
    }

    @SuppressLint("WrongConstant") // mã ngôn ngữ đã kiểm tra bằng TranslationLanguages
    private fun remoteModel(language: String): TranslateRemoteModel = TranslateRemoteModel.Builder(language).build()

    /** Như runCatching nhưng giữ cờ ngắt luồng khi bị ngắt (runCatching nuốt mất InterruptedException). */
    private inline fun <T> attempt(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        Result.failure(e)
    } catch (e: Exception) {
        Result.failure(e.cause ?: e)
    }

    private companion object {
        const val QUERY_TIMEOUT_MS = 10_000L

        /** Một gói khoảng 30 MB; mạng chậm vẫn đủ lâu, nhưng không treo vô hạn. */
        const val DOWNLOAD_TIMEOUT_MS = 10 * 60_000L
    }
}

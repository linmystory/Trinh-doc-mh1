package com.example.vnscreenreader.service

import com.example.vnscreenreader.camera.CloudSettingsStore
import com.example.vnscreenreader.camera.CloudTranslationEngine
import com.example.vnscreenreader.core.EngineKind
import com.example.vnscreenreader.core.FocusTranslator
import com.example.vnscreenreader.core.LanguageDetector
import com.example.vnscreenreader.core.ModelEvent
import com.example.vnscreenreader.core.ModelEventListener
import com.example.vnscreenreader.core.MonotonicClock
import com.example.vnscreenreader.core.S
import com.example.vnscreenreader.core.ScreenPart
import com.example.vnscreenreader.core.ScreenTranslation
import com.example.vnscreenreader.core.ScreenTranslationOutcome
import com.example.vnscreenreader.core.SettingsRepository
import com.example.vnscreenreader.core.TranslationConfig
import com.example.vnscreenreader.core.TranslationCoordinator
import com.example.vnscreenreader.core.TranslationEngine
import com.example.vnscreenreader.core.TranslationEngineMode
import com.example.vnscreenreader.core.TranslationLanguages
import com.example.vnscreenreader.core.TranslationMessages
import com.example.vnscreenreader.core.TranslationReadMode
import com.example.vnscreenreader.core.TranslationResult
import com.example.vnscreenreader.core.TranslationTicket
import com.example.vnscreenreader.core.UnavailableReason
import com.example.vnscreenreader.core.t
import com.example.vnscreenreader.vision.CloudPolicy
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Dịch tự động của phiên đọc: gom cài đặt, hai engine (ML Kit trên máy, AI đám mây) và bộ điều phối; làm cầu cho [FocusNavigator] ([FocusTranslator]) và cho
 * các lệnh dịch thủ công của [ActionDispatcher].
 *
 * Quyền riêng tư: mặc định chỉ dịch trên máy. Chữ chỉ ra khỏi máy khi người dùng CHỌN chế độ có đám mây VÀ đã đồng ý riêng cho nhà cung cấp hiện tại
 * ([CloudSettingsStore.translationAllowed]); chữ trong ô nhập thì không bao giờ được gửi đi (xem `allowCloud`).
 *
 * Luồng: mọi hàm công khai gọi trên luồng xử lý của phiên và không chặn; việc nặng chạy ở luồng nền của [TranslationCoordinator], kết quả quay về qua [post].
 */
internal class TranslationController(
    private val settings: SettingsRepository,
    private val cloud: CloudSettingsStore,
    private val onDeviceEngine: TranslationEngine,
    detector: LanguageDetector,
    /** Chạy một việc trên luồng xử lý của phiên (kết quả dịch đến từ luồng nền). */
    private val post: (() -> Unit) -> Unit,
    /** Nói một câu (không chặn). */
    private val speak: (text: String, interrupt: Boolean) -> Unit,
    private val locale: () -> Locale = { Locale.getDefault() },
    cloudEngine: TranslationEngine = CloudTranslationEngine(cloud),
    private val clock: () -> Long = MonotonicClock.nowMs,
) : FocusTranslator, ModelEventListener {

    private val coordinator = TranslationCoordinator(
        engines = mapOf(EngineKind.ON_DEVICE to onDeviceEngine, EngineKind.CLOUD to cloudEngine),
        detector = detector,
    )

    /** Tăng mỗi lần hủy: việc nào bắt đầu ở thế hệ cũ thì kết quả bị bỏ. */
    private val generation = AtomicInteger()
    private val pending: MutableSet<TranslationTicket> = Collections.newSetFromMap(ConcurrentHashMap())

    /** Lần cuối đã nói từng loại lý do "chưa dịch được" / từng sự kiện gói ngôn ngữ, để không lặp lại mỗi lần chuyển tiêu điểm. */
    private val lastSpoken = HashMap<String, Long>()

    /** Một luồng nền cho các hẹn giờ ngắn ("Đang dịch"); việc hẹn giờ chỉ đẩy một việc về luồng xử lý nên không bao giờ chạy lâu. */
    private val timer = ScheduledThreadPoolExecutor(1) { runnable ->
        Thread(runnable, "vn-translate-timer").also { it.isDaemon = true }
    }.apply { removeOnCancelPolicy = true }

    override val active: Boolean get() = settings.translationEnabled

    override val readMode: TranslationReadMode get() = settings.translationReadMode

    /** Người dùng bật "sao chép bản dịch vào bộ nhớ tạm" cho lệnh dịch thủ công. */
    val copyTranslations: Boolean get() = settings.translationCopy

    override val waitMs: Long get() = if (chain().firstOrNull() == EngineKind.CLOUD) CLOUD_WAIT_MS else DEVICE_WAIT_MS

    private fun cloudAllowed(mode: TranslationEngineMode): Boolean =
        mode != TranslationEngineMode.ON_DEVICE_ONLY && CloudPolicy.translationReady(cloud.state(), cloud.translationAllowed(cloud.provider))

    private fun chain(): List<EngineKind> {
        val mode = settings.translationEngine
        return mode.chain(cloudAllowed(mode))
    }

    /** Ảnh chụp cài đặt tại thời điểm gọi: đổi cài đặt có hiệu lực ngay ở lần dịch kế tiếp. */
    fun config(): TranslationConfig {
        val mode = settings.translationEngine
        return TranslationConfig(settings.translationSource, settings.translationTarget, mode, cloudAllowed(mode))
    }

    /** Có engine nào được phép dùng theo cài đặt hiện tại không (chế độ chỉ-đám-mây mà chưa đồng ý thì không). */
    fun hasUsableEngine(): Boolean = chain().isNotEmpty()

    /** Bật/tắt dịch tự động; trả trạng thái mới. */
    fun toggle(): Boolean {
        val next = !settings.translationEnabled
        settings.translationEnabled = next
        synchronized(lastSpoken) { lastSpoken.clear() }
        if (next) coordinator.resetFailures()
        return next
    }

    /** Cài đặt/khóa/gói ngôn ngữ vừa đổi: các lỗi cũ không còn đúng, cho engine thử lại ngay. */
    fun onSettingsChanged() {
        coordinator.resetFailures()
    }

    fun languageNames(tags: List<String>): String = tags.joinToString(", ") { TranslationLanguages.displayName(it, locale()) }

    // ---- FocusTranslator: dịch nhãn khi chuyển tiêu điểm ----

    override fun request(label: String): TranslationTicket = coordinator.submit(label, config())

    override fun reportUnavailable(result: TranslationResult.Unavailable) {
        val text = when (result.reason) {
            // Đã có lời báo riêng từ sự kiện gói ngôn ngữ; cặp ngôn ngữ ngoài danh sách thì không có gì để nói.
            UnavailableReason.MODEL_DOWNLOADING, UnavailableReason.UNSUPPORTED_PAIR -> return
            UnavailableReason.OFFLINE -> t(S.CLOUD_ERR_OFFLINE)
            UnavailableReason.RATE_LIMITED -> t(S.CLOUD_ERR_LIMIT)
            UnavailableReason.NOT_ALLOWED, UnavailableReason.NOT_READY, UnavailableReason.MODEL_MISSING -> t(S.MSG_TR_NEED_SETUP)
        }
        if (shouldSpeak("unavailable:${result.reason}", REPEAT_SPACING_MS)) speak(text, false)
    }

    override fun schedule(delayMs: Long, task: () -> Unit): () -> Unit {
        val future = try {
            timer.schedule(Runnable { task() }, delayMs.coerceAtLeast(0L), TimeUnit.MILLISECONDS)
        } catch (e: java.util.concurrent.RejectedExecutionException) {
            return {} // đã đóng phiên: không còn ai nghe
        }
        return { future.cancel(false) }
    }

    override fun cancelPending() {
        generation.incrementAndGet()
        for (ticket in pending.toList()) ticket.cancel()
        pending.clear()
    }

    // ---- Lệnh dịch thủ công ----

    /**
     * Dịch một đoạn chữ theo lệnh của người dùng (bỏ qua công tắc "bật dịch tự động" nhưng theo ngôn ngữ/engine đã chọn). Đã có kết quả ngay (bộ nhớ đệm,
     * không cần dịch) thì [onResult] chạy ngay; chưa có thì gọi [onSlow] (để nói "Đang dịch") rồi [onResult] khi xong. [allowCloud] = false cho chữ trong ô nhập.
     */
    fun translateOnce(text: String, allowCloud: Boolean, onSlow: () -> Unit, onResult: (TranslationResult) -> Unit) {
        val myGeneration = generation.get()
        val ticket = coordinator.submit(text, config(), allowCloud)
        val ready = ticket.peek()
        if (ready != null) {
            onResult(ready)
            return
        }
        pending.add(ticket)
        onSlow()
        ticket.onDone { r ->
            pending.remove(ticket)
            post { if (generation.get() == myGeneration) onResult(r) }
        }
    }

    /**
     * Dịch cả màn hình: mỗi nhãn dịch được là một yêu cầu (dùng chung bộ nhớ đệm), tối đa [ScreenTranslation.MAX_PARTS] phần tử. Đã xong ngay thì [onOutcome]
     * chạy ngay; không thì [onSlow] rồi chờ ở luồng nền (có hạn chót) và [onOutcome] chạy trên luồng xử lý. Cử chỉ mới ([cancelPending]) hủy việc này.
     */
    fun translateScreen(parts: List<ScreenPart>, onSlow: () -> Unit, onOutcome: (ScreenTranslationOutcome) -> Unit) {
        val myGeneration = generation.get()
        val config = config()
        val tickets = parts.mapIndexed { i, part -> if (i < ScreenTranslation.MAX_PARTS) part.label?.let { coordinator.submit(it, config) } else null }
        if (ScreenTranslation.allDone(tickets)) {
            onOutcome(ScreenTranslation.collect(parts, tickets, 0L))
            return
        }
        val live = tickets.filterNotNull()
        pending.addAll(live)
        onSlow()
        val waitMs = if (config.mode.chain(config.cloudAllowed).firstOrNull() == EngineKind.CLOUD) SCREEN_CLOUD_WAIT_MS else SCREEN_DEVICE_WAIT_MS
        val worker = Thread({
            val outcome = ScreenTranslation.collect(parts, tickets, waitMs)
            pending.removeAll(live.toSet())
            post { if (generation.get() == myGeneration) onOutcome(outcome) }
        }, "vn-translate-screen")
        worker.isDaemon = true
        worker.start()
    }

    // ---- Sự kiện gói ngôn ngữ (từ engine trên máy, ở luồng nền) ----

    override fun onModelEvent(event: ModelEvent) {
        // "Đang tải" lặp lại mỗi lần chuyển tiêu điểm trong lúc tải: chỉ nói một lần mỗi cặp trong một khoảng. Xong/lỗi thì luôn báo.
        if (event is ModelEvent.Downloading && !shouldSpeak("model:${event.languages.sorted()}", REPEAT_SPACING_MS)) return
        if (event !is ModelEvent.Downloading) coordinator.resetFailures()
        post { speak(TranslationMessages.forModelEvent(event, ::languageNames), false) }
    }

    private fun shouldSpeak(key: String, spacingMs: Long): Boolean = synchronized(lastSpoken) {
        val now = clock()
        val last = lastSpoken[key]
        if (last != null && now - last < spacingMs) return false
        lastSpoken[key] = now
        true
    }

    /** Kết thúc phiên: hủy mọi việc, đóng bộ điều phối (xóa bộ nhớ đệm chứa nội dung màn hình). */
    fun release() {
        cancelPending()
        timer.shutdownNow()
        coordinator.close()
        onDeviceEngine.close()
    }

    companion object {
        /** Chờ bản dịch trên máy trước khi nói "Đang dịch": đủ cho bản dịch ngắn đã nạp mô hình, không làm chậm việc duyệt. */
        const val DEVICE_WAIT_MS = 500L

        /** Đám mây chậm hơn (mạng + mô hình ngôn ngữ lớn). */
        const val CLOUD_WAIT_MS = 1_500L

        const val SCREEN_DEVICE_WAIT_MS = 20_000L
        const val SCREEN_CLOUD_WAIT_MS = 45_000L

        /** Cùng một lời báo "chưa dịch được"/"đang tải gói" không nhắc lại trong khoảng này. */
        const val REPEAT_SPACING_MS = 5 * 60_000L
    }
}

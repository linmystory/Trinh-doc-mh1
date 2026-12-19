package com.example.vnscreenreader.core

import android.content.Context
import android.media.AudioAttributes
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import com.example.vnscreenreader.CrashLogger
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * MỘT công cụ đọc (một kết nối TextToSpeech). [SpeechEngine] ghép một hoặc hai [VoiceEngine] tùy chế độ.
 *
 * Bọc TextToSpeech: giọng tiếng Việt, luồng âm thanh dành cho hỗ trợ tiếp cận, ngắt lời tức thì
 * và hàng đợi thông minh. An toàn khi gọi từ nhiều luồng.
 *
 * KHÔNG BAO GIỜ chặn nơi gọi: mọi hàm của TextToSpeech (tạo, speak, stop, setLanguage...) là lời gọi binder đồng bộ, nên chúng chạy trên một luồng riêng
 * của từng kết nối ([TtsWorker]); `speak()`/`stop()` chỉ xếp việc rồi về ngay. Nhờ vậy engine treo không còn làm đứng luồng chính (cử chỉ gọi `stop()`) hay luồng
 * xử lý sự kiện (gọi `speak()`). Engine treo được phát hiện và nối lại tự động ([TtsHealthPolicy], [TtsStallDetector]) thay vì câm cho tới khi khởi động lại máy.
 *
 * Khác biệt so với bản cũ:
 * - Văn bản dài được chia nhỏ (TTS từ chối > 4000 ký tự, trước đây người dùng không nghe thấy gì).
 * - Khởi tạo thất bại (hay gặp ngay sau khi khởi động máy) được thử lại với backoff, không câm vĩnh viễn; khởi tạo treo (không bao giờ báo xong) cũng vậy.
 * - `onInit` được xử lý trên luồng TTS SAU khi constructor của TextToSpeech trả về: khi lỗi, TextToSpeech có thể gọi `onInit` đồng bộ ngay trong constructor
 *   lúc engine chưa được gán.
 * - Mọi chuyển trạng thái (ready/pending/closed) nằm dưới một khóa duy nhất → hết race condition giữa luồng chính, luồng TTS và luồng nền (speak).
 *   Không có lời gọi TextToSpeech nào được thực hiện khi đang giữ khóa này.
 */
class VoiceEngine(
    context: Context,
    initialRate: Float,
    initialPitch: Float,
    initialEnginePackage: String = "",
    /** Ngôn ngữ công cụ này đọc; mặc định là ngôn ngữ ứng dụng. Gọi lại mỗi lần áp ngôn ngữ nên đổi được lúc chạy. */
    private val localeProvider: () -> Locale = { context.applicationContext.resources.configuration.locales[0] },
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    // Nhịp canh sức khỏe có Handler riêng: các đường nối lại gọi mainHandler.removeCallbacksAndMessages(null) để bỏ lần thử đã hẹn giờ, việc đó không được làm mất nhịp canh.
    private val healthHandler = Handler(Looper.getMainLooper())
    private val healthTicking = AtomicBoolean(false)
    private val healthTick = Runnable { onHealthTick() }

    /**
     * Một kết nối: một TextToSpeech cùng luồng riêng của nó. Bị thay hoặc bỏ ([retire]) thì luồng dừng và mọi callback của nó bị bỏ qua.
     * [startedAt] theo [uptime].
     */
    private class Link(val gen: Int, val worker: TtsWorker, val startedAt: Long) {
        private val guard = Any()
        private var engine: TextToSpeech? = null
        private var retired = false

        /** Đã ghi nhật ký độ trễ của lần đọc đầu tiên chưa (mỗi kết nối một dòng). */
        val firstStartLogged = AtomicBoolean(false)

        /** Gắn engine vừa tạo xong. false nếu kết nối đã bị bỏ trong lúc tạo: nơi gọi phải tự đóng engine đó. */
        fun attach(created: TextToSpeech): Boolean = synchronized(guard) {
            if (retired) {
                false
            } else {
                engine = created
                true
            }
        }

        /** Engine của kết nối; null nếu chưa tạo xong hoặc đã bỏ. */
        fun engine(): TextToSpeech? = synchronized(guard) { engine }

        /** Bỏ kết nối: dừng luồng riêng, trả engine cần đóng (null nếu chưa tạo xong hoặc đã bỏ từ trước). */
        fun retire(): TextToSpeech? {
            val toClose = synchronized(guard) {
                if (retired) return null
                retired = true
                engine.also { engine = null }
            }
            worker.abandon()
            return toClose
        }
    }

    /** Một đoạn của câu (lời đọc hoặc khoảng lặng) kèm mã đoạn đã đăng ký với [pending]. */
    private class Queued(val part: SpeechPart, val id: String)

    /** Kết quả `setLanguage` để báo ra ngoài trên luồng chính. */
    private class VoiceStatus(val missing: Boolean, val locale: Locale)

    /** Câu mới nhất chưa đọc xong: nếu engine treo/chết, nó được đọc lại bằng engine mới (nếu không người dùng mất đúng câu họ cần nghe). */
    private class Inflight(val messageId: String, val text: String, val onFinished: (() -> Unit)?)

    // Các trường dưới đây chỉ được đọc/ghi khi giữ [lock].
    private val lock = Any()
    private var link: Link? = null
    private var ready = false
    private var closed = false
    private var generation = 0 // tăng mỗi lần tạo kết nối mới (đánh số trong nhật ký)
    private var failures = 0
    private var rate = initialRate
    private var pitch = initialPitch
    private var pendingText: String? = null
    private var pendingFinished: (() -> Unit)? = null
    private var enginePackage = initialEnginePackage // engine ĐANG dùng (có thể là mặc định do tự rơi về)
    private var requestedPackage = initialEnginePackage // engine người dùng CHỌN; đổi cài đặt mới đổi cái này
    private var announceFallback = false

    // Đang đọc bằng engine tạm vì máy chưa mở khóa và engine đã chọn chưa gắn được ([TtsUnlockPolicy]); [onUserUnlocked] nối lại engine đã chọn.
    private var standIn = false

    /** Câu gần nhất ở dạng GỐC (chưa lập kế hoạch) để "đọc lại" lập lại đúng các khoảng lặng. */
    @Volatile private var lastText: String? = null

    @Volatile private var inflight: Inflight? = null

    /** Lần cuối ghi nhật ký "phục hồi bị từ chối" (theo [uptime]): chỉ ghi thưa để không tràn nhật ký khi engine hỏng lâu. */
    @Volatile private var lastDeniedLogAt = Long.MIN_VALUE

    /**
     * Lập kế hoạch đọc từ chữ gốc: đổi emoji thành tên và xen khoảng lặng giữa các mục. Đặt một lần khi khởi tạo
     * phiên; mặc định đọc nguyên văn.
     */
    @Volatile var planner: (String) -> List<SpeechPart> = { SpeechPlan.single(it) }

    // Đếm theo CÂU (một lần speak gồm nhiều đoạn và khoảng lặng), không theo từng đoạn phát.
    private val pending = SpeechPendingTracker()

    /** Hàm gọi khi cả câu xong (theo mã câu). Câu bị ngắt/hủy thì KHÔNG gọi (người gọi tự theo dõi việc ngắt). */
    private val finishedCallbacks = ConcurrentHashMap<String, () -> Unit>()

    /** Theo dõi đoạn nào engine đã nhận/bắt đầu/xong để phát hiện engine treo (xem [TtsStallDetector]). */
    private val detector = TtsStallDetector()

    /** Gọi (luồng chính) một lần khi engine đã chọn không dùng được và phải rơi về engine mặc định của hệ thống. */
    @Volatile var onFallback: (() -> Unit)? = null

    // Phục hồi khi engine chết giữa chừng (xem SpeechRecoveryPolicy).
    private val recovery = SpeechRecoveryPolicy()

    /** true khi engine không có giọng cho ngôn ngữ ứng dụng (người dùng nghe bằng giọng khác ngôn ngữ). */
    @Volatile
    var voiceMissing: Boolean = false
        private set

    /** Gọi trên luồng chính mỗi khi kiểm tra lại giọng: (thiếu giọng hay không, ngôn ngữ đã kiểm tra). */
    @Volatile
    var onVoiceStatus: ((missing: Boolean, locale: Locale) -> Unit)? = null

    // Tăng mỗi khi stop(): một lần speak() đang chia nhỏ văn bản dài sẽ dừng xếp hàng các đoạn còn lại.
    private val stopEpoch = AtomicInteger()

    init {
        connect()
    }

    /** Thời gian đơn điệu không tính lúc máy ngủ sâu: máy ngủ rồi dậy không bị tính là "engine treo". */
    private fun uptime(): Long = SystemClock.uptimeMillis()

    private fun completeUtterance(utteranceId: String?) {
        // Chạy trên luồng binder của TTS: một ngoại lệ ở đây sẽ làm sập cả tiến trình, nên bắt hết lỗi thường.
        try {
            val message = utteranceId?.let { pending.complete(it) } ?: return
            val current = inflight
            if (current != null && current.messageId == message) inflight = null
            finishedCallbacks.remove(message)?.invoke()
        } catch (e: RuntimeException) {
            Log.w(TAG, "Lỗi khi xử lý kết thúc câu đọc", e)
            CrashLogger.recordNonFatal("kết thúc câu đọc", e)
        }
    }

    /** true khi còn câu đang đọc hoặc đang chờ phát (dùng để chọn luồng âm khi chỉnh âm lượng). */
    val isSpeaking: Boolean get() = pending.pendingMessages() > 0

    /**
     * Dừng rồi đóng một engine mà không bao giờ ném lỗi (đóng một dịch vụ đã chết/chưa gắn có thể ném IllegalArgumentException) và KHÔNG chờ:
     * việc chạy ở luồng nền ([AsyncCloser]) vì `stop()`/`shutdown()` chờ tiến trình engine trả lời, lúc máy vừa khởi động có thể chặn luồng chính
     * hàng chục giây (đúng lúc người dùng vừa nhập xong mã mở khóa). Nơi gọi đã gỡ kết nối khỏi [link] và bỏ nó ([Link.retire]) trước,
     * nên không ai dùng lại engine trong lúc nó đang được đóng.
     */
    private fun shutdownQuietly(engine: TextToSpeech?) {
        if (engine == null) return
        closer.close("đóng TextToSpeech") {
            try {
                engine.stop()
            } catch (e: RuntimeException) {
                Log.w(TAG, "Dừng engine lỗi", e)
            }
            try {
                engine.shutdown()
            } catch (e: RuntimeException) {
                Log.w(TAG, "Đóng engine lỗi", e)
            }
        }
    }

    /** Lỗi của một lệnh trên luồng TTS (đã được [TtsWorker] bắt): ghi lại, luồng vẫn chạy tiếp. */
    private fun onWorkerError(label: String, error: RuntimeException) {
        Log.w(TAG, "Lệnh TTS lỗi: $label", error)
        Diag.log("TTS") { "worker error label=$label ${DiagFormat.exception(error)}" }
        CrashLogger.recordNonFatal("lệnh TTS $label", error)
    }

    /** Xếp một việc cho luồng của [target] và bật nhịp canh. @return false nếu kết nối đã bị bỏ (việc không chạy). */
    private fun post(target: Link, label: String, action: () -> Unit): Boolean {
        val accepted = target.worker.post(label, action)
        if (accepted) armHealth()
        return accepted
    }

    private fun isCurrent(target: Link): Boolean = synchronized(lock) { !closed && link === target }

    // ---------------------------------------------------------------------------------------------------------------------------------------------
    // Kết nối và khởi tạo

    /** Tạo (hoặc tạo lại) kết nối TextToSpeech. Không chặn: việc tạo TextToSpeech chạy trên luồng riêng của kết nối mới. */
    private fun connect() {
        if (TtsWorker.stuckAbandonedCount() >= MAX_STUCK_WORKERS) {
            // Đã có nhiều luồng TTS bị bỏ mà vẫn kẹt trong lời gọi binder (engine treo lâu): tạo thêm chỉ rò thêm luồng mà không khá hơn. Chờ rồi thử lại.
            Diag.log("TTS") { "connect deferred: ${TtsWorker.stuckAbandonedCount()} workers still stuck in binder calls" }
            mainHandler.postDelayed({ connect() }, LONG_RETRY_MS)
            return
        }
        val (created, pkg, previous) = synchronized(lock) {
            if (closed) return
            val gen = ++generation
            val fresh = Link(gen, TtsWorker("vn-tts-$gen", { uptime() }) { label, e -> onWorkerError(label, e) }, uptime())
            // Hai lần connect() chồng nhau (ví dụ lần thử lại đã hẹn giờ trùng lần nối lại khi mở khóa): kết nối trước bị thay thì phải đóng, không để
            // rò kết nối; kết nối mới chưa khởi tạo xong nên chưa sẵn sàng.
            val old = link
            link = fresh
            ready = false
            Triple(fresh, enginePackage, old)
        }
        shutdownQuietly(previous?.retire())
        detector.reset(uptime())
        Diag.log("TTS") { "connect gen=${created.gen} engine=${pkg.ifEmpty { "default" }} unlocked=${DeviceStorage.isUnlocked(appContext)}" }
        // Callback của TextToSpeech có thể chạy đồng bộ khi lỗi (ngay trong constructor) → luôn chuyển qua hàng đợi của luồng TTS để engine đã được gán.
        val listener = TextToSpeech.OnInitListener { status -> onInit(created, status) }
        post(created, "create") {
            val engine = try {
                if (pkg.isEmpty()) TextToSpeech(appContext, listener) else TextToSpeech(appContext, listener, pkg)
            } catch (e: RuntimeException) {
                Log.e(TAG, "Không tạo được TextToSpeech", e)
                CrashLogger.recordNonFatal("tạo TextToSpeech", e)
                mainHandler.post { onInitFailed(created, TextToSpeech.ERROR) }
                return@post
            }
            // Kết nối bị thay/bỏ trong lúc constructor còn chạy (engine treo lâu rồi mới trả về): đóng engine vừa tạo, không để rò.
            if (!created.attach(engine)) shutdownQuietly(engine)
        }
        armHealth()
    }

    private fun onInit(target: Link, status: Int) {
        post(target, "init") { handleInit(target, status) }
    }

    /** Chạy trên luồng TTS: cấu hình engine vừa khởi tạo xong rồi đánh dấu sẵn sàng. */
    private fun handleInit(target: Link, status: Int) {
        if (!isCurrent(target)) return
        val engine = target.engine() ?: return
        if (status != TextToSpeech.SUCCESS) {
            mainHandler.post { onInitFailed(target, status) }
            return
        }
        val voice = try {
            configure(target, engine)
        } catch (e: RuntimeException) {
            Log.e(TAG, "Cấu hình TextToSpeech lỗi", e)
            CrashLogger.recordNonFatal("cấu hình TextToSpeech", e)
            mainHandler.post { onInitFailed(target, TextToSpeech.ERROR) }
            return
        }
        val standInNow = standInNow(engine)
        val queued = synchronized(lock) {
            if (closed || link !== target) return
            ready = true
            failures = 0
            standIn = standIn || standInNow // dấu "đã rơi về engine tạm lúc khóa" được giữ cho tới lần nối lại đúng engine
            val fellBack = announceFallback
            announceFallback = false
            Triple(pendingText, pendingFinished, fellBack).also { pendingText = null; pendingFinished = null }
        }
        Diag.log("TTS") {
            "ready gen=${target.gen} standIn=$standInNow unlocked=${DeviceStorage.isUnlocked(appContext)} initMs=${uptime() - target.startedAt}"
        }
        reportVoiceStatus(voice)
        // Báo một lần khi phải dùng engine mặc định thay cho engine đã chọn; người dùng không nhìn được màn hình cài đặt.
        if (queued.third) {
            mainHandler.post {
                try {
                    onFallback?.invoke()
                } catch (e: RuntimeException) {
                    Log.w(TAG, "Lỗi khi báo rơi về engine mặc định", e)
                }
            }
        } else {
            val waiting = queued.first
            if (waiting != null) speak(waiting, interrupt = true, onFinished = queued.second)
        }
    }

    /**
     * Khởi tạo thất bại hoặc quá hạn (luồng chính). Kết nối hỏng bị bỏ rồi thử lại với backoff; hết lượt thì engine người dùng chọn rơi về engine mặc định.
     * [weight] là số lần hỏng tính cho lần này: quá hạn không có tiếng trả lời nào (engine treo) tính 2 để rơi về engine mặc định sớm hơn.
     */
    private fun onInitFailed(target: Link, status: Int, weight: Int = 1) {
        Log.e(TAG, "Không khởi tạo được TextToSpeech, status=$status")
        // Máy chưa mở khóa mà engine người dùng chọn chưa gắn được (engine bên thứ ba thường không chạy trước khi mở khóa): người dùng cần nghe
        // trình đọc ngay ở màn hình nhập mã nên rơi NGAY về engine mặc định, im lặng; [onUserUnlocked] nối lại engine đã chọn.
        val unlocked = DeviceStorage.isUnlocked(appContext)
        Diag.log("TTS") {
            "init failed status=$status gen=${target.gen} unlocked=$unlocked engine=${synchronized(lock) { enginePackage }.ifEmpty { "default" }}"
        }
        val standInAtOnce = synchronized(lock) {
            if (closed || link !== target) return // đã bị thay hoặc bỏ: kết quả muộn của kết nối cũ không được đụng kết nối mới
            link = null
            ready = false // engine hỏng thì KHÔNG còn sẵn sàng: nếu không lệnh đọc sau đó rơi vào khoảng trống (không engine, vẫn "sẵn sàng") và bị nuốt
            if (TtsUnlockPolicy.fallBackAtOnce(unlocked, enginePackage)) {
                failures = 0
                enginePackage = ""
                standIn = true
                true
            } else {
                false
            }
        }
        shutdownQuietly(target.retire())
        if (standInAtOnce) {
            Log.w(TAG, "Máy chưa mở khóa, engine đã chọn chưa gắn được: dùng tạm engine mặc định")
            mainHandler.post { connect() }
            return
        }
        val retryDelayMs = synchronized(lock) {
            failures += weight
            SpeechRetryPolicy.delayMs(failures)
        }
        if (retryDelayMs != null) {
            mainHandler.postDelayed({ connect() }, retryDelayMs)
            return
        }
        // Hết lượt thử: engine người dùng chọn (đã gỡ/hỏng) → tự rơi về engine mặc định của hệ thống, không câm vĩnh viễn.
        // Engine mặc định cũng hỏng thì cứ vài chục giây thử lại (hiếm và rẻ), thay vì bỏ cuộc.
        val fellBack = synchronized(lock) {
            if (closed) return
            failures = 0
            if (enginePackage.isNotEmpty()) {
                enginePackage = ""
                announceFallback = true
                true
            } else {
                false
            }
        }
        Log.e(TAG, "Hết ${SpeechRetryPolicy.MAX_RETRIES} lần thử khởi tạo TextToSpeech; " + if (fellBack) "dùng engine mặc định" else "thử lại sau")
        Diag.log("TTS") { "init retries exhausted: ${if (fellBack) "fall back to default engine" else "retry in ${LONG_RETRY_MS / 1000}s"}" }
        mainHandler.postDelayed({ connect() }, if (fellBack) 0L else LONG_RETRY_MS)
    }

    /** Chạy trên luồng TTS. */
    private fun configure(target: Link, engine: TextToSpeech): VoiceStatus {
        engine.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build(),
        )
        val voice = applyLanguage(engine)
        engine.setOnUtteranceProgressListener(listenerFor(target))
        val (currentRate, currentPitch) = synchronized(lock) { rate to pitch }
        engine.setSpeechRate(currentRate)
        engine.setPitch(currentPitch)
        return voice
    }

    /** Đọc theo ngôn ngữ hiện hành của ứng dụng (đổi trong Cài đặt hệ thống → Ngôn ngữ ứng dụng). Chạy trên luồng TTS. */
    private fun applyLanguage(engine: TextToSpeech): VoiceStatus {
        // Lấy theo cấu hình tài nguyên của ứng dụng (đã áp dụng "ngôn ngữ theo ứng dụng"), không theo Locale.getDefault().
        // CÙNG nguồn với chữ giao diện ([com.example.vnscreenreader.i18n.ResourceTexts.language]): giọng và chữ không lệch nhau.
        val locale: Locale = localeProvider()
        val result = engine.setLanguage(locale)
        val missing = result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED
        if (missing) {
            // Không có giọng cho ngôn ngữ này: giữ giọng hiện có của engine (không im lặng), ghi log, và báo ra ngoài
            // để dịch vụ nhắc người dùng cài dữ liệu giọng (nếu không họ nghe sai ngôn ngữ mà không biết lý do).
            Log.w(TAG, "No TTS voice for $locale (result=$result); keeping the engine's current voice.")
        }
        voiceMissing = missing
        return VoiceStatus(missing, locale)
    }

    /** Báo trạng thái giọng ra ngoài, trên luồng chính (nơi nhận cập nhật giao diện và cài đặt). */
    private fun reportVoiceStatus(status: VoiceStatus) {
        mainHandler.post {
            try {
                onVoiceStatus?.invoke(status.missing, status.locale)
            } catch (e: RuntimeException) {
                Log.w(TAG, "Lỗi khi báo trạng thái giọng", e)
            }
        }
    }

    /** Gọi khi người dùng đổi ngôn ngữ ứng dụng lúc dịch vụ đang chạy. */
    fun updateLanguage() {
        val target = synchronized(lock) { if (closed || !ready) null else link } ?: return
        post(target, "language") {
            val engine = target.engine() ?: return@post
            reportVoiceStatus(applyLanguage(engine))
        }
    }

    // ---------------------------------------------------------------------------------------------------------------------------------------------
    // Đọc và dừng

    /** Nghe tiến độ đọc của MỘT kết nối: callback của kết nối cũ (đã bị thay/đóng) bị bỏ qua, không được đụng trạng thái của kết nối mới. */
    private fun listenerFor(target: Link) = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) {
            if (utteranceId == null || !isCurrent(target)) return
            val latency = detector.started(utteranceId, uptime())
            if (latency >= 0 && target.firstStartLogged.compareAndSet(false, true)) {
                Diag.log("TTS") { "first start gen=${target.gen} latencyMs=$latency" }
            }
        }

        override fun onDone(utteranceId: String?) {
            if (!isCurrent(target)) return
            utteranceEnded(utteranceId)
            recovery.reset() // đọc xong bình thường: engine đã khỏe
        }

        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) {
            if (!isCurrent(target)) return
            utteranceEnded(utteranceId)
        }

        override fun onError(utteranceId: String?, errorCode: Int) {
            if (!isCurrent(target)) return
            utteranceEnded(utteranceId)
            if (errorCode == TextToSpeech.ERROR_SERVICE) recover("onError ERROR_SERVICE", null, null, target)
        }

        override fun onStop(utteranceId: String?, interrupted: Boolean) {
            if (!isCurrent(target)) return
            utteranceEnded(utteranceId)
        }
    }

    private fun utteranceEnded(utteranceId: String?) {
        if (utteranceId != null) detector.ended(utteranceId, uptime())
        completeUtterance(utteranceId)
    }

    /** Thời lượng đọc dự kiến của một đoạn (chỉ để [TtsStallDetector] đặt hạn; rộng hơn nhiều so với thực tế). */
    private fun expectedPlayMs(part: SpeechPart, speechRate: Float): Long = when (part) {
        is SpeechPart.Say -> part.text.length * TtsStallDetector.PLAY_PER_CHAR_MS
        is SpeechPart.Pause -> SpeechPlan.scaledPause(part.millis, speechRate).toLong()
    }

    /**
     * interrupt = true: ngắt câu đang đọc ngay lập tức. false: xếp hàng (tự flush nếu hàng đợi quá dài).
     * Chưa sẵn sàng: giữ lại câu mới nhất và đọc ngay khi engine khởi tạo xong.
     *
     * Không chặn: câu được xếp cho luồng TTS rồi hàm về ngay. [onFinished] được gọi (từ luồng của TTS) khi cả câu đọc xong. Không được gọi nếu câu bị ngắt hoặc bị hủy.
     * Engine từ chối câu SAU khi đã nhận (trả ERROR) thì hoặc câu được đọc lại bằng engine mới (khi đó [onFinished] chuyển sang lần đọc lại), hoặc nếu không phục hồi được
     * [onFinished] được gọi ngay để người gọi đi tiếp.
     * @return true nếu câu đã được nhận (sẽ có [onFinished] khi xong); false nếu không có gì để đọc (rỗng, bị bỏ vì hàng đầy hoặc đã đóng): khi đó [onFinished] KHÔNG được
     *   gọi và người gọi phải tự đi tiếp.
     */
    fun speak(rawText: String, interrupt: Boolean = true, onFinished: (() -> Unit)? = null): Boolean {
        if (rawText.isBlank()) return false
        // NFC: chữ tiếng Việt viết dạng rời ("a" + dấu) được gộp lại để mọi engine đọc giống nhau.
        val text = Graphemes.nfc(rawText)
        val parts = SpeechPlan.chunk(planner(text), TextToSpeech.getMaxSpeechInputLength())
        if (parts.isEmpty()) return false
        lastText = text
        val target = synchronized(lock) {
            if (closed) return false
            if (!ready) {
                pendingText = text
                pendingFinished = onFinished
                return true
            }
            link
        } ?: return false

        val epoch = stopEpoch.get()
        val messageId = UUID.randomUUID().toString()
        // Chính sách hàng đợi chỉ quyết định MỘT lần cho cả câu; các đoạn sau luôn nối tiếp để không tự flush chính mình.
        val mode = SpeechQueuePolicy.modeFor(interrupt, pending.pendingMessages())
        if (mode == SpeechQueuePolicy.Mode.DROP) return false
        val flush = mode == SpeechQueuePolicy.Mode.FLUSH
        val now = uptime()
        // Ngắt: các câu cũ bị hủy nên hàm "xong" của chúng bị bỏ (đặt trước khi đăng ký hàm của câu mới).
        if (flush) {
            finishedCallbacks.clear()
            pending.clear()
            detector.clear(now)
        }
        if (onFinished != null) finishedCallbacks[messageId] = onFinished
        inflight = Inflight(messageId, text, onFinished)
        val currentRate = synchronized(lock) { rate }
        // Đăng ký MỌI đoạn ngay trên luồng gọi: [isSpeaking] và chính sách hàng đợi thấy câu này tức thì, như khi còn gọi TextToSpeech đồng bộ.
        val queued = parts.map { Queued(it, UUID.randomUUID().toString()) }
        for (q in queued) {
            pending.register(messageId, q.id)
            detector.issued(q.id, expectedPlayMs(q.part, currentRate), now)
        }
        if (post(target, "speak") { runSpeak(target, queued, flush, messageId, epoch, currentRate, text, onFinished) }) return true
        // Kết nối vừa bị bỏ (đang phục hồi) giữa lúc ta chụp nó và lúc xếp việc: gỡ đăng ký; câu được giữ cho engine mới nếu đang nối lại.
        queued.forEach { dropQueued(it) }
        finishedCallbacks.remove(messageId)
        if (inflight?.messageId == messageId) inflight = null
        synchronized(lock) {
            if (!closed && !ready) {
                pendingText = text
                pendingFinished = onFinished
                return true
            }
        }
        return false
    }

    private fun dropQueued(q: Queued) {
        pending.complete(q.id)
        detector.ended(q.id, uptime())
    }

    /** Chạy trên luồng TTS: xếp lần lượt các đoạn của một câu cho engine. */
    private fun runSpeak(
        target: Link,
        queued: List<Queued>,
        flush: Boolean,
        messageId: String,
        epoch: Int,
        speechRate: Float,
        text: String,
        onFinished: (() -> Unit)?,
    ) {
        val engine = target.engine()
        if (engine == null) {
            abortRest(queued, 0, messageId)
            return
        }
        for ((index, q) in queued.withIndex()) {
            if (stopEpoch.get() != epoch || !isCurrent(target)) {
                abortRest(queued, index, messageId) // stop() được gọi giữa chừng (hoặc kết nối bị thay): bỏ các phần còn lại
                return
            }
            val queueMode = if (flush && index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            val part = q.part
            val result = try {
                when (part) {
                    is SpeechPart.Say -> engine.speak(part.text, queueMode, null, q.id)
                    is SpeechPart.Pause ->
                        engine.playSilentUtterance(SpeechPlan.scaledPause(part.millis, speechRate).toLong(), queueMode, q.id)
                }
            } catch (e: RuntimeException) {
                Log.w(TAG, "TextToSpeech ném lỗi khi xếp hàng một đoạn", e)
                CrashLogger.recordNonFatal("xếp hàng đoạn đọc", e)
                TextToSpeech.ERROR
            }
            if (result != TextToSpeech.ERROR) continue
            dropQueued(q)
            Log.w(TAG, "TextToSpeech trả về ERROR khi xếp hàng một đoạn")
            Diag.log("TTS") { "speak ERROR gen=${target.gen} part=${if (part is SpeechPart.Say) "say" else "pause"} index=${index + 1}/${queued.size}" }
            // Engine chết (tiến trình TTS bị tắt hoặc đang cập nhật) trả ERROR cho mọi lệnh: tạo lại engine và đọc lại câu
            // vừa lỡ. Đoạn im lặng không tính, vì lỗi ở đó không chứng minh engine hỏng.
            if (part is SpeechPart.Say && part.text.isNotBlank()) {
                abortRest(queued, index + 1, messageId)
                if (!recover("speak trả về ERROR", text, onFinished, target)) {
                    // Không phục hồi được (hết lượt cho phép): câu này mất; báo "xong" để người gọi (hàng đọc của chế độ hai công cụ) đi tiếp.
                    try {
                        onFinished?.invoke()
                    } catch (e: RuntimeException) {
                        Log.w(TAG, "Lỗi khi báo câu xong", e)
                    }
                }
                return
            }
        }
    }

    /** Các đoạn từ [fromIndex] trở đi không còn được xếp cho engine: gỡ đăng ký và hàm "xong" của câu (câu bị cắt thì không có "xong"). */
    private fun abortRest(queued: List<Queued>, fromIndex: Int, messageId: String) {
        for (i in fromIndex until queued.size) dropQueued(queued[i])
        finishedCallbacks.remove(messageId)
    }

    /**
     * Tạo lại engine khi nó chết/treo giữa chừng, nếu [SpeechRecoveryPolicy] cho phép. [failedText] (nếu có) được đọc lại
     * ngay khi engine mới sẵn sàng. Chạy được từ luồng bất kỳ; không chặn. [from] là kết nối đã phát hiện sự cố: nếu nó không còn là kết nối hiện tại
     * (đã bị thay) thì bỏ qua, để tin muộn của engine cũ không phá engine mới.
     * @return true nếu đã bắt đầu phục hồi.
     */
    private fun recover(reason: String, failedText: String?, failedFinished: (() -> Unit)?, from: Link? = null): Boolean {
        val old = synchronized(lock) {
            if (closed || !ready) return false
            if (from != null && link !== from) return false
            if (!recovery.tryAcquire(SystemClock.elapsedRealtime())) {
                logRecoverDenied(reason)
                return false
            }
            ready = false
            failures = 0
            pendingText = failedText
            pendingFinished = failedFinished
            link.also { link = null }
        }
        Log.w(TAG, "Phục hồi TextToSpeech: $reason")
        Diag.log("TTS") { "recover reason=$reason gen=${old?.gen} retext=${failedText != null}" }
        resetSpeechState()
        shutdownQuietly(old?.retire())
        mainHandler.post { connect() }
        return true
    }

    private fun logRecoverDenied(reason: String) {
        val now = uptime()
        if (lastDeniedLogAt != Long.MIN_VALUE && now - lastDeniedLogAt < DENIED_LOG_EVERY_MS) return
        lastDeniedLogAt = now
        Diag.log("TTS") { "recover denied by policy reason=$reason (limit reached; will retry when the window frees up)" }
    }

    /** Bỏ mọi câu đang đọc/chờ (đã hủy hoặc engine đã bị thay): không còn gì để hoàn tất. */
    private fun resetSpeechState() {
        pending.clear()
        finishedCallbacks.clear()
        inflight = null
        detector.clear(uptime())
    }

    /**
     * Đổi engine TTS (gói rỗng = mặc định hệ thống) và kết nối lại ngay, không cần khởi động lại dịch vụ.
     * Chạy được từ luồng bất kỳ; không chặn.
     */
    fun changeEngine(newPackage: String) {
        val old = synchronized(lock) {
            if (closed || newPackage == requestedPackage) return
            requestedPackage = newPackage
            enginePackage = newPackage
            announceFallback = false
            standIn = false // engine đã chọn đổi: kết nối mới tự xác định lại có phải engine tạm không
            ready = false
            failures = 0
            pendingText = null
            pendingFinished = null
            link.also { link = null }
        }
        resetSpeechState()
        shutdownQuietly(old?.retire())
        mainHandler.post { connect() }
    }

    /**
     * Máy chưa mở khóa và engine người dùng muốn (gói đã chọn, hoặc engine mặc định của hệ thống) không nằm trong các engine gắn được lúc này?
     * Danh sách engine lấy bằng đúng truy vấn mà TextToSpeech dùng ([TtsEngines.list]), nên trước khi mở khóa chỉ có engine `directBootAware`.
     * Lỗi bất ngờ thì coi như không phải engine tạm (không nối lại thừa). Chạy trên luồng TTS.
     */
    private fun standInNow(engine: TextToSpeech): Boolean = try {
        TtsUnlockPolicy.standInUntilUnlock(
            userUnlocked = DeviceStorage.isUnlocked(appContext),
            wanted = { synchronized(lock) { requestedPackage }.ifEmpty { engine.defaultEngine.orEmpty() } },
            available = { TtsEngines.list(appContext).map { it.packageName } },
        )
    } catch (e: RuntimeException) {
        Log.w(TAG, "Không xác định được engine tạm", e)
        false
    }

    /**
     * Máy vừa mở khóa (gọi trên luồng chính). Đang đọc bằng engine tạm, hoặc engine chưa sẵn sàng (đang chờ lần thử lại), thì nối lại ĐÚNG engine
     * người dùng chọn ngay; câu mới nhất đang chờ vẫn được đọc khi nối xong. Đang đọc đúng engine thì để yên, chỉ kiểm tra lại giọng của ngôn ngữ
     * (dữ liệu giọng có thể vừa mở ra; lúc khóa ta không báo "thiếu giọng").
     */
    fun onUserUnlocked() {
        val (reconnect, old) = synchronized(lock) {
            if (closed) return
            if (!TtsUnlockPolicy.reconnectAfterUnlock(standIn, ready)) {
                false to null
            } else {
                enginePackage = requestedPackage
                standIn = false
                announceFallback = false
                ready = false
                failures = 0
                true to link.also { link = null }
            }
        }
        if (!reconnect) {
            updateLanguage()
            return
        }
        Log.i(TAG, "Máy đã mở khóa: nối lại engine đã chọn")
        Diag.log("TTS") { "unlock: reconnect the chosen engine" }
        mainHandler.removeCallbacksAndMessages(null) // bỏ lần thử lại đã hẹn giờ: sắp nối lại ngay
        resetSpeechState()
        shutdownQuietly(old?.retire())
        mainHandler.post { connect() }
    }

    /**
     * Hệ thống báo máy khởi động xong nhưng còn khóa (gọi trên luồng chính). Engine TTS khai báo `directBootAware` giờ đã chạy được: engine nào lúc dịch vụ vừa
     * lên đã chưa gắn được và đang nằm trong khoảng hẹn giờ thử lại thì thử NGAY, không chờ hết hẹn giờ ([TtsUnlockPolicy.retryAtLockedBootCompleted]).
     * Số lần hỏng đã đếm giữ nguyên: đây chỉ là thử sớm hơn lần đã hẹn, không phải làm lại từ đầu. Engine đang kết nối hoặc đã sẵn sàng thì để yên.
     */
    fun onLockedBootCompleted() {
        val retry = synchronized(lock) {
            !closed && TtsUnlockPolicy.retryAtLockedBootCompleted(ready = ready, connecting = link != null)
        }
        if (!retry) return
        Log.i(TAG, "Máy khởi động xong (còn khóa): thử nối lại engine ngay")
        // Không có engine nào đang chờ phản hồi nên không có callback khởi tạo nào đáng giữ: chỉ còn lần connect() đã hẹn giờ, bỏ nó và nối ngay một lần.
        mainHandler.removeCallbacksAndMessages(null)
        mainHandler.post { connect() }
    }

    /** Đọc lại câu gần nhất (để nghe lại điều vừa bỏ lỡ). @return false nếu chưa đọc gì. */
    fun repeatLast(): Boolean {
        val text = lastText ?: return false
        speak(text, interrupt = true)
        return true
    }

    /** Gói công cụ TTS đang dùng (rỗng = mặc định hệ thống). */
    fun currentPackage(): String = synchronized(lock) { requestedPackage }

    fun updateVoice(newRate: Float, newPitch: Float) {
        val target = synchronized(lock) {
            rate = newRate
            pitch = newPitch
            if (ready) link else null
        } ?: return
        post(target, "voice") {
            val engine = target.engine() ?: return@post
            engine.setSpeechRate(newRate)
            engine.setPitch(newPitch)
        }
    }

    /** Dừng đọc ngay (không chặn: lệnh dừng được xếp cho luồng TTS; mọi câu xếp trước nó bị bỏ nhờ [stopEpoch]). */
    fun stop() {
        stopEpoch.incrementAndGet()
        resetSpeechState()
        val target = synchronized(lock) {
            pendingText = null // câu đang chờ engine khởi tạo đã cũ, không đọc nữa
            pendingFinished = null
            link
        } ?: return
        post(target, "stop") {
            try {
                target.engine()?.stop()
            } catch (e: RuntimeException) {
                Log.w(TAG, "Dừng engine lỗi", e)
            }
        }
    }

    fun shutdown() {
        val old = synchronized(lock) {
            if (closed) return
            closed = true
            ready = false
            pendingText = null
            pendingFinished = null
            link.also { link = null }
        }
        mainHandler.removeCallbacksAndMessages(null)
        healthHandler.removeCallbacksAndMessages(null)
        resetSpeechState()
        shutdownQuietly(old?.retire())
    }

    // ---------------------------------------------------------------------------------------------------------------------------------------------
    // Canh sức khỏe: engine treo thì nối lại thay vì câm cho tới khi khởi động lại máy

    /** Bật nhịp canh nếu chưa bật. Gọi được từ luồng bất kỳ, rẻ. */
    private fun armHealth() {
        if (healthTicking.compareAndSet(false, true)) healthHandler.postDelayed(healthTick, TtsHealthPolicy.TICK_MS)
    }

    private fun onHealthTick() {
        // Hạ cờ TRƯỚC khi kiểm tra: việc mới xếp trong lúc kiểm tra sẽ bật lại nhịp, không bị bỏ sót.
        healthTicking.set(false)
        val keep = try {
            checkHealth()
        } catch (e: RuntimeException) {
            Log.w(TAG, "Lỗi khi canh sức khỏe TTS", e)
            true
        }
        if (keep) armHealth()
    }

    /** Chạy trên luồng chính. @return còn cần canh tiếp hay không. */
    private fun checkHealth(): Boolean {
        val now = uptime()
        val (target, isReady, failureCount) = synchronized(lock) {
            if (closed) return false
            Triple(link, ready, failures)
        }
        // Không có kết nối: đang chờ lần thử lại đã hẹn giờ; connect() sẽ bật nhịp canh lại.
        if (target == null) return false
        val busyMs = target.worker.busyForMs()
        val action = TtsHealthPolicy.assess(busyMs, isReady, now - target.startedAt, failureCount, detector.verdict(now))
        when (action) {
            TtsHealthPolicy.Action.NONE -> Unit
            TtsHealthPolicy.Action.WORKER_STUCK -> {
                Diag.log("TTS") {
                    "worker stuck label=${target.worker.busyLabel()} busyMs=$busyMs gen=${target.gen} at=${DiagFormat.frames(target.worker.stack(), STACK_FRAMES)}"
                }
                val lost = inflight
                recover("luồng TTS kẹt ở ${target.worker.busyLabel()}", lost?.text, lost?.onFinished, target)
            }
            TtsHealthPolicy.Action.INIT_TIMEOUT -> {
                Diag.log("TTS") {
                    "init timeout gen=${target.gen} waitedMs=${now - target.startedAt} workerBusy=${target.worker.busyLabel()} " +
                        "at=${DiagFormat.frames(target.worker.stack(), STACK_FRAMES)}"
                }
                onInitFailed(target, INIT_TIMEOUT_STATUS, weight = 2)
            }
            TtsHealthPolicy.Action.START_STALLED, TtsHealthPolicy.Action.PLAY_OVERRUN -> {
                Diag.log("TTS") { "stalled $action gen=${target.gen} ${detector.describe(now)}" }
                val lost = inflight
                if (recover("engine không phản hồi: $action", lost?.text, lost?.onFinished, target)) detector.noteStallRecovery()
            }
        }
        val after = synchronized(lock) { if (closed) null else link } ?: return false
        return TtsHealthPolicy.keepWatching(
            ready = synchronized(lock) { ready },
            outstanding = detector.outstanding(),
            workerBusyMs = after.worker.busyForMs(),
            workerQueued = after.worker.queued(),
        )
    }

    private companion object {
        const val TAG = "SpeechEngine"
        const val LONG_RETRY_MS = 60_000L

        /** Trạng thái giả (ngoài các mã của TextToSpeech) cho "quá hạn khởi tạo", chỉ để ghi nhật ký. */
        const val INIT_TIMEOUT_STATUS = -100

        /** Số luồng TTS bị bỏ mà còn kẹt tối đa trước khi ngừng tạo kết nối mới (xem [TtsWorker.stuckAbandonedCount]). */
        const val MAX_STUCK_WORKERS = 3

        const val DENIED_LOG_EVERY_MS = 30_000L
        const val STACK_FRAMES = 8

        /** Chung cho mọi [VoiceEngine] trong tiến trình: việc đóng TextToSpeech chạy nền, xem [shutdownQuietly]. */
        val closer = AsyncCloser(AsyncCloser.daemonPool("vn-tts-closer")) { label, e -> Log.w(TAG, "Lỗi khi $label", e) }
    }
}

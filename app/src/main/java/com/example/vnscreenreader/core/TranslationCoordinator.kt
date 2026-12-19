package com.example.vnscreenreader.core

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Đồng hồ đơn điệu (mili giây): không nhảy khi người dùng chỉnh giờ máy, nên không làm kẹt/xả sớm các bộ đếm thời gian bên dưới. */
object MonotonicClock {
    val nowMs: () -> Long = { System.nanoTime() / 1_000_000L }
}

/** Cửa sổ trượt: tối đa [maxEvents] lần trong [windowMs]. Chặn một vòng lặp lỗi (hoặc người vuốt quá nhanh) đốt hết hạn mức đám mây của người dùng. */
class RateLimiter(private val maxEvents: Int, private val windowMs: Long, private val clock: () -> Long = MonotonicClock.nowMs) {
    private val times = ArrayDeque<Long>()

    @Synchronized
    fun tryAcquire(): Boolean {
        val now = clock()
        while (times.isNotEmpty() && now - times.first() >= windowMs) times.removeFirst()
        if (times.size >= maxEvents) return false
        times.addLast(now)
        return true
    }
}

/** Cho một engine nghỉ sau lỗi liên tiếp: 3 giây, gấp đôi mỗi lần, tối đa 60 giây. Một lần thành công là xóa. */
class FailureBackoff(
    private val baseMs: Long = 3_000L,
    private val maxMs: Long = 60_000L,
    private val clock: () -> Long = MonotonicClock.nowMs,
) {
    private var failures = 0
    private var pausedUntil = 0L

    @Synchronized
    fun isPaused(): Boolean = clock() < pausedUntil

    @Synchronized
    fun onFailure() {
        failures = minOf(failures + 1, 20)
        val delay = minOf(baseMs * (1L shl (failures - 1)), maxMs)
        pausedUntil = clock() + delay
    }

    @Synchronized
    fun onSuccess() {
        failures = 0
        pausedUntil = 0L
    }
}

/**
 * Một việc dịch đang chạy ở luồng nền. Nhiều người chờ có thể dùng chung một việc (cùng văn bản, cùng cài đặt): mỗi người giữ một [TranslationTicket].
 * Việc chưa bắt đầu mà không còn ai chờ thì bị bỏ ([closeIfUnwanted]) để vuốt nhanh qua nhiều phần tử không chất đống việc cũ.
 */
class TranslationJob internal constructor() {
    private val lock = Any()
    private var result: TranslationResult? = null
    private var callbacks: MutableList<(TranslationResult) -> Unit>? = ArrayList(2)
    private var interest = 0
    private var closed = false

    fun peek(): TranslationResult? = synchronized(lock) { result }

    /** Chạy [callback] khi xong (ngay lập tức nếu đã xong). Có thể chạy ở luồng nền của bộ điều phối. */
    fun onDone(callback: (TranslationResult) -> Unit) {
        val done = synchronized(lock) {
            val r = result
            if (r == null) callbacks?.add(callback)
            r
        }
        if (done != null) runCallback(callback, done)
    }

    /** Kết thúc việc; chỉ lần gọi đầu có tác dụng. */
    internal fun complete(r: TranslationResult): Boolean {
        val toRun = synchronized(lock) {
            if (result != null) return false
            result = r
            val pending = callbacks
            callbacks = null
            pending
        }
        toRun?.forEach { runCallback(it, r) }
        return true
    }

    private fun runCallback(callback: (TranslationResult) -> Unit, r: TranslationResult) {
        // Callback của người này hỏng không được làm các callback khác (hoặc luồng nền) chết theo.
        try {
            callback(r)
        } catch (e: Exception) {
            Diag.log("TRANSLATE") { "callback failed: ${e.javaClass.simpleName}" }
        }
    }

    /** Thêm một người quan tâm; false nếu việc đã bị đóng (người gọi phải tạo việc mới). */
    internal fun acquire(): Boolean = synchronized(lock) {
        if (closed) return false
        interest++
        true
    }

    internal fun release() {
        synchronized(lock) {
            if (interest > 0) interest--
        }
    }

    /** Gọi trước khi bắt đầu: không còn ai quan tâm thì đóng việc (true = bỏ). */
    internal fun closeIfUnwanted(): Boolean = synchronized(lock) {
        if (interest == 0) {
            closed = true
            true
        } else {
            false
        }
    }
}

/**
 * Vé của MỘT người chờ một việc dịch: hoặc kết quả có ngay ([immediate]: bộ nhớ đệm, không cần dịch), hoặc việc đang chạy ở luồng nền.
 * [cancel] đánh thức ngay người đang [await] (dùng khi người dùng vuốt tiếp) và bỏ callback [onDone] của vé này.
 */
class TranslationTicket private constructor(private val job: TranslationJob?, private val immediate: TranslationResult?) {
    private val cancelled = AtomicBoolean(false)
    private val woken = CountDownLatch(1)

    init {
        job?.onDone { woken.countDown() }
    }

    /** Kết quả hiện có; null nếu việc chưa xong. Vé đã hủy luôn trả [TranslationResult.Cancelled]. */
    fun peek(): TranslationResult? = immediate ?: if (cancelled.get()) TranslationResult.Cancelled else job?.peek()

    /** Chờ tối đa [timeoutMs]; null nếu hết giờ mà chưa xong. Trả sớm khi việc xong hoặc vé bị hủy. */
    fun await(timeoutMs: Long): TranslationResult? {
        if (immediate != null) return immediate
        if (timeoutMs > 0 && !cancelled.get()) {
            try {
                woken.await(timeoutMs, TimeUnit.MILLISECONDS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        return peek()
    }

    /** [callback] chạy khi xong, KHÔNG chạy nếu vé đã bị hủy. Có thể chạy ở luồng nền. */
    fun onDone(callback: (TranslationResult) -> Unit) {
        if (immediate != null) {
            callback(immediate)
            return
        }
        job?.onDone { r -> if (!cancelled.get()) callback(r) }
    }

    fun cancel() {
        if (immediate != null || !cancelled.compareAndSet(false, true)) return
        job?.release()
        woken.countDown()
    }

    companion object {
        internal fun immediate(result: TranslationResult) = TranslationTicket(null, result)

        internal fun pending(job: TranslationJob) = TranslationTicket(job, null)
    }
}

/**
 * Điều phối dịch: bộ nhớ đệm → nhận diện ngôn ngữ → chuỗi engine theo chế độ → kết quả. Mọi việc nặng chạy ở một nhóm luồng nền nhỏ; [submit] không chặn.
 *
 * - Cùng một văn bản được hỏi nhiều lần cùng lúc thì chỉ dịch một lần.
 * - Engine lỗi liên tiếp thì nghỉ (3 giây → 60 giây), nên một engine hỏng không làm mỗi lần chuyển tiêu điểm đều phải chờ.
 * - Đám mây có trần số lần gọi mỗi phút.
 * - Lỗi hay ngoại lệ của engine không bao giờ ra khỏi đây: người gọi chỉ thấy [TranslationResult].
 */
class TranslationCoordinator(
    private val engines: Map<EngineKind, TranslationEngine>,
    private val detector: LanguageDetector,
    private val cache: TranslationCache = TranslationCache(),
    private val clock: () -> Long = MonotonicClock.nowMs,
    private val executor: ExecutorService = defaultExecutor(),
    private val cloudLimiter: RateLimiter = RateLimiter(CLOUD_MAX_PER_MINUTE, 60_000L, clock),
) {
    private data class JobKey(val key: TranslationKey, val chain: List<EngineKind>)

    private sealed interface SourcePlan {
        data class Skip(val reason: NotNeededReason) : SourcePlan

        /** [confident] = false khi ngôn ngữ chỉ là đoán dự phòng (không nhận diện được): engine đám mây sẽ tự nhận diện thay vì tin lời đoán. */
        data class Use(val tag: String, val confident: Boolean) : SourcePlan
    }

    private sealed interface Piece {
        data class Done(val text: String, val kind: EngineKind) : Piece

        data class Stop(val result: TranslationResult) : Piece
    }

    private val inflight = ConcurrentHashMap<JobKey, TranslationJob>()
    private val backoffs: Map<EngineKind, FailureBackoff> = EngineKind.entries.associateWith { FailureBackoff(clock = clock) }

    @Volatile
    private var closed = false

    /**
     * Xin dịch [text]; KHÔNG chặn. [allowCloud] = false cấm engine đám mây cho riêng yêu cầu này (ví dụ chữ trong ô nhập) dù cài đặt cho phép.
     * Cài đặt được truyền theo từng lần gọi nên đổi cài đặt có hiệu lực ngay.
     */
    fun submit(text: String, config: TranslationConfig, allowCloud: Boolean = true): TranslationTicket {
        if (closed) return TranslationTicket.immediate(TranslationResult.Cancelled)
        val sourceOk = config.source == TranslationLanguages.AUTO || TranslationLanguages.isSupported(config.source)
        if (!sourceOk || !TranslationLanguages.isSupported(config.target)) {
            return TranslationTicket.immediate(TranslationResult.Unavailable(UnavailableReason.UNSUPPORTED_PAIR))
        }
        val clean = TranslationPolicy.normalize(text)
        if (!TranslationPolicy.shouldTranslate(clean)) {
            return TranslationTicket.immediate(TranslationResult.NotNeeded(NotNeededReason.NOT_TEXT))
        }
        val key = TranslationKey(config.source, config.target, clean)
        cache.get(key)?.let { return TranslationTicket.immediate(fromCache(it)) }
        val chain = config.mode.chain(config.cloudAllowed && allowCloud)
        if (chain.isEmpty()) return TranslationTicket.immediate(TranslationResult.Unavailable(UnavailableReason.NOT_ALLOWED))

        val jobKey = JobKey(key, chain)
        var chosen: TranslationJob? = null
        var created = false
        inflight.compute(jobKey) { _, existing ->
            if (existing != null && existing.acquire()) {
                chosen = existing
                existing
            } else {
                val fresh = TranslationJob()
                fresh.acquire()
                chosen = fresh
                created = true
                fresh
            }
        }
        val job = checkNotNull(chosen)
        if (created) {
            try {
                executor.execute { runJob(job, jobKey, config) }
            } catch (e: RejectedExecutionException) {
                finish(job, jobKey, TranslationResult.Failed("busy"))
            }
        }
        return TranslationTicket.pending(job)
    }

    /** Cho các engine hết "nghỉ" ngay (người dùng vừa sửa cài đặt/khóa/gói ngôn ngữ nên lỗi cũ không còn đúng). */
    fun resetFailures() {
        backoffs.values.forEach { it.onSuccess() }
    }

    /** Đóng: hủy mọi việc, xóa bộ nhớ đệm (nội dung màn hình có thể riêng tư). Gọi một lần khi kết thúc phiên. */
    fun close() {
        if (closed) return
        closed = true
        executor.shutdownNow()
        for (job in inflight.values) job.complete(TranslationResult.Cancelled)
        inflight.clear()
        cache.clear()
    }

    private fun fromCache(hit: CachedTranslation): TranslationResult =
        hit.translation?.let { TranslationResult.Translated(it, hit.engine, fromCache = true) }
            ?: TranslationResult.NotNeeded(hit.reason ?: NotNeededReason.SAME_LANGUAGE)

    private fun runJob(job: TranslationJob, jobKey: JobKey, config: TranslationConfig) {
        val result: TranslationResult = try {
            if (closed || job.closeIfUnwanted()) {
                TranslationResult.Cancelled
            } else {
                process(jobKey.key.text, config, jobKey.chain).also { remember(jobKey.key, it) }
            }
        } catch (e: VirtualMachineError) {
            finish(job, jobKey, TranslationResult.Failed(e.javaClass.simpleName))
            throw e
        } catch (e: Throwable) {
            Diag.log("TRANSLATE") { "job failed: ${e.javaClass.simpleName}" }
            TranslationResult.Failed(e.javaClass.simpleName)
        }
        finish(job, jobKey, result)
    }

    /** Gỡ khỏi danh sách đang chạy TRƯỚC khi báo xong: yêu cầu đến sau đó sẽ trúng bộ nhớ đệm hoặc tạo việc mới, không bám vào việc đã xong. */
    private fun finish(job: TranslationJob, jobKey: JobKey, result: TranslationResult) {
        inflight.remove(jobKey, job)
        job.complete(result)
    }

    /** Chỉ nhớ kết quả có tính quyết định (đã dịch / không cần dịch), không nhớ tình trạng tạm thời (chưa sẵn sàng, lỗi, hủy). */
    private fun remember(key: TranslationKey, result: TranslationResult) {
        when (result) {
            is TranslationResult.Translated -> cache.put(key, CachedTranslation.translated(result.text, result.engine))
            is TranslationResult.NotNeeded -> cache.put(key, CachedTranslation.notNeeded(result.reason))
            else -> Unit
        }
    }

    private fun process(text: String, config: TranslationConfig, chain: List<EngineKind>): TranslationResult {
        val max = TranslationPolicy.MAX_TOTAL_CHARS
        val limited = if (text.length <= max) text else text.substring(0, if (Character.isHighSurrogate(text[max - 1])) max - 1 else max)
        val plan = when (val p = planSource(limited, config)) {
            is SourcePlan.Skip -> return TranslationResult.NotNeeded(p.reason)
            is SourcePlan.Use -> p
        }
        if (plan.tag == config.target) return TranslationResult.NotNeeded(NotNeededReason.SAME_LANGUAGE)
        val chunks = if (limited.length <= TranslationPolicy.MAX_CHARS) listOf(limited) else TranslationChunker.split(limited)
        val joined = StringBuilder()
        var used: EngineKind? = null
        for (chunk in chunks) {
            when (val piece = translateChunk(chunk, plan, config.target, chain)) {
                is Piece.Done -> {
                    if (joined.isNotEmpty()) joined.append(' ')
                    joined.append(piece.text)
                    used = piece.kind
                }
                is Piece.Stop -> return piece.result
            }
        }
        return TranslationResult.Translated(joined.toString(), used, fromCache = false)
    }

    /**
     * Ngôn ngữ nguồn. Cố định: tin người dùng, trừ khi chữ viết rõ ràng không khớp hoặc rõ ràng là tiếng Việt (không dịch ngược tiếng Việt thành ngoại ngữ
     * chỉ vì nguồn đang đặt là tiếng Anh). Tự động: dấu hiệu tiếng Việt → chữ viết đủ phân biệt → bộ nhận diện của ML Kit → đoán dự phòng theo chữ viết
     * (La-tinh không chắc thì coi là tiếng Anh, ngôn ngữ phổ biến nhất của giao diện ứng dụng).
     */
    private fun planSource(text: String, config: TranslationConfig): SourcePlan {
        if (config.source != TranslationLanguages.AUTO) {
            if (!LanguageGuess.compatible(config.source, text)) return SourcePlan.Skip(NotNeededReason.SOURCE_MISMATCH)
            if (config.source != TranslationLanguages.VIETNAMESE && LanguageGuess.looksVietnamese(text)) {
                return SourcePlan.Skip(NotNeededReason.SOURCE_MISMATCH)
            }
            return SourcePlan.Use(config.source, confident = true)
        }
        if (LanguageGuess.looksVietnamese(text)) return SourcePlan.Use(TranslationLanguages.VIETNAMESE, confident = true)
        val script = LanguageGuess.dominantScript(text) ?: return SourcePlan.Skip(NotNeededReason.NOT_TEXT)
        LanguageGuess.certainLanguage(script)?.let { return SourcePlan.Use(it, confident = true) }
        val detected = try {
            TranslationLanguages.fromDetected(detector.detect(text))
        } catch (e: Exception) {
            null
        }
        if (detected != null) return SourcePlan.Use(detected, confident = true)
        val fallback = LanguageGuess.defaultLanguage(script)
        return SourcePlan.Use(fallback ?: TranslationLanguages.ENGLISH, confident = false)
    }

    private fun translateChunk(chunk: String, plan: SourcePlan.Use, target: String, chain: List<EngineKind>): Piece {
        var unavailable: EngineResult.Unavailable? = null
        var failed: EngineResult.Failed? = null
        for (kind in chain) {
            val engine = engines[kind] ?: continue
            val backoff = backoffs.getValue(kind)
            if (backoff.isPaused()) {
                unavailable = unavailable ?: EngineResult.Unavailable(UnavailableReason.NOT_READY)
                continue
            }
            if (kind == EngineKind.CLOUD && !cloudLimiter.tryAcquire()) {
                unavailable = unavailable ?: EngineResult.Unavailable(UnavailableReason.RATE_LIMITED)
                continue
            }
            val source = if (kind == EngineKind.CLOUD && !plan.confident) null else plan.tag
            val started = clock()
            val outcome = try {
                engine.translate(chunk, source, target)
            } catch (e: VirtualMachineError) {
                throw e
            } catch (e: Exception) {
                EngineResult.Failed(e.javaClass.simpleName)
            }
            when (outcome) {
                is EngineResult.Ok -> {
                    val out = outcome.text.trim()
                    if (out.isNotEmpty()) {
                        backoff.onSuccess()
                        return Piece.Done(out, kind)
                    }
                    backoff.onFailure()
                    failed = failed ?: EngineResult.Failed("empty")
                }
                is EngineResult.Unavailable -> unavailable = unavailable ?: outcome
                is EngineResult.Failed -> {
                    backoff.onFailure()
                    failed = failed ?: outcome
                    Diag.log("TRANSLATE") { "engine=${kind.name.lowercase()} failed reason=${outcome.reason} ms=${clock() - started}" }
                }
            }
        }
        val stop: TranslationResult = unavailable?.let { TranslationResult.Unavailable(it.reason, it.languages) }
            ?: failed?.let { TranslationResult.Failed(it.reason) }
            ?: TranslationResult.Unavailable(UnavailableReason.NOT_READY)
        return Piece.Stop(stop)
    }

    companion object {
        /** Trần số lần gọi đám mây mỗi phút (mọi nguồn: chuyển tiêu điểm, dịch màn hình...). */
        const val CLOUD_MAX_PER_MINUTE = 60

        private fun defaultExecutor(): ExecutorService {
            val counter = AtomicInteger()
            // Ba luồng nền, hàng đợi có giới hạn: tràn thì việc bị từ chối (báo "busy") thay vì ngốn bộ nhớ. Luồng daemon: không giữ tiến trình sống.
            return ThreadPoolExecutor(
                3, 3, 30L, TimeUnit.SECONDS, LinkedBlockingQueue(64),
                { r -> Thread(r, "vn-translate-${counter.incrementAndGet()}").apply { isDaemon = true } },
                ThreadPoolExecutor.AbortPolicy(),
            ).apply { allowCoreThreadTimeOut(true) }
        }
    }
}

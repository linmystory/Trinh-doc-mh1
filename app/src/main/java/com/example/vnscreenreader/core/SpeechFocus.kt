package com.example.vnscreenreader.core

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log

/**
 * Giảm âm (hoặc tạm dừng) nhạc/video của ứng dụng khác khi trình đọc nói, bằng tiêu điểm âm thanh. Quyết định nằm ở [DuckPolicy]; lớp này chỉ
 * thực hiện.
 *
 * - KHÔNG BAO GIỜ chặn lời đọc: không xem kết quả xin tiêu điểm, không đợi gì. Mọi việc (kể cả lời gọi binder tới AudioService) chạy trên
 *   MỘT luồng riêng, nên [onSpeak]/[setMode]/[shutdown] gọi từ luồng nào cũng trả về ngay.
 * - Chế độ TẮT (mặc định): [onSpeak] chỉ đọc một cờ rồi thoát, không tạo luồng, không gọi hệ thống.
 * - Không dựa vào tín hiệu "xong câu" của engine (dễ mất khi engine chết): trong lúc giữ tiêu điểm, cứ [DuckPolicy.TICK_MS] hỏi [isSpeaking];
 *   im đủ lâu thì trả. [isSpeaking] được gọi trên luồng riêng này, không bao giờ trong lúc giữ khóa của lớp này.
 * - Lời đọc dùng AudioAttributes USAGE_ASSISTANCE_ACCESSIBILITY như [VoiceEngine]; tiêu điểm bị ứng dụng khác giành lại không ảnh hưởng gì
 *   (không có listener: lời đọc không phụ thuộc tiêu điểm).
 */
class SpeechFocus(context: Context, private val isSpeaking: () -> Boolean) {
    private val audio: AudioManager? = context.applicationContext.getSystemService(AudioManager::class.java)
    private val lock = Any()

    // Cờ đọc nhanh cho đường nóng [onSpeak]; ghi trong [setMode].
    @Volatile private var enabled = false

    // Các trường dưới chỉ ghi khi giữ [lock]; luồng và handler tạo lười lần đầu bật.
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var closed = false

    // Chỉ dùng trên luồng handler.
    private val policy = DuckPolicy()
    private var request: AudioFocusRequest? = null
    private var ticking = false

    private val tick = object : Runnable {
        override fun run() {
            ticking = false
            // Hỏi giọng đọc TRƯỚC khi quyết định; không khóa nào đang giữ ở đây.
            val speaking = try {
                isSpeaking()
            } catch (e: RuntimeException) {
                false
            }
            execute(policy.onTick(speaking, SystemClock.uptimeMillis()))
        }
    }

    /** Đổi chế độ; có hiệu lực ngay (đang giữ mà tắt thì trả liền). Gọi được từ luồng bất kỳ. */
    fun setMode(mode: DuckMode) {
        enabled = mode != DuckMode.OFF
        val h = handlerFor(create = enabled) ?: return
        h.post { execute(policy.setMode(mode, SystemClock.uptimeMillis())) }
    }

    /** Sắp có lời đọc: xin tiêu điểm nếu cần. Gọi được từ luồng bất kỳ, trả về ngay. */
    fun onSpeak() {
        if (!enabled) return
        val h = handlerFor(create = false) ?: return
        h.post { execute(policy.onSpeak(SystemClock.uptimeMillis())) }
    }

    /** Dịch vụ dừng: trả tiêu điểm rồi đóng luồng. Gọi nhiều lần cũng được. */
    fun shutdown() {
        enabled = false
        val (t, h) = synchronized(lock) {
            if (closed) return
            closed = true
            thread to handler
        }
        if (t == null || h == null) return
        h.post {
            execute(policy.onShutdown())
            h.removeCallbacksAndMessages(null)
            t.quitSafely()
        }
    }

    private fun handlerFor(create: Boolean): Handler? = synchronized(lock) {
        if (closed) return null
        handler?.let { return it }
        if (!create) return null
        val t = HandlerThread("VnSpeechFocus").also { it.start() }
        thread = t
        Handler(t.looper).also { handler = it }
    }

    /** Chỉ gọi trên luồng handler. */
    private fun execute(step: DuckPolicy.Step) {
        when (step) {
            DuckPolicy.Step.None -> Unit
            is DuckPolicy.Step.Acquire -> acquire(step.mode)
            DuckPolicy.Step.Release -> abandon()
        }
        scheduleTickIfHeld()
    }

    private fun acquire(mode: DuckMode) {
        val am = audio ?: return
        abandon() // đang giữ kiểu khác thì trả trước khi xin kiểu mới
        try {
            val gain = if (mode == DuckMode.PAUSE) AudioManager.AUDIOFOCUS_GAIN_TRANSIENT else AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
            val attributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val req = AudioFocusRequest.Builder(gain)
                .setAudioAttributes(attributes)
                .setWillPauseWhenDucked(false)
                .setAcceptsDelayedFocusGain(false)
                .build()
            // Kết quả bị bỏ qua có chủ ý: bị từ chối cũng không được làm lời đọc im.
            am.requestAudioFocus(req)
            request = req
        } catch (e: RuntimeException) {
            Log.w(TAG, "Không xin được tiêu điểm âm thanh", e)
        }
    }

    private fun abandon() {
        val req = request ?: return
        request = null
        try {
            audio?.abandonAudioFocusRequest(req)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Không trả được tiêu điểm âm thanh", e)
        }
    }

    private fun scheduleTickIfHeld() {
        if (ticking || !policy.isHeld) return
        val h = synchronized(lock) { handler } ?: return
        ticking = true
        h.postDelayed(tick, DuckPolicy.TICK_MS)
    }

    private companion object {
        const val TAG = "SpeechFocus"
    }
}

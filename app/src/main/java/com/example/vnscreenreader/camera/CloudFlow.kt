package com.example.vnscreenreader.camera

import android.app.Activity
import android.app.AlertDialog
import android.text.InputType
import android.widget.EditText
import com.example.vnscreenreader.core.S
import com.example.vnscreenreader.core.Texts
import com.example.vnscreenreader.core.t
import com.example.vnscreenreader.vision.AnswerOutcome
import com.example.vnscreenreader.vision.CloudFailure
import com.example.vnscreenreader.vision.CloudGate
import com.example.vnscreenreader.vision.CloudOutcome
import com.example.vnscreenreader.vision.CloudPolicy
import com.example.vnscreenreader.vision.QuestionRules
import com.example.vnscreenreader.vision.ScenePhrases
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Luồng "mô tả ảnh bằng AI đám mây" và "hỏi thêm về ảnh" dùng chung cho màn hình camera và màn hình nhận ảnh chia sẻ: kiểm [CloudPolicy.gate] (mặc định TẮT),
 * hỏi người dùng (lời giải thích lần đầu, hoặc xác nhận từng lần), gửi, rồi đọc kết quả. Ảnh CHỈ rời máy sau khi người dùng đã bật tính năng VÀ đồng ý ở chính
 * bước này. Mọi hàm gọi từ luồng chính.
 *
 * Ảnh của lần mô tả gần nhất được giữ trong bộ nhớ (chỉ RAM, không ghi tệp) để người dùng hỏi thêm; mất khi màn hình đóng ([release]) hoặc khi có ảnh mới.
 */
internal class CloudFlow(
    private val activity: Activity,
    private val scope: CoroutineScope,
    private val announcer: Announcer,
    /** Nhận câu kết quả để hiển thị/lưu cho nút "đọc lại" (việc đọc đã do luồng này làm). */
    private val onResult: (String) -> Unit,
    /** Gọi khi không có mạng, để màn hình chuyển sang nhận diện trên máy. */
    private val onOffline: () -> Unit = {},
) {
    private val store = CloudSettingsStore(activity)
    private val client = CloudClient()
    private var lastJpeg: ByteArray? = null

    var busy = false
        private set

    fun gate(): CloudGate = CloudPolicy.gate(store.state())

    /** Bỏ ảnh đang giữ để hỏi thêm. Gọi khi màn hình đóng. */
    fun release() {
        lastJpeg = null
    }

    /** Bắt đầu với ảnh JPEG đã thu nhỏ [jpeg] (EXIF đã xóa). */
    fun start(jpeg: ByteArray) {
        if (busy) {
            announcer.say(t(S.CAM_BUSY))
            return
        }
        lastJpeg = jpeg
        when (val decision = gate()) {
            CloudGate.NotReady -> announcer.say(t(S.CLOUD_ERR_NOT_READY))
            CloudGate.Go -> send(jpeg)
            CloudGate.FirstUseNotice, CloudGate.AskThisTime -> confirm(decision == CloudGate.FirstUseNotice) { send(jpeg) }
        }
    }

    /**
     * Hỏi thêm về ảnh vừa mô tả: hộp thoại nhập câu hỏi, nói rõ ảnh sẽ được gửi LẠI cho nhà cung cấp; bấm "Gửi câu hỏi" chính là sự đồng ý cho lần này
     * (vì thế không hỏi xác nhận thêm lần nữa), trừ khi nhà cung cấp đã đổi và chưa đọc lời giải thích lần đầu.
     */
    fun ask() {
        if (busy) {
            announcer.say(t(S.CAM_BUSY))
            return
        }
        if (lastJpeg == null) {
            announcer.say(t(S.CAM_ASK_NO_PHOTO))
            return
        }
        if (gate() == CloudGate.NotReady) {
            announcer.say(t(S.CLOUD_ERR_NOT_READY))
            return
        }
        val input = EditText(activity).apply {
            hint = t(S.CAM_ASK_HINT)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setSingleLine()
            textSize = 18f
            val pad = Ui.dp(activity, 20)
            setPadding(pad, Ui.dp(activity, 12), pad, Ui.dp(activity, 12))
        }
        AlertDialog.Builder(activity)
            .setTitle(t(S.CAM_ASK_TITLE))
            .setMessage(t(S.CAM_ASK_BODY, store.provider.displayName))
            .setView(input)
            .setPositiveButton(t(S.CAM_ASK_SEND)) { _, _ -> submit(input.text.toString()) }
            .setNegativeButton(t(S.UI_CANCEL), null)
            .show()
    }

    private fun submit(raw: String) {
        val question = QuestionRules.sanitize(raw)
        if (question == null) {
            announcer.say(t(S.CAM_ASK_EMPTY))
            return
        }
        val jpeg = lastJpeg
        if (jpeg == null) {
            announcer.say(t(S.CAM_ASK_NO_PHOTO))
            return
        }
        when (gate()) {
            CloudGate.NotReady -> announcer.say(t(S.CLOUD_ERR_NOT_READY))
            CloudGate.FirstUseNotice -> confirm(true) { sendQuestion(jpeg, question) }
            CloudGate.AskThisTime, CloudGate.Go -> sendQuestion(jpeg, question)
        }
    }

    private fun confirm(firstUse: Boolean, onYes: () -> Unit) {
        val provider = store.provider
        AlertDialog.Builder(activity)
            .setTitle(t(if (firstUse) S.CLOUD_FIRST_TITLE else S.CLOUD_CONSENT_TITLE))
            .setMessage(t(if (firstUse) S.CLOUD_FIRST_BODY else S.CLOUD_CONSENT_BODY, provider.displayName))
            .setPositiveButton(t(if (firstUse) S.CLOUD_FIRST_OK else S.CLOUD_CONSENT_SEND)) { _, _ ->
                if (firstUse) store.acknowledgeFirstUse(provider)
                onYes()
            }
            .setNegativeButton(t(S.UI_CANCEL), null)
            .show()
    }

    private fun send(jpeg: ByteArray) {
        busy = true
        announcer.say(t(S.CAM_CLOUD_SENDING, store.provider.displayName))
        scope.launch {
            val outcome = try {
                // Giải mã khóa bằng Keystore ở luồng nền; khóa chỉ sống trong CloudConfig suốt lần gọi này.
                val config = withContext(Dispatchers.IO) { store.config() }
                if (config == null) CloudOutcome.Failure(CloudFailure.NOT_READY) else client.describe(config, jpeg, languageName())
            } finally {
                busy = false
            }
            finish(outcome)
        }
    }

    private fun sendQuestion(jpeg: ByteArray, question: String) {
        busy = true
        announcer.say(t(S.CAM_ASK_SENDING, store.provider.displayName))
        scope.launch {
            val outcome = try {
                val config = withContext(Dispatchers.IO) { store.config() }
                if (config == null) AnswerOutcome.Failure(CloudFailure.NOT_READY) else client.ask(config, jpeg, question, languageName())
            } finally {
                busy = false
            }
            when (outcome) {
                is AnswerOutcome.Success -> {
                    onResult(outcome.text)
                    announcer.say(outcome.text)
                }
                // Hỏi thêm thất bại thì chỉ báo lỗi: không tự chuyển chế độ như lúc mô tả ảnh.
                is AnswerOutcome.Failure -> announcer.say(t(outcome.kind.key))
            }
        }
    }

    private fun finish(outcome: CloudOutcome) {
        when (outcome) {
            is CloudOutcome.Success -> {
                val phrase = ScenePhrases.scene(outcome.scene)
                if (phrase.isBlank()) {
                    announcer.say(t(CloudFailure.EMPTY.key))
                } else {
                    onResult(phrase)
                    announcer.say(phrase)
                }
            }
            is CloudOutcome.Failure -> {
                val offline = outcome.kind == CloudFailure.OFFLINE
                val message = t(outcome.kind.key)
                announcer.say(if (offline) message + ". " + t(S.CAM_CLOUD_OFFLINE_FOLLOW) else message)
                if (offline) onOffline()
            }
        }
    }

    private fun languageName(): String =
        Locale.forLanguageTag(Texts.provider.language).getDisplayLanguage(Locale.ENGLISH).ifBlank { "English" }
}

package com.example.vnscreenreader.camera

import android.content.ContentResolver
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import com.example.vnscreenreader.core.Diag
import com.example.vnscreenreader.core.S
import com.example.vnscreenreader.core.t
import com.example.vnscreenreader.vision.CameraMode
import com.example.vnscreenreader.vision.CloudPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Nhận ảnh người dùng chia sẻ từ ứng dụng khác (Thư viện, Zalo, trình duyệt...) và đọc cho họ: chữ trong ảnh (OCR) và vật thể, hoàn toàn trên máy.
 * Nút "Mô tả bằng AI đám mây" dùng chính luồng của màn hình camera (tắt mặc định, phải bật và đồng ý).
 *
 * Intent do ứng dụng KHÁC gửi nên không tin: chỉ nhận ACTION_SEND với content:// (không file://), kích thước ảnh được đo trước khi giải mã,
 * ảnh quá lớn hoặc hỏng chỉ báo "không đọc được". Ảnh không được lưu lại; EXIF/GPS không bao giờ được gửi đi (nén lại trước khi gửi).
 */
class ShareReceiverActivity : ComponentActivity() {

    private lateinit var resultView: TextView
    private lateinit var announcer: Announcer
    private lateinit var cloud: CloudFlow
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val processor = FrameProcessor()
    private var bitmap: Bitmap? = null
    private var latest: String? = null
    private var working = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildUi())
        cloud = CloudFlow(this, scope, announcer, onResult = { phrase -> showResult(phrase) })
        val uri = extractUri(intent)
        if (uri == null) {
            showResult(t(S.RX_BAD_IMAGE))
            announcer.say(t(S.RX_BAD_IMAGE))
        } else {
            load(uri)
        }
    }

    override fun onDestroy() {
        scope.cancel()
        if (::cloud.isInitialized) cloud.release()
        // Không giải phóng [bitmap] ở đây: tác vụ ML Kit đang chạy có thể còn đọc nó (chúng không hủy giữa chừng). Bộ nhớ ảnh được thu hồi khi không còn ai giữ.
        processor.close()
        super.onDestroy()
    }

    private fun buildUi(): View {
        val pad = Ui.dp(this, 16)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        fun add(view: View) = column.addView(view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = Ui.dp(this@ShareReceiverActivity, 12) })

        add(Ui.text(this, t(S.RX_TITLE), 22f))
        resultView = Ui.text(this, t(S.RX_LOADING), 20f).apply { setTextIsSelectable(true) }
        add(resultView)
        val status = Ui.text(this, "", 16f).apply { setTextColor(0xFFB0B0B0.toInt()) }
        announcer = Announcer(status)
        add(status)
        add(Ui.row(this, Ui.button(this, t(S.CAM_BTN_REPEAT)) { announcer.say(latest ?: t(S.CAM_NONE_YET)) }, Ui.button(this, t(S.CAM_BTN_AI)) { describeWithCloud() }))
        add(Ui.row(this, Ui.button(this, t(S.CAM_BTN_ASK)) { cloud.ask() }, Ui.button(this, t(S.CAM_BTN_AI_SETTINGS)) { startActivity(Intent(this, CloudSettingsActivity::class.java)) }))
        add(Ui.row(this, Ui.button(this, t(S.CAM_BTN_CLOSE)) { finish() }))

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(column)
        }
        Ui.applyInsets(scroll)
        return scroll
    }

    /** Uri ảnh trong intent, hoặc null nếu không phải ảnh chia sẻ hợp lệ. Intent từ ứng dụng khác có thể chứa dữ liệu hỏng: mọi lỗi giải gói đều thành null. */
    private fun extractUri(intent: Intent?): Uri? {
        if (intent == null || intent.action != Intent.ACTION_SEND) return null
        if (intent.type?.startsWith("image/") != true) return null
        val uri = try {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java) ?: intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
        } catch (e: RuntimeException) {
            null
        }
        // Chỉ content://: file:// sẽ cho ứng dụng khác bắt ta đọc tệp nội bộ.
        return uri?.takeIf { it.scheme == ContentResolver.SCHEME_CONTENT }
    }

    private fun load(uri: Uri) {
        working = true
        scope.launch {
            try {
                val decoded = withContext(Dispatchers.IO) { ImageTools.decodeShared(contentResolver, uri) }
                if (decoded == null) {
                    showResult(t(S.RX_BAD_IMAGE))
                    announcer.say(t(S.RX_BAD_IMAGE))
                    return@launch
                }
                bitmap = decoded
                val phrase = describeOnDevice(decoded)
                Diag.log("CAMERA") { "shared image ${decoded.width}x${decoded.height} chars=${phrase.length}" }
                showResult(phrase)
                announcer.say(phrase)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Diag.log("CAMERA") { "shared image failed: ${e.javaClass.simpleName}" }
                showResult(t(S.RX_BAD_IMAGE))
                announcer.say(t(S.RX_BAD_IMAGE))
            } finally {
                working = false
            }
        }
    }

    /** Chữ trong ảnh rồi các vật thể, hoàn toàn trên máy. */
    private suspend fun describeOnDevice(image: Bitmap): String {
        val parts = ArrayList<String>()
        if (!FrameProcessor.textSupported()) {
            parts += t(S.OCR_UNSUPPORTED)
        } else {
            val text = processor.run(image, null, CameraMode.TEXT, null).phrase.trim()
            parts += if (text.isEmpty()) t(S.RX_NO_TEXT) else t(S.CAM_CLOUD_TEXT, text)
        }
        val objects = processor.run(image, null, CameraMode.OBJECT, null).phrase.trim()
        if (objects.isNotEmpty()) parts += objects
        return parts.joinToString(". ") { it.trimEnd('.', ' ') }
    }

    private fun describeWithCloud() {
        val image = bitmap
        if (image == null || working) {
            announcer.say(t(S.CAM_BUSY))
            return
        }
        if (cloud.busy) {
            announcer.say(t(S.CAM_BUSY))
            return
        }
        scope.launch {
            val jpeg = withContext(Dispatchers.Default) { ImageTools.toJpeg(image, CloudPolicy.MAX_EDGE_PX, CloudPolicy.JPEG_QUALITY) }
            if (jpeg == null) announcer.say(t(S.RX_BAD_IMAGE)) else cloud.start(jpeg)
        }
    }

    private fun showResult(phrase: String) {
        latest = phrase
        resultView.text = phrase
    }
}

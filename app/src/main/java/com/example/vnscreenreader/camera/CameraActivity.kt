package com.example.vnscreenreader.camera

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.util.Size
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.example.vnscreenreader.core.Diag
import com.example.vnscreenreader.core.PermissionFeatures
import com.example.vnscreenreader.core.PermissionFlow
import com.example.vnscreenreader.core.PermissionStep
import com.example.vnscreenreader.core.S
import com.example.vnscreenreader.core.t
import com.example.vnscreenreader.vision.CameraMode
import com.example.vnscreenreader.vision.ChangeGate
import com.example.vnscreenreader.vision.CloudGate
import com.example.vnscreenreader.vision.CloudPolicy
import com.example.vnscreenreader.vision.FailureGate
import com.example.vnscreenreader.vision.FrameQuality
import com.example.vnscreenreader.vision.HintGate
import com.example.vnscreenreader.vision.SpeakGate
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Màn hình camera nhận diện cho người khiếm thị. Bốn chế độ chạy liên tục trên khung hình mới nhất, hoàn toàn trên máy (không mạng):
 * đọc chữ (OCR, kèm lời nhắc căn khung), nhận diện vật thể (kèm vị trí trong khung), màu và ánh sáng, quét mã QR/mã vạch. Các nút tùy chọn dùng ảnh chụp thật:
 * mô tả bằng AI đám mây và hỏi thêm về ảnh (chỉ khi người dùng đã bật và đồng ý) và chia sẻ ảnh cho ứng dụng khác.
 *
 * Kết quả được đọc bằng giọng của phiên đọc đang chạy ([com.example.vnscreenreader.service.CameraSpeechBridge]); lời đọc được lọc để không lặp
 * ([SpeakGate], [ChangeGate]) và tạm im khi người dùng đang duyệt các nút. Nhật ký chẩn đoán (thẻ CAMERA) chỉ ghi chế độ, số đo và lỗi, KHÔNG ghi chữ/ảnh.
 */
class CameraActivity : ComponentActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var resultView: TextView
    private lateinit var announcer: Announcer
    private lateinit var cloud: CloudFlow
    private val modeButtons = LinkedHashMap<CameraMode, Button>()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val analysisExecutor: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "camera-analysis") }
    private val ioExecutor: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "camera-io") }
    private val processor = FrameProcessor()
    private val processing = AtomicBoolean(false)
    private val textGate = SpeakGate()
    private val changeGate = ChangeGate()
    private val hintGate = HintGate()
    private val failureGate = FailureGate()

    @Volatile private var mode = CameraMode.TEXT
    @Volatile private var active = false
    @Volatile private var lastStartMs = 0L
    @Volatile private var lux: Float? = null
    @Volatile private var userBusyUntilMs = 0L
    private var latestPhrase: String? = null
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var torchOn = false
    private var capturing = false
    private var sensorManager: SensorManager? = null

    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        afterPermissionDialog(granted)
    }

    private val lightListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            lux = event.values.firstOrNull()
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    private val analyzer = ImageAnalysis.Analyzer { image -> handleFrame(image) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(buildUi())
        sensorManager = getSystemService(SensorManager::class.java)
        cloud = CloudFlow(this, scope, announcer, onResult = ::showCloudResult, onOffline = { setMode(CameraMode.OBJECT, announce = false) })
        refreshModeButtons()
        ensureCameraPermission()
    }

    override fun onResume() {
        super.onResume()
        active = true
        sensorManager?.getDefaultSensor(Sensor.TYPE_LIGHT)?.let { sensorManager?.registerListener(lightListener, it, SensorManager.SENSOR_DELAY_NORMAL) }
    }

    override fun onPause() {
        active = false
        sensorManager?.unregisterListener(lightListener)
        super.onPause()
    }

    override fun onDestroy() {
        active = false
        scope.cancel()
        analysisExecutor.shutdown()
        ioExecutor.shutdown()
        // Tác vụ ML Kit đang chạy (nếu có) tự kết thúc rồi coroutine mới thoát (không hủy giữa chừng), và bitmap chỉ được giải phóng ở đó; đóng bộ nhận dạng ở đây là an toàn.
        processor.close()
        if (::cloud.isInitialized) cloud.release()
        super.onDestroy()
    }

    // ---- Giao diện ----

    private fun buildUi(): View {
        val root = NavAwareLayout(this) { userBusyUntilMs = SystemClock.elapsedRealtime() + USER_QUIET_MS }.apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
        }
        val pad = Ui.dp(this, 12)

        previewView = PreviewView(this).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        root.addView(previewView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 3f))

        resultView = Ui.text(this, t(S.CAM_NONE_YET), 22f).apply { setPadding(pad, pad, pad, pad) }
        val scroll = ScrollView(this).apply { addView(resultView) }
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 2f))

        val status = Ui.text(this, "", 16f).apply {
            setTextColor(0xFFB0B0B0.toInt())
            setPadding(pad, 0, pad, 0)
        }
        announcer = Announcer(status)
        root.addView(status, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // Bốn chế độ xếp hai hàng hai nút để nhãn dài ("Quét mã QR, mã vạch") không bị bóp hẹp.
        val modes = CameraMode.entries.map { m -> Ui.button(this, m.label) { setMode(m) }.also { modeButtons[m] = it } }
        for (pair in modes.chunked(2)) root.addView(Ui.row(this, *pair.toTypedArray()))
        root.addView(
            Ui.row(
                this,
                Ui.button(this, t(S.CAM_BTN_REPEAT)) { repeatLast() },
                Ui.button(this, t(S.CAM_BTN_TORCH)) { toggleTorch() },
            ),
        )
        root.addView(
            Ui.row(
                this,
                Ui.button(this, t(S.CAM_BTN_CAPTURE_AI)) { describeWithCloud() },
                Ui.button(this, t(S.CAM_BTN_ASK)) { cloud.ask() },
            ),
        )
        root.addView(
            Ui.row(
                this,
                Ui.button(this, t(S.CAM_BTN_SHARE)) { sharePhoto() },
                Ui.button(this, t(S.CAM_BTN_AI_SETTINGS)) { startActivity(Intent(this, CloudSettingsActivity::class.java)) },
            ),
        )
        root.addView(Ui.row(this, Ui.button(this, t(S.CAM_BTN_CLOSE)) { finish() }))
        Ui.applyInsets(root)
        return root
    }

    private fun refreshModeButtons() {
        for ((m, button) in modeButtons) {
            val selected = m == mode
            button.isSelected = selected
            button.alpha = if (selected) 1f else 0.7f
            button.stateDescription = if (selected) t(S.CAM_SELECTED) else null
        }
    }

    private fun setMode(newMode: CameraMode, announce: Boolean = true) {
        val changed = newMode != mode
        mode = newMode
        if (changed) {
            textGate.reset()
            changeGate.reset()
            hintGate.reset()
            failureGate.reset()
            latestPhrase = null
            resultView.text = t(S.CAM_NONE_YET)
            lastStartMs = 0L // phân tích khung kế tiếp ngay, không chờ hết nhịp của chế độ cũ
            Diag.log("CAMERA") { "mode=${newMode.name}" }
        }
        refreshModeButtons()
        if (announce) {
            val message = t(S.CAM_MODE_ANNOUNCE, newMode.label)
            announcer.say(
                when {
                    newMode == CameraMode.TEXT && !FrameProcessor.textSupported() -> message + ". " + t(S.OCR_UNSUPPORTED)
                    newMode == CameraMode.CODE -> message + ". " + t(S.CAM_MODE_CODE_HINT)
                    else -> message
                },
            )
        }
    }

    // ---- Quyền camera ----

    private fun ensureCameraPermission() {
        val granted = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        when (val step = PermissionFlow.start(featureEnabled = true, granted = granted, rationale = PermissionFeatures.camera.rationale)) {
            PermissionStep.Proceed -> startCamera()
            is PermissionStep.Explain -> showRationale(step)
            else -> Unit
        }
    }

    private fun showRationale(step: PermissionStep.Explain) {
        AlertDialog.Builder(this)
            .setTitle(t(S.CAM_TITLE))
            .setMessage(t(step.rationale))
            .setPositiveButton(t(S.PERM_CONTINUE)) { _, _ -> permissionLauncher.launch(Manifest.permission.CAMERA) }
            .setNegativeButton(t(S.UI_CANCEL)) { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }

    private fun afterPermissionDialog(granted: Boolean) {
        val step = PermissionFlow.afterSystemDialog(granted, shouldShowRequestPermissionRationale(Manifest.permission.CAMERA))
        if (step == PermissionStep.Proceed) {
            startCamera()
            return
        }
        val message = PermissionFlow.message(step) ?: return finish()
        val dialog = AlertDialog.Builder(this)
            .setMessage(t(message))
            .setNegativeButton(t(S.UI_CANCEL)) { _, _ -> finish() }
            .setOnCancelListener { finish() }
        if (PermissionFlow.offersOpenSettings(step)) {
            dialog.setPositiveButton(t(S.PERM_OPEN_SETTINGS)) { _, _ ->
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
                finish()
            }
        }
        dialog.show()
    }

    // ---- Camera ----

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener(
            {
                val provider = try {
                    future.get()
                } catch (e: Exception) {
                    Diag.log("CAMERA") { "provider failed: ${e.javaClass.simpleName}" }
                    announcer.say(t(S.CAM_UNAVAILABLE))
                    return@addListener
                }
                bindUseCases(provider)
            },
            ContextCompat.getMainExecutor(this),
        )
    }

    private fun selector(size: Size): ResolutionSelector = ResolutionSelector.Builder()
        .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
        .setResolutionStrategy(ResolutionStrategy(size, ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
        .build()

    private fun bindUseCases(provider: ProcessCameraProvider) {
        try {
            val preview = Preview.Builder().setResolutionSelector(selector(Size(1280, 960))).build()
            // Preview chỉ có setSurfaceProvider (không có getter) nên không dùng cú pháp gán thuộc tính của Kotlin.
            preview.setSurfaceProvider(previewView.surfaceProvider)
            val analysis = ImageAnalysis.Builder()
                .setResolutionSelector(selector(Size(1280, 960)))
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
            analysis.setAnalyzer(analysisExecutor, analyzer)
            val capture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .setResolutionSelector(selector(Size(2560, 1920)))
                .build()
            provider.unbindAll()
            camera = provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis, capture)
            imageCapture = capture
            Diag.log("CAMERA") { "bound mode=${mode.name} torch=${camera?.cameraInfo?.hasFlashUnit()}" }
            announcer.say(t(S.CAM_READY, mode.label))
        } catch (e: Exception) {
            // Máy không có camera sau hoặc camera đang bị ứng dụng khác giữ.
            Diag.log("CAMERA") { "bind failed: ${e.javaClass.simpleName}" }
            announcer.say(t(S.CAM_UNAVAILABLE))
        }
    }

    private fun toggleTorch() {
        val cam = camera
        if (cam == null || !cam.cameraInfo.hasFlashUnit()) {
            announcer.say(t(S.CAM_TORCH_NONE))
            return
        }
        torchOn = !torchOn
        cam.cameraControl.enableTorch(torchOn)
        announcer.say(t(if (torchOn) S.CAM_TORCH_ON else S.CAM_TORCH_OFF))
    }

    // ---- Phân tích liên tục ----

    /** Chạy trên luồng phân tích. Chỉ giữ khung mới nhất; khung nào tới khi đang bận hoặc chưa đủ nhịp thì bỏ (đóng ngay để CameraX giao khung kế). */
    private fun handleFrame(image: ImageProxy) {
        val now = SystemClock.elapsedRealtime()
        val frameMode = mode
        if (!active || isFinishing || processing.get() || now - lastStartMs < frameMode.intervalMs) {
            image.close()
            return
        }
        var stats: FrameQuality.Stats? = null
        val bitmap: Bitmap? = try {
            val plane = image.planes[0]
            stats = FrameQuality.analyze(plane.buffer, image.width, image.height, plane.rowStride, plane.pixelStride)
            ImageTools.upright(image.toBitmap(), image.imageInfo.rotationDegrees)
        } catch (e: RuntimeException) {
            Diag.log("CAMERA") { "frame convert failed: ${e.javaClass.simpleName}" }
            null
        } catch (e: OutOfMemoryError) {
            null
        } finally {
            image.close()
        }
        if (bitmap == null) return
        if (!processing.compareAndSet(false, true)) {
            bitmap.recycle()
            return
        }
        lastStartMs = now
        val frameStats = stats
        scope.launch { process(bitmap, frameStats, frameMode) }
    }

    private suspend fun process(frame: Bitmap, stats: FrameQuality.Stats?, frameMode: CameraMode) {
        try {
            val started = SystemClock.elapsedRealtime()
            val outcome = processor.run(frame, stats, frameMode, lux)
            Diag.log("CAMERA") {
                "frame mode=${frameMode.name} ms=${SystemClock.elapsedRealtime() - started} chars=${outcome.phrase.length} " +
                    "hint=${outcome.hint.name} luma=${stats?.meanLuma?.toInt()} sharp=${stats?.sharpness?.toInt()} lux=${lux?.toInt()}"
            }
            failureGate.succeeded()
            deliver(outcome, frameMode)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Diag.log("CAMERA") { "frame failed mode=${frameMode.name} ${e.javaClass.simpleName}" }
            reportFailure(frameMode)
        } catch (e: OutOfMemoryError) {
            Diag.log("CAMERA") { "frame out of memory mode=${frameMode.name}" }
            reportFailure(frameMode)
        } finally {
            // Chỉ giải phóng khung SAU khi mọi tác vụ ML Kit đã xong (chúng không hủy giữa chừng, xem awaitResult).
            frame.recycle()
            processing.set(false)
        }
    }

    /**
     * Bộ nhận dạng hỏng liên tục thì nói MỘT LẦN (xem [FailureGate]); nếu không người khiếm thị chỉ nghe im lặng và tưởng trước ống kính không có gì.
     * Chỉ tính khi khung còn thuộc chế độ đang chọn.
     */
    private fun reportFailure(frameMode: CameraMode) {
        if (frameMode != mode || isFinishing) return
        if (failureGate.failed(frameMode)) announcer.say(t(S.CAM_ENGINE_FAILED), interrupt = false)
    }

    private fun deliver(outcome: FrameOutcome, frameMode: CameraMode) {
        if (frameMode != mode || isFinishing) return
        val phrase = outcome.phrase
        if (phrase.isNotBlank()) {
            latestPhrase = phrase
            resultView.text = phrase
        }
        val now = SystemClock.elapsedRealtime()
        // Người dùng đang duyệt các nút: không chen vào lời đọc tên nút.
        if (now < userBusyUntilMs) return
        val toSpeak = if (frameMode == CameraMode.TEXT) textGate.offer(phrase, now) else changeGate.offer(phrase, now)
        if (toSpeak != null) {
            hintGate.reset()
            announcer.say(toSpeak, interrupt = true)
            return
        }
        val hint = hintGate.offer(outcome.hint, now)?.phrase
        if (hint != null && !announcer.isSpeaking()) announcer.say(hint, interrupt = false)
    }

    private fun repeatLast() {
        announcer.say(latestPhrase ?: t(S.CAM_NONE_YET))
    }

    private fun showCloudResult(phrase: String) {
        latestPhrase = phrase
        resultView.text = phrase
    }

    // ---- Ảnh chụp thật: AI đám mây và chia sẻ ----

    /** Chụp một ảnh đứng thẳng; [onDone] chạy ở luồng chính với null nếu thất bại. Bên nhận chịu trách nhiệm giải phóng ảnh. */
    private fun capturePhoto(onDone: (Bitmap?) -> Unit) {
        val ic = imageCapture
        if (ic == null) {
            announcer.say(t(S.CAM_UNAVAILABLE))
            return
        }
        capturing = true
        announcer.say(t(S.CAM_CAPTURING))
        ic.takePicture(
            ioExecutor,
            object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    val bitmap = try {
                        ImageTools.upright(image.toBitmap(), image.imageInfo.rotationDegrees)
                    } catch (e: RuntimeException) {
                        null
                    } catch (e: OutOfMemoryError) {
                        null
                    } finally {
                        image.close()
                    }
                    runOnUiThread {
                        capturing = false
                        if (isDestroyed) bitmap?.recycle() else onDone(bitmap)
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    Diag.log("CAMERA") { "capture error code=${exception.imageCaptureError}" }
                    runOnUiThread {
                        capturing = false
                        if (!isDestroyed) onDone(null)
                    }
                }
            },
        )
    }

    private fun describeWithCloud() {
        if (capturing || cloud.busy) {
            announcer.say(t(S.CAM_BUSY))
            return
        }
        // Chưa bật hoặc chưa có khóa: báo ngay, không chụp.
        if (cloud.gate() == CloudGate.NotReady) {
            announcer.say(t(S.CLOUD_ERR_NOT_READY))
            return
        }
        capturePhoto { bitmap ->
            if (bitmap == null) {
                announcer.say(t(S.CAM_CAPTURE_FAILED))
                return@capturePhoto
            }
            scope.launch {
                val jpeg = withContext(Dispatchers.Default) {
                    ImageTools.toJpeg(bitmap, CloudPolicy.MAX_EDGE_PX, CloudPolicy.JPEG_QUALITY).also { bitmap.recycle() }
                }
                if (jpeg == null) announcer.say(t(S.CAM_CAPTURE_FAILED)) else cloud.start(jpeg)
            }
        }
    }

    private fun sharePhoto() {
        if (capturing) {
            announcer.say(t(S.CAM_BUSY))
            return
        }
        capturePhoto { bitmap ->
            if (bitmap == null) {
                announcer.say(t(S.CAM_CAPTURE_FAILED))
                return@capturePhoto
            }
            ioExecutor.execute {
                val jpeg = ImageTools.toJpeg(bitmap, ImageTools.SHARE_MAX_EDGE, ImageTools.SHARE_JPEG_QUALITY)
                bitmap.recycle()
                val uri = jpeg?.let { ImageShare.prepare(applicationContext, it) }
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    if (uri == null || !ImageShare.chooser(this, uri, t(S.CAM_SHARE_TITLE))) announcer.say(t(S.CAM_SHARE_FAILED))
                }
            }
        }
    }

    private companion object {
        /** Sau một thao tác duyệt/bấm của người dùng, kết quả quét tự động im lặng chừng này để không cắt ngang lời đọc tên nút. */
        const val USER_QUIET_MS = 3_000L
    }
}

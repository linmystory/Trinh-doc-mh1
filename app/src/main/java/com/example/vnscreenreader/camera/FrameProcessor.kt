package com.example.vnscreenreader.camera

import android.graphics.Bitmap
import com.example.vnscreenreader.ai.BarcodeScannerPort
import com.example.vnscreenreader.ai.ImageDescriptionBuilder
import com.example.vnscreenreader.ai.ImageLabelerPort
import com.example.vnscreenreader.ai.ObjectDetectorPort
import com.example.vnscreenreader.ai.OcrScript
import com.example.vnscreenreader.ai.OcrScripts
import com.example.vnscreenreader.ai.OcrTextFormatter
import com.example.vnscreenreader.ai.TextRecognizerPort
import com.example.vnscreenreader.ai.mlkit.MlKitBarcodeScanner
import com.example.vnscreenreader.ai.mlkit.MlKitImageLabeler
import com.example.vnscreenreader.ai.mlkit.MlKitObjectDetector
import com.example.vnscreenreader.ai.mlkit.MlKitTextRecognizer
import com.example.vnscreenreader.core.Diag
import com.example.vnscreenreader.core.Dictionaries
import com.example.vnscreenreader.core.S
import com.example.vnscreenreader.core.Texts
import com.example.vnscreenreader.core.t
import com.example.vnscreenreader.vision.CameraMode
import com.example.vnscreenreader.vision.CodeReader
import com.example.vnscreenreader.vision.ColorNamer
import com.example.vnscreenreader.vision.CropMath
import com.example.vnscreenreader.vision.FrameQuality
import com.example.vnscreenreader.vision.FramingCoach
import com.example.vnscreenreader.vision.FramingHint
import com.example.vnscreenreader.vision.LightLevel
import com.example.vnscreenreader.vision.PixelBox
import com.example.vnscreenreader.vision.Placement
import com.example.vnscreenreader.vision.SceneObject
import com.example.vnscreenreader.vision.ScenePhrases
import kotlinx.coroutines.CancellationException

/** Kết quả phân tích một khung: [phrase] là câu cần hiện/đọc (rỗng nếu chưa nhận ra gì), [hint] là lời nhắc căn khung. */
class FrameOutcome(val phrase: String, val hint: FramingHint)

/**
 * Phân tích MỘT ảnh theo chế độ (chữ, vật thể, màu, mã QR/mã vạch), hoàn toàn trên máy (mô hình ML Kit đóng gói sẵn, không dùng mạng; riêng bộ phát hiện vật thể: mẫu chính thức ghi
 * "bundled default classifier" còn trang tài liệu có câu ngược lại, chưa kiểm trên máy thật nên bộ phát hiện hỏng thì hạ xuống nhãn cả khung).
 * Gọi tuần tự (mỗi lần một khung); [close] gọi từ luồng
 * chính khi màn hình đóng. Bộ nhận dạng tạo khi cần dùng lần đầu.
 */
class FrameProcessor(
    private val textFactory: (OcrScript) -> TextRecognizerPort = { MlKitTextRecognizer(it) },
    private val detectorFactory: () -> ObjectDetectorPort = { MlKitObjectDetector() },
    private val labelerFactory: () -> ImageLabelerPort = { MlKitImageLabeler() },
    private val barcodeFactory: () -> BarcodeScannerPort = { MlKitBarcodeScanner() },
) : AutoCloseable {

    private var text: TextRecognizerPort? = null
    private var textScript: OcrScript? = null
    private var detector: ObjectDetectorPort? = null
    private var labeler: ImageLabelerPort? = null
    private var barcodes: BarcodeScannerPort? = null
    private val retired = ArrayList<AutoCloseable>()
    private var closed = false

    /** [lux] là độ sáng đo bằng cảm biến ánh sáng (null nếu máy không có); thiếu thì ước lượng từ độ sáng trung bình của khung. */
    suspend fun run(frame: Bitmap, stats: FrameQuality.Stats?, mode: CameraMode, lux: Float?): FrameOutcome {
        val verdict = stats?.let { FrameQuality.verdict(it, mode.expectsDetail) } ?: FrameQuality.Verdict.OK
        return when (mode) {
            CameraMode.TEXT -> readText(frame, verdict)
            CameraMode.OBJECT -> FrameOutcome(describeObjects(frame), qualityHint(verdict))
            CameraMode.COLOR -> FrameOutcome(describeColor(frame, stats, lux), qualityHint(verdict))
            CameraMode.CODE -> FrameOutcome(CodeReader.describe(barcodeScanner().scan(frame)), qualityHint(verdict))
        }
    }

    private suspend fun readText(frame: Bitmap, verdict: FrameQuality.Verdict): FrameOutcome {
        val recognizer = textRecognizer() ?: return FrameOutcome("", FramingHint.NONE)
        val blocks = recognizer.recognize(frame)
        val boxes = blocks.map { PixelBox(it.left, it.top, it.right, it.bottom) }
        return FrameOutcome(
            OcrTextFormatter.format(blocks, MAX_TEXT_CHARS),
            FramingCoach.forText(boxes, frame.width, frame.height, verdict),
        )
    }

    /**
     * Phát hiện vật thể (ML Kit chỉ cho vị trí) rồi gọi tên từng vật bằng bộ gán nhãn 400 nhãn trên vùng cắt quanh nó. Nhãn chưa có bản dịch KHÔNG được đọc
     * thô (giọng đọc sẽ phát âm sai), giống [ImageDescriptionBuilder]. Không vật nào gọi tên được thì dùng nhãn cả khung, kèm lời dè dặt "có thể là".
     */
    private suspend fun describeObjects(frame: Bitmap): String {
        val w = frame.width
        val h = frame.height
        val dictionary = Dictionaries.current()
        val detected = try {
            objectDetector().detect(frame)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Bộ phát hiện chạy không được (mô hình chưa sẵn sàng, thiếu thư viện gốc...): bộ gán nhãn vẫn gọi tên được cả khung thay vì để người dùng im lặng.
            Diag.log("CAMERA") { "detector unavailable: ${e.javaClass.simpleName}" }
            emptyList()
        }
        val boxes = detected
            .map { PixelBox(it.left, it.top, it.right, it.bottom) }
            .filter { CropMath.isSignificant(it, w, h) }
            .sortedByDescending { it.area }
            .take(MAX_OBJECTS)
        val items = ArrayList<SceneObject>()
        for (box in boxes) {
            val crop = CropMath.paddedCrop(box, w, h) ?: continue
            val piece = Bitmap.createBitmap(frame, crop.left, crop.top, crop.right - crop.left, crop.bottom - crop.top)
            try {
                val name = imageLabeler().label(piece)
                    .filter { it.confidence >= MIN_CROP_CONFIDENCE }
                    .sortedByDescending { it.confidence }
                    .firstNotNullOfOrNull { dictionary.imageLabel(it.text) }
                    ?: continue
                val where = Placement.ofBox(box.left.toFloat(), box.top.toFloat(), box.right.toFloat(), box.bottom.toFloat(), w.toFloat(), h.toFloat())
                items += SceneObject(name, where)
            } finally {
                // createBitmap có thể trả chính khung gốc (khi vùng cắt phủ kín ảnh): không được giải phóng nó ở đây.
                if (piece !== frame) piece.recycle()
            }
        }
        val named = items.distinctBy { it.name to it.placement }
        if (named.isNotEmpty()) return ScenePhrases.objectsSentence(named)
        val whole = imageLabeler().label(frame)
            .filter { it.confidence >= ImageDescriptionBuilder.DEFAULT_MIN_CONFIDENCE }
            .sortedByDescending { it.confidence }
            .mapNotNull { dictionary.imageLabel(it.text) }
            .distinct()
            .take(WHOLE_FRAME_LABELS)
        return if (whole.isEmpty()) "" else t(S.IMG_MAY_BE, whole.joinToString(", "))
    }

    /** Màu trung bình của vùng giữa khung (người dùng hướng điện thoại vào vật cần biết màu) và mức sáng. */
    private fun describeColor(frame: Bitmap, stats: FrameQuality.Stats?, lux: Float?): String {
        val w = frame.width
        val h = frame.height
        if (w < 1 || h < 1) return ""
        val side = (minOf(w, h) * CENTER_FRACTION).toInt().coerceIn(1, minOf(w, h))
        val pixels = IntArray(side * side)
        frame.getPixels(pixels, 0, side, (w - side) / 2, (h - side) / 2, side, side)
        val rgb = ColorNamer.averageRgb(pixels) ?: return ""
        val light = lux?.let { LightLevel.fromLux(it) } ?: stats?.let { LightLevel.fromMeanLuma(it.meanLuma) }
        return ScenePhrases.colorAndLight(ColorNamer.nameOfPacked(rgb), light)
    }

    private fun qualityHint(verdict: FrameQuality.Verdict): FramingHint = when (verdict) {
        FrameQuality.Verdict.TOO_DARK -> FramingHint.TOO_DARK
        FrameQuality.Verdict.TOO_BRIGHT -> FramingHint.TOO_BRIGHT
        else -> FramingHint.NONE
    }

    @Synchronized
    private fun textRecognizer(): TextRecognizerPort? {
        if (closed) return null
        val script = OcrScripts.forLanguage(Texts.provider.language)
        if (script == OcrScript.UNSUPPORTED) return null
        if (textScript != script) {
            // Có thể đang được một tác vụ ML Kit chưa xong dùng: đóng muộn ở close(), không đóng ngay.
            text?.let { retired.add(it) }
            text = textFactory(script)
            textScript = script
        }
        return text
    }

    @Synchronized
    private fun objectDetector(): ObjectDetectorPort = detector ?: detectorFactory().also { detector = it }

    @Synchronized
    private fun imageLabeler(): ImageLabelerPort = labeler ?: labelerFactory().also { labeler = it }

    @Synchronized
    private fun barcodeScanner(): BarcodeScannerPort = barcodes ?: barcodeFactory().also { barcodes = it }

    @Synchronized
    override fun close() {
        closed = true
        runCatching { text?.close() }
        retired.forEach { runCatching { it.close() } }
        retired.clear()
        runCatching { detector?.close() }
        runCatching { labeler?.close() }
        runCatching { barcodes?.close() }
        text = null
        detector = null
        labeler = null
        barcodes = null
    }

    companion object {
        const val MAX_TEXT_CHARS = 1_200
        const val MAX_OBJECTS = 5
        const val WHOLE_FRAME_LABELS = 3
        /** Vùng cắt của một vật nhỏ và nhiều nền, nhãn hay kém tin cậy hơn ảnh cả khung: ngưỡng thấp hơn mặc định (0,6). */
        const val MIN_CROP_CONFIDENCE = 0.5f
        const val CENTER_FRACTION = 0.2

        /** Ngôn ngữ ứng dụng có mô hình OCR gói sẵn không (xem [OcrScripts]). */
        fun textSupported(): Boolean = OcrScripts.forLanguage(Texts.provider.language) != OcrScript.UNSUPPORTED
    }
}

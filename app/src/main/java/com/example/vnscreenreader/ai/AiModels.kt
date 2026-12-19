package com.example.vnscreenreader.ai

/** Một khối chữ do OCR nhận ra, tọa độ theo pixel ảnh (gốc ở góc trên trái). */
data class OcrBlock(
    val text: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    /** Độ tin cậy 0..1 của dòng chữ (null nếu bộ nhận dạng không cung cấp). */
    val confidence: Float? = null,
) {
    val centerY: Int get() = (top + bottom) / 2
    val height: Int get() = (bottom - top).coerceAtLeast(1)
}

/** Một nhãn do bộ phân loại ảnh trả về (văn bản tiếng Anh gốc, độ tin cậy 0..1). */
data class LabelScore(val text: String, val confidence: Float)

/** Cổng OCR: tách khỏi ML Kit để logic dùng nó kiểm thử được mà không cần thư viện Android. */
interface TextRecognizerPort : AutoCloseable {
    suspend fun recognize(image: android.graphics.Bitmap): List<OcrBlock>
}

/** Một vật thể do bộ phát hiện tìm thấy: hộp theo điểm ảnh của ảnh đầu vào (chưa có tên; tên lấy từ bộ gán nhãn trên vùng cắt). */
data class DetectedBox(val left: Int, val top: Int, val right: Int, val bottom: Int)

/** Cổng phát hiện vật thể trên thiết bị (chỉ trả về vị trí). */
interface ObjectDetectorPort : AutoCloseable {
    suspend fun detect(image: android.graphics.Bitmap): List<DetectedBox>
}

/** Cổng gán nhãn ảnh trên thiết bị. */
interface ImageLabelerPort : AutoCloseable {
    suspend fun label(image: android.graphics.Bitmap): List<LabelScore>
}

/** Cổng quét mã QR/mã vạch trên máy (ML Kit Barcode đóng gói sẵn, không dùng mạng). Trả mọi mã tìm thấy trong ảnh. */
interface BarcodeScannerPort : AutoCloseable {
    suspend fun scan(image: android.graphics.Bitmap): List<com.example.vnscreenreader.vision.ScannedCode>
}

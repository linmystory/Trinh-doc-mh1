package com.example.vnscreenreader.ai.mlkit

import android.graphics.Bitmap
import com.example.vnscreenreader.ai.BarcodeScannerPort
import com.example.vnscreenreader.vision.CodeFormat
import com.example.vnscreenreader.vision.CodeType
import com.example.vnscreenreader.vision.ScannedCode
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Quét mã QR và mã vạch bằng ML Kit Barcode ĐÓNG GÓI SẴN trong APK (`com.google.mlkit:barcode-scanning`, không tải thêm, không dùng mạng).
 * Mặc định của `BarcodeScanning.getClient()` là mọi định dạng. Chỉ lấy chuỗi thô, chuỗi hiển thị, định dạng và loại; phần hiểu nội dung nằm ở
 * `vision/CodeReader` (thuần Kotlin, có kiểm thử). Các hằng số đổi sang kiểu của ứng dụng bằng CHÍNH hằng của thư viện nên không thể lệch số.
 */
class MlKitBarcodeScanner : BarcodeScannerPort {
    private val client = BarcodeScanning.getClient()

    override suspend fun scan(image: Bitmap): List<ScannedCode> {
        val codes = client.process(InputImage.fromBitmap(image, 0)).awaitResult()
        currentCoroutineContext().ensureActive()
        return codes.map { ScannedCode(formatOf(it.format), typeOf(it.valueType), it.rawValue, it.displayValue) }
    }

    override fun close() = client.close()

    private fun formatOf(format: Int): CodeFormat = when (format) {
        Barcode.FORMAT_QR_CODE -> CodeFormat.QR
        Barcode.FORMAT_AZTEC -> CodeFormat.AZTEC
        Barcode.FORMAT_DATA_MATRIX -> CodeFormat.DATA_MATRIX
        Barcode.FORMAT_PDF417 -> CodeFormat.PDF417
        Barcode.FORMAT_CODE_128 -> CodeFormat.CODE_128
        Barcode.FORMAT_CODE_39 -> CodeFormat.CODE_39
        Barcode.FORMAT_CODE_93 -> CodeFormat.CODE_93
        Barcode.FORMAT_CODABAR -> CodeFormat.CODABAR
        Barcode.FORMAT_ITF -> CodeFormat.ITF
        Barcode.FORMAT_EAN_13 -> CodeFormat.EAN_13
        Barcode.FORMAT_EAN_8 -> CodeFormat.EAN_8
        Barcode.FORMAT_UPC_A -> CodeFormat.UPC_A
        Barcode.FORMAT_UPC_E -> CodeFormat.UPC_E
        else -> CodeFormat.UNKNOWN
    }

    private fun typeOf(type: Int): CodeType = when (type) {
        Barcode.TYPE_URL -> CodeType.URL
        Barcode.TYPE_WIFI -> CodeType.WIFI
        Barcode.TYPE_PHONE -> CodeType.PHONE
        Barcode.TYPE_EMAIL -> CodeType.EMAIL
        Barcode.TYPE_SMS -> CodeType.SMS
        Barcode.TYPE_GEO -> CodeType.GEO
        Barcode.TYPE_CONTACT_INFO -> CodeType.CONTACT
        Barcode.TYPE_CALENDAR_EVENT -> CodeType.EVENT
        Barcode.TYPE_PRODUCT -> CodeType.PRODUCT
        Barcode.TYPE_ISBN -> CodeType.ISBN
        Barcode.TYPE_TEXT -> CodeType.TEXT
        Barcode.TYPE_DRIVER_LICENSE -> CodeType.LICENSE
        else -> CodeType.UNKNOWN
    }
}

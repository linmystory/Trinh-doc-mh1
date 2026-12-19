package com.example.vnscreenreader.vision

import java.nio.ByteBuffer

/**
 * Đo nhanh chất lượng một khung hình từ mặt phẳng Y (độ sáng) của ảnh YUV: độ sáng trung bình và độ nét (phương sai của
 * toán tử Laplace). Chỉ lấy mẫu thưa (mỗi [SAMPLE_STEP] điểm) nên tốn cỡ vài chục nghìn phép đọc cho khung 640x480.
 * Các ngưỡng là giá trị ban đầu CHƯA hiệu chỉnh trên máy thật: nhật ký chẩn đoán (thẻ CAMERA) ghi số đo để chỉnh ở bản sau.
 */
object FrameQuality {
    const val DARK_MEAN = 40f
    const val BRIGHT_MEAN = 215f
    const val BLUR_VARIANCE = 40f
    const val SAMPLE_STEP = 4

    data class Stats(val meanLuma: Float, val sharpness: Float)

    enum class Verdict { OK, TOO_DARK, TOO_BRIGHT, BLURRY }

    /**
     * @param luma mặt phẳng Y; điểm (x, y) nằm ở chỉ số `y * rowStride + x * pixelStride`
     * @return null nếu kích thước/bước nhảy không hợp lệ hoặc bộ đệm ngắn hơn cần thiết (không bao giờ ném lỗi tràn chỉ số)
     */
    fun analyze(luma: ByteBuffer, width: Int, height: Int, rowStride: Int, pixelStride: Int = 1, step: Int = SAMPLE_STEP): Stats? {
        if (width < 8 || height < 8 || step < 1 || pixelStride < 1) return null
        if (rowStride.toLong() < width.toLong() * pixelStride) return null
        val last = (height - 1).toLong() * rowStride + (width - 1).toLong() * pixelStride
        if (last >= luma.limit()) return null

        var n = 0L
        var sum = 0L
        var lapSum = 0L
        var lapSq = 0L
        var y = 1
        while (y < height - 1) {
            val row = y * rowStride
            var x = 1
            while (x < width - 1) {
                val i = row + x * pixelStride
                val c = luma.get(i).toInt() and 0xFF
                val l = luma.get(i - pixelStride).toInt() and 0xFF
                val r = luma.get(i + pixelStride).toInt() and 0xFF
                val u = luma.get(i - rowStride).toInt() and 0xFF
                val d = luma.get(i + rowStride).toInt() and 0xFF
                val lap = 4 * c - l - r - u - d
                sum += c
                lapSum += lap
                lapSq += lap.toLong() * lap
                n++
                x += step
            }
            y += step
        }
        if (n == 0L) return null
        val lapMean = lapSum.toDouble() / n
        val variance = (lapSq.toDouble() / n - lapMean * lapMean).coerceAtLeast(0.0)
        return Stats((sum.toDouble() / n).toFloat(), variance.toFloat())
    }

    /** [expectDetail]: chế độ đọc chữ mong có nhiều chi tiết, nên mới coi độ nét thấp là "mờ" (tường trơn không phải ảnh mờ). */
    fun verdict(stats: Stats, expectDetail: Boolean): Verdict = when {
        stats.meanLuma < DARK_MEAN -> Verdict.TOO_DARK
        stats.meanLuma > BRIGHT_MEAN -> Verdict.TOO_BRIGHT
        expectDetail && stats.sharpness < BLUR_VARIANCE -> Verdict.BLURRY
        else -> Verdict.OK
    }
}

package com.example.vnscreenreader.camera

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.media.ExifInterface
import android.net.Uri
import com.example.vnscreenreader.vision.ExifRotation
import com.example.vnscreenreader.vision.ImageScaler
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

/** Xử lý ảnh bằng Bitmap: giải mã an toàn bộ nhớ, xoay thẳng, nén JPEG (nén lại nên mất sạch EXIF/GPS). Mọi hàm chặn luồng: gọi từ luồng nền. */
internal object ImageTools {
    /** Cạnh dài tối thiểu khi giải mã ảnh được chia sẻ: đủ nét để đọc chữ nhỏ, không tốn bộ nhớ vô ích. */
    const val SHARED_MIN_EDGE = 2_560

    /** Chất lượng JPEG khi chia sẻ ảnh cho ứng dụng khác (cao hơn bản gửi đám mây vì người nhận có thể cần ảnh đẹp). */
    const val SHARE_JPEG_QUALITY = 90
    const val SHARE_MAX_EDGE = 2_560

    /**
     * Đọc ảnh từ [uri] (content://, do ứng dụng khác chia sẻ nên KHÔNG tin kích thước): đo kích thước trước (chặn ảnh bom giải nén), giải mã thu nhỏ,
     * rồi xoay thẳng theo EXIF. Mở luồng nhiều lần vì BitmapFactory không tua lại được. null nếu không đọc được.
     */
    fun decodeShared(resolver: ContentResolver, uri: Uri): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) } ?: return null
            if (!ImageScaler.decodable(bounds.outWidth, bounds.outHeight)) return null
            val options = BitmapFactory.Options().apply {
                inSampleSize = ImageScaler.sampleSize(bounds.outWidth, bounds.outHeight, SHARED_MIN_EDGE)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) } ?: return null
            val transform = resolver.openInputStream(uri)?.use { exifTransform(it) } ?: ExifRotation.IDENTITY
            applyTransform(decoded, transform)
        } catch (e: IOException) {
            null
        } catch (e: SecurityException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        } catch (e: OutOfMemoryError) {
            null // ảnh quá lớn so với bộ nhớ còn lại: báo "không đọc được" thay vì sập ứng dụng
        }
    }

    private fun exifTransform(input: InputStream): ExifRotation.Transform = try {
        ExifRotation.transform(ExifInterface(input).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL))
    } catch (e: IOException) {
        ExifRotation.IDENTITY
    }

    /** Xoay ảnh [degrees] độ thuận chiều (giá trị CameraX `rotationDegrees`) để ảnh đứng thẳng; trả ảnh mới và giải phóng ảnh cũ. */
    fun upright(src: Bitmap, degrees: Int): Bitmap = applyTransform(src, ExifRotation.Transform(((degrees % 360) + 360) % 360, false))

    /** Áp dụng "lật ngang rồi xoay" lên [src]; trả chính [src] nếu không cần đổi, ngược lại trả ảnh mới và giải phóng [src]. */
    fun applyTransform(src: Bitmap, transform: ExifRotation.Transform): Bitmap {
        if (transform.isIdentity) return src
        val matrix = Matrix()
        if (transform.flipHorizontal) matrix.postScale(-1f, 1f)
        if (transform.degrees != 0) matrix.postRotate(transform.degrees.toFloat())
        val out = Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true)
        if (out !== src) src.recycle()
        return out
    }

    /** Thu nhỏ (không phóng to) cho cạnh dài không quá [maxEdge] rồi nén JPEG. Nén lại nên EXIF/GPS bị xóa hoàn toàn. null nếu không nén được. */
    fun toJpeg(src: Bitmap, maxEdge: Int, quality: Int): ByteArray? {
        return try {
            val (w, h) = ImageScaler.targetSize(src.width, src.height, maxEdge)
            val scaled = if (w == src.width && h == src.height) src else Bitmap.createScaledBitmap(src, w, h, true)
            try {
                val out = ByteArrayOutputStream(64 * 1024)
                if (scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)) out.toByteArray() else null
            } finally {
                if (scaled !== src) scaled.recycle()
            }
        } catch (e: OutOfMemoryError) {
            null
        }
    }

    /** Ảnh tổng hợp nhỏ (không chứa dữ liệu người dùng) cho nút "Kiểm tra kết nối". */
    fun syntheticJpeg(): ByteArray? {
        val bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        return try {
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.LTGRAY)
            val paint = Paint().apply { color = Color.RED; isAntiAlias = true }
            canvas.drawCircle(48f, 48f, 28f, paint)
            toJpeg(bitmap, 96, 80)
        } finally {
            bitmap.recycle()
        }
    }
}

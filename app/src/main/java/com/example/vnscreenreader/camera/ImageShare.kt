package com.example.vnscreenreader.camera

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.example.vnscreenreader.core.Diag
import com.example.vnscreenreader.vision.ShareFiles
import java.io.File
import java.io.IOException

/**
 * Chia sẻ ảnh vừa chụp cho ứng dụng khác (ví dụ ứng dụng AI mô tả ảnh người dùng đã cài) qua FileProvider + hộp chọn của hệ thống: người dùng tự chọn
 * ứng dụng nhận, ứng dụng này không biết và không gửi gì ra mạng. Tệp tạm nằm ở cache (hệ thống tự dọn khi thiếu chỗ), thêm một lần dọn riêng sau 1 giờ,
 * chỉ xóa tệp đúng mẫu tên của mình ([ShareFiles.isOurs]).
 */
internal object ImageShare {
    /** Hậu tố của authority khai báo trong manifest (`${applicationId}.camerashare`). */
    const val AUTHORITY_SUFFIX = ".camerashare"

    fun authority(context: Context): String = context.packageName + AUTHORITY_SUFFIX

    /** Ghi [jpeg] vào tệp tạm và trả Uri chia sẻ được; null nếu không ghi được. Chặn luồng: gọi từ luồng nền. */
    fun prepare(context: Context, jpeg: ByteArray): Uri? {
        return try {
            val dir = File(context.cacheDir, ShareFiles.DIR)
            if (!dir.isDirectory && !dir.mkdirs()) return null
            cleanup(dir)
            val file = File(dir, ShareFiles.fileName(System.currentTimeMillis()))
            file.writeBytes(jpeg)
            FileProvider.getUriForFile(context, authority(context), file)
        } catch (e: IOException) {
            Diag.log("CAMERA") { "share prepare failed: ${e.javaClass.simpleName}" }
            null
        } catch (e: IllegalArgumentException) {
            Diag.log("CAMERA") { "share uri failed: ${e.javaClass.simpleName}" }
            null
        }
    }

    /** Mở hộp chọn ứng dụng nhận ảnh. @return false nếu không mở được. Gọi từ luồng chính. */
    fun chooser(activity: Activity, uri: Uri, title: String): Boolean {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "image/jpeg"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return try {
            activity.startActivity(Intent.createChooser(send, title))
            true
        } catch (e: android.content.ActivityNotFoundException) {
            false
        }
    }

    private fun cleanup(dir: File) {
        val now = System.currentTimeMillis()
        dir.listFiles()?.forEach { f ->
            if (f.isFile && ShareFiles.isOurs(f.name) && ShareFiles.isStale(now, f.lastModified())) f.delete()
        }
    }
}

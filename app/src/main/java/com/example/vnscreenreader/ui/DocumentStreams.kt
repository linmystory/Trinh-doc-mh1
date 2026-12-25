package com.example.vnscreenreader.ui

import android.content.Context
import android.net.Uri
import java.io.OutputStream

/**
 * Mở tệp người dùng chọn qua hộp thoại của hệ thống để GHI ĐÈ. Chế độ "w" không bảo đảm cắt bỏ nội dung cũ (xem ContentResolver.openOutputStream):
 * ghi đè lên tệp dài hơn có thể để sót đuôi và làm hỏng zip/bản sao lưu. Ưu tiên "wt"; nhà cung cấp tệp nào không nhận "wt" thì quay về "w".
 */
internal fun openForOverwrite(context: Context, uri: Uri): OutputStream? = try {
    context.contentResolver.openOutputStream(uri, "wt")
} catch (e: Exception) {
    context.contentResolver.openOutputStream(uri, "w")
}

package com.example.vnscreenreader.vision

import com.example.vnscreenreader.core.S
import com.example.vnscreenreader.core.t

/**
 * Chế độ của màn hình camera. Cả bốn chạy liên tục trên khung hình mới nhất, mỗi chế độ có nhịp phân tích riêng
 * ([intervalMs]) để tiết kiệm pin: chữ cần nhanh hơn vật thể (vật thể chạy hai mô hình). Thứ tự khai báo là thứ tự nút và chỉ số lưu, nên chế độ mới
 * luôn thêm vào CUỐI.
 */
enum class CameraMode(val labelKey: S, val intervalMs: Long, val expectsDetail: Boolean) {
    TEXT(S.CAM_MODE_TEXT, 700, true),
    OBJECT(S.CAM_MODE_OBJECT, 1_500, false),
    COLOR(S.CAM_MODE_COLOR, 600, false),

    /** Quét mã QR và mã vạch (ML Kit Barcode, trên máy). Mã cần ảnh nét như chữ. */
    CODE(S.CAM_MODE_CODE, 600, true);

    val label: String get() = t(labelKey)

    companion object {
        /** Chế độ theo chỉ số lưu/khôi phục; giá trị lạ về [TEXT]. */
        fun fromOrdinal(ordinal: Int): CameraMode = entries.getOrNull(ordinal) ?: TEXT
    }
}

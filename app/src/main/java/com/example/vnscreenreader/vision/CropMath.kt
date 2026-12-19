package com.example.vnscreenreader.vision

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Tính vùng cắt quanh vật thể để gán nhãn: bộ phát hiện chỉ cho hộp, tên vật thể do bộ gán nhãn quyết định trên vùng cắt. Cắt dư một chút
 * ([padFraction]) để vật không bị mất rìa, và không bao giờ nhỏ hơn [minEdge] điểm ảnh mỗi cạnh (vùng quá nhỏ cho nhãn bậy) nếu ảnh đủ lớn.
 */
object CropMath {

    /**
     * @return vùng cắt nằm gọn trong ảnh `[0,width]x[0,height]`, hoặc null nếu hộp rỗng/nằm ngoài ảnh/ảnh không hợp lệ.
     * Thuần số học, O(1).
     */
    fun paddedCrop(box: PixelBox, width: Int, height: Int, padFraction: Double = 0.12, minEdge: Int = 64): PixelBox? {
        if (width <= 0 || height <= 0) return null
        // Kẹp hộp vào ảnh trước: mô hình đôi khi trả hộp tràn ra ngoài vài điểm ảnh.
        val l = max(0, box.left)
        val t = max(0, box.top)
        val r = min(width, box.right)
        val b = min(height, box.bottom)
        if (r <= l || b <= t) return null
        val padX = ((r - l) * padFraction.coerceIn(0.0, 1.0)).roundToInt()
        val padY = ((b - t) * padFraction.coerceIn(0.0, 1.0)).roundToInt()
        val (left, right) = grow(l - padX, r + padX, width, minEdge)
        val (top, bottom) = grow(t - padY, b + padY, height, minEdge)
        return PixelBox(left, top, right, bottom)
    }

    /** Mở rộng đoạn [lo, hi) quanh tâm cho đủ [minEdge] rồi kẹp vào `[0, limit]`; kẹp xong mà thiếu thì dịch đoạn vào trong ảnh. */
    private fun grow(lo: Int, hi: Int, limit: Int, minEdge: Int): Pair<Int, Int> {
        var a = lo
        var b = hi
        val want = min(minEdge.coerceAtLeast(1), limit)
        if (b - a < want) {
            val mid = (a + b) / 2
            a = mid - want / 2
            b = a + want
        }
        if (a < 0) {
            b -= a
            a = 0
        }
        if (b > limit) {
            a -= b - limit
            b = limit
        }
        return max(0, a) to min(limit, b)
    }

    /** Hộp có đủ lớn để đáng đọc không: chiếm ít nhất [minFraction] diện tích khung (bỏ nhiễu vài điểm ảnh). */
    fun isSignificant(box: PixelBox, width: Int, height: Int, minFraction: Double = 0.02): Boolean {
        if (width <= 0 || height <= 0) return false
        return box.area >= (width.toLong() * height * minFraction).toLong().coerceAtLeast(1)
    }
}

package com.example.vnscreenreader.vision

import com.example.vnscreenreader.core.S
import com.example.vnscreenreader.core.t
import java.util.Locale

/**
 * Ô trong lưới 3x3 của khung hình: dùng để nói "ở đâu" cho người không nhìn được. Thuần Kotlin (không dùng kiểu Android)
 * nên kiểm thử được bằng JVM. Tọa độ ngoài khung được kẹp vào biên, đầu vào không hợp lệ (NaN, kích thước <= 0) trả về null.
 */
enum class Placement(val key: S) {
    TOP_LEFT(S.CAM_POS_TL), TOP(S.CAM_POS_T), TOP_RIGHT(S.CAM_POS_TR),
    LEFT(S.CAM_POS_L), CENTER(S.CAM_POS_C), RIGHT(S.CAM_POS_R),
    BOTTOM_LEFT(S.CAM_POS_BL), BOTTOM(S.CAM_POS_B), BOTTOM_RIGHT(S.CAM_POS_BR);

    /** Cụm từ theo ngôn ngữ hiện hành, ví dụ "phía trên bên trái". */
    val phrase: String get() = t(key)

    companion object {
        private const val THIRD = 1f / 3f

        /** Ô chứa điểm ([x], [y]) trong khung [width] x [height]. */
        fun ofPoint(x: Float, y: Float, width: Float, height: Float): Placement? {
            if (!(width > 0f) || !(height > 0f) || x.isNaN() || y.isNaN()) return null
            return entries[band(y / height) * 3 + band(x / width)]
        }

        /** Ô chứa tâm của hộp. Hộp ngược (right < left hoặc bottom < top) bị từ chối. */
        fun ofBox(left: Float, top: Float, right: Float, bottom: Float, width: Float, height: Float): Placement? {
            if (!(right >= left) || !(bottom >= top)) return null
            return ofPoint((left + right) / 2f, (top + bottom) / 2f, width, height)
        }

        /** Hộp `[ymin, xmin, ymax, xmax]` chuẩn hóa 0..1000 (định dạng `box_2d` của Gemini). */
        fun ofBox1000(ymin: Double, xmin: Double, ymax: Double, xmax: Double): Placement? {
            if (listOf(ymin, xmin, ymax, xmax).any { it.isNaN() || it.isInfinite() }) return null
            if (ymax < ymin || xmax < xmin) return null
            val cx = ((xmin + xmax) / 2.0).coerceIn(0.0, 1000.0).toFloat()
            val cy = ((ymin + ymax) / 2.0).coerceIn(0.0, 1000.0).toFloat()
            return ofPoint(cx, cy, 1000f, 1000f)
        }

        /** Từ khóa vị trí do mô hình trả về ("top-left", "center"...); null nếu không thuộc tập đóng này. */
        fun fromWord(word: String?): Placement? =
            when (word?.trim()?.lowercase(Locale.ROOT)?.replace('_', '-')?.replace(' ', '-')) {
                "top-left" -> TOP_LEFT
                "top", "top-center", "top-middle" -> TOP
                "top-right" -> TOP_RIGHT
                "left", "middle-left", "center-left" -> LEFT
                "center", "middle", "centre", "center-center" -> CENTER
                "right", "middle-right", "center-right" -> RIGHT
                "bottom-left" -> BOTTOM_LEFT
                "bottom", "bottom-center", "bottom-middle" -> BOTTOM
                "bottom-right" -> BOTTOM_RIGHT
                else -> null
            }

        private fun band(f: Float): Int = when {
            f < THIRD -> 0
            f < 2 * THIRD -> 1
            else -> 2
        }
    }
}

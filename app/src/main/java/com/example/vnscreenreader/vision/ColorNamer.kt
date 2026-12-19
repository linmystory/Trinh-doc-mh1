package com.example.vnscreenreader.vision

import com.example.vnscreenreader.core.S
import com.example.vnscreenreader.core.t
import kotlin.math.max
import kotlin.math.min

enum class BaseColor(val key: S) {
    BLACK(S.CAM_COL_BLACK), WHITE(S.CAM_COL_WHITE), GRAY(S.CAM_COL_GRAY), RED(S.CAM_COL_RED), ORANGE(S.CAM_COL_ORANGE),
    YELLOW(S.CAM_COL_YELLOW), GREEN(S.CAM_COL_GREEN), TEAL(S.CAM_COL_TEAL), BLUE(S.CAM_COL_BLUE), PURPLE(S.CAM_COL_PURPLE),
    PINK(S.CAM_COL_PINK), BROWN(S.CAM_COL_BROWN),
}

enum class Shade { NORMAL, LIGHT, DARK }

data class NamedColor(val base: BaseColor, val shade: Shade) {
    /** Tên màu theo ngôn ngữ hiện hành, kèm "nhạt"/"đậm" khi có. */
    fun phrase(): String = when (shade) {
        Shade.NORMAL -> t(base.key)
        Shade.LIGHT -> t(S.CAM_COL_LIGHT, t(base.key))
        Shade.DARK -> t(S.CAM_COL_DARK, t(base.key))
    }
}

/** Gọi tên màu từ giá trị RGB qua không gian HSV. Ngưỡng là kinh nghiệm, chưa hiệu chỉnh với ánh sáng thật. */
object ColorNamer {

    fun name(r: Int, g: Int, b: Int): NamedColor {
        val rr = r.coerceIn(0, 255)
        val gg = g.coerceIn(0, 255)
        val bb = b.coerceIn(0, 255)
        val hi = max(rr, max(gg, bb))
        val lo = min(rr, min(gg, bb))
        val v = hi / 255f
        val s = if (hi == 0) 0f else (hi - lo).toFloat() / hi
        if (v < 0.14f) return NamedColor(BaseColor.BLACK, Shade.NORMAL)
        if (s < 0.12f) {
            return when {
                v >= 0.90f -> NamedColor(BaseColor.WHITE, Shade.NORMAL)
                v < 0.38f -> NamedColor(BaseColor.GRAY, Shade.DARK)
                v >= 0.72f -> NamedColor(BaseColor.GRAY, Shade.LIGHT)
                else -> NamedColor(BaseColor.GRAY, Shade.NORMAL)
            }
        }
        val hue = hue(rr, gg, bb, hi, lo)
        var base = when {
            hue < 15f || hue >= 345f -> BaseColor.RED
            hue < 40f -> BaseColor.ORANGE
            hue < 70f -> BaseColor.YELLOW
            hue < 165f -> BaseColor.GREEN
            hue < 190f -> BaseColor.TEAL
            hue < 260f -> BaseColor.BLUE
            hue < 320f -> BaseColor.PURPLE
            else -> BaseColor.PINK
        }
        // Đỏ cam vàng nhưng tối và còn đậm sắc là "nâu"; đỏ rất sáng và nhạt sắc là "hồng".
        if ((base == BaseColor.ORANGE || base == BaseColor.RED || base == BaseColor.YELLOW) && v < 0.60f && s >= 0.30f && hue in 10f..50f) {
            return NamedColor(BaseColor.BROWN, if (v < 0.30f) Shade.DARK else Shade.NORMAL)
        }
        if (base == BaseColor.RED && v >= 0.75f && s < 0.50f) base = BaseColor.PINK
        val shade = when {
            v < 0.40f -> Shade.DARK
            v > 0.80f && s < 0.35f -> Shade.LIGHT
            else -> Shade.NORMAL
        }
        return NamedColor(base, shade)
    }

    /** Màu trung bình (bỏ kênh alpha) của một mảng điểm ảnh ARGB; null nếu mảng rỗng. Kết quả dạng 0xRRGGBB. */
    fun averageRgb(argb: IntArray): Int? {
        if (argb.isEmpty()) return null
        var r = 0L
        var g = 0L
        var b = 0L
        for (p in argb) {
            r += (p shr 16) and 0xFF
            g += (p shr 8) and 0xFF
            b += p and 0xFF
        }
        val n = argb.size
        return (((r + n / 2) / n).toInt() shl 16) or (((g + n / 2) / n).toInt() shl 8) or ((b + n / 2) / n).toInt()
    }

    fun nameOfPacked(rgb: Int): NamedColor = name((rgb shr 16) and 0xFF, (rgb shr 8) and 0xFF, rgb and 0xFF)

    private fun hue(r: Int, g: Int, b: Int, hi: Int, lo: Int): Float {
        val d = (hi - lo).toFloat()
        val h = when (hi) {
            r -> 60f * (((g - b) / d) % 6f)
            g -> 60f * (((b - r) / d) + 2f)
            else -> 60f * (((r - g) / d) + 4f)
        }
        return if (h < 0f) h + 360f else h
    }
}

/** Mức ánh sáng nói cho người dùng; lấy từ cảm biến ánh sáng (lux) khi có, nếu không thì từ độ sáng trung bình của khung hình. */
enum class LightLevel(val key: S) {
    DARK(S.CAM_LIGHT_DARK), DIM(S.CAM_LIGHT_DIM), NORMAL(S.CAM_LIGHT_NORMAL), BRIGHT(S.CAM_LIGHT_BRIGHT), GLARE(S.CAM_LIGHT_GLARE);

    val phrase: String get() = t(key)

    companion object {
        fun fromLux(lux: Float): LightLevel? = when {
            lux.isNaN() || lux < 0f -> null
            lux < 10f -> DARK
            lux < 60f -> DIM
            lux < 2000f -> NORMAL
            lux < 20000f -> BRIGHT
            else -> GLARE
        }

        /** Camera tự chỉnh phơi sáng nên độ sáng khung hình chỉ là ước lượng thô; dùng khi máy không có cảm biến ánh sáng. */
        fun fromMeanLuma(mean: Float): LightLevel? = when {
            mean.isNaN() || mean < 0f -> null
            mean < 35f -> DARK
            mean < 85f -> DIM
            mean < 185f -> NORMAL
            mean < 225f -> BRIGHT
            else -> GLARE
        }
    }
}

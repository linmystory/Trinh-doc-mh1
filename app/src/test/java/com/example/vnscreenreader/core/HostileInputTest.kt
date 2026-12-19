package com.example.vnscreenreader.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * Dữ liệu từ ứng dụng khác hoặc từ nhà cung cấp vị trí có thể sai hoặc thù địch: NaN, vô cực, chỉ số cực lớn. Các hàm thuần dưới
 * đây không được ném ngoại lệ, vì lỗi ở đây làm mất lời đọc hoặc thao tác của người dùng khiếm thị mà không có thông báo nào.
 *
 * Gốc của bài kiểm thử: một phiên fuzz (ước lượng hơn một trăm nghìn đầu vào ngẫu nhiên) tìm ra ba lỗi, đều đã sửa:
 * - [SliderMath.next]/[SliderMath.percent] ném IllegalArgumentException("Cannot round NaN value.") khi khoảng hoặc giá trị là NaN;
 * - [LocationText.lines] ném cùng lỗi khi sai số là NaN;
 * - [SpeechTextBuilder.describeTextChange] tính `fromIndex + addedCount` bằng Int, tràn thành số âm rồi substring ném
 *   StringIndexOutOfBoundsException.
 */
class HostileInputTest {
    private val floats = floatArrayOf(
        Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 0f, -0f, 1f, -1f, 5f, 100f, 1e30f, -1e30f,
        Float.MAX_VALUE, -Float.MAX_VALUE, Float.MIN_VALUE,
    )

    @Test
    fun sliderMath_neverThrows_forAnyCombinationOfSpecialFloats() {
        for (c in floats) for (mn in floats) for (mx in floats) for (dir in intArrayOf(-1, 1)) for (isInt in booleanArrayOf(false, true)) {
            val next = SliderMath.next(c, mn, mx, dir, isInt)
            val percent = SliderMath.percent(c, mn, mx)
            val label = "c=$c min=$mn max=$mx dir=$dir isInt=$isInt"
            assertTrue("percent ngoài 0..100: $percent ($label)", percent in 0..100)
            assertTrue("next không hữu hạn: $next ($label)", next.isFinite())
            // Với số thực, kết quả luôn nằm trong khoảng hữu hạn hợp lệ (số nguyên được làm tròn nên có thể lệch nửa đơn vị).
            if (!isInt && mn.isFinite() && mx.isFinite() && mx > mn) assertTrue("next=$next ngoài [$mn,$mx] ($label)", next in mn..mx)
        }
    }

    @Test
    fun sliderMath_unusableValues_fallBackSafely_andNormalCasesAreUnchanged() {
        assertEquals(0, SliderMath.percent(Float.NaN, 0f, 10f))
        assertEquals(0, SliderMath.percent(5f, Float.NaN, 10f))
        assertEquals(0, SliderMath.percent(5f, 0f, Float.POSITIVE_INFINITY))
        assertEquals(0f, SliderMath.next(5f, Float.NaN, 10f, 1, false), 0f)
        assertEquals(2f, SliderMath.next(2f, 2f, Float.NaN, 1, true), 0f)
        // Giá trị hiện tại không dùng được: coi như đang ở giới hạn dưới rồi nhích một bước (10 / 20 = 0,5; số nguyên nhích tối thiểu 1).
        assertEquals(0.5f, SliderMath.next(Float.NaN, 0f, 10f, 1, false), 0f)
        assertEquals(1f, SliderMath.next(Float.NaN, 0f, 10f, 1, true), 0f)
        // Trường hợp bình thường không đổi.
        assertEquals(50, SliderMath.percent(5f, 0f, 10f))
        assertEquals(5.5f, SliderMath.next(5f, 0f, 10f, 1, false), 0f)
        assertEquals(10f, SliderMath.next(10f, 0f, 10f, 1, false), 0f)
        assertEquals(0f, SliderMath.next(0f, 0f, 10f, -1, false), 0f)
    }

    @Test
    fun locationText_nonFiniteAccuracy_isTreatedAsUnknown() {
        val unknown = LocationText.lines(null, 10.0, 106.0, null, 0L)
        for (bad in floatArrayOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            assertEquals("sai số $bad phải coi như không biết", unknown, LocationText.lines(null, 10.0, 106.0, bad, 0L))
        }
    }

    @Test
    fun describeTextChange_hugeAddedCount_doesNotOverflow() {
        assertEquals("llo", SpeechTextBuilder.describeTextChange("hello", 2, Int.MAX_VALUE, 0, false))
        assertEquals("hello", SpeechTextBuilder.describeTextChange("hello", 0, Int.MAX_VALUE, 0, false))
        assertEquals("o", SpeechTextBuilder.describeTextChange("hello", 4, Int.MAX_VALUE - 1, 0, false))
    }

    @Test
    fun randomizedHostileInputs_neverThrow() {
        val r = Random(20261215)
        val pieces = listOf("a", " ", "é", "😀", "\n", "\ud800", "́")
        repeat(3000) {
            val text = (0 until r.nextInt(30)).joinToString("") { pieces[r.nextInt(pieces.size)] }
            fun idx(): Int = when (r.nextInt(6)) {
                0 -> -1
                1 -> Int.MIN_VALUE
                2 -> Int.MAX_VALUE
                3 -> text.length
                else -> r.nextInt(text.length + 2)
            }
            fun f(): Float = floats[r.nextInt(floats.size)]
            SpeechTextBuilder.describeTextChange(
                text, idx(), idx(), idx(), r.nextBoolean(), r.nextBoolean(), if (r.nextBoolean()) text.drop(1) else null,
            )
            SliderMath.next(f(), f(), f(), r.nextInt(3) - 1, r.nextBoolean())
            SliderMath.percent(f(), f(), f())
            LocationText.lines(null, r.nextDouble(), r.nextDouble(), f(), r.nextLong())
        }
    }
}

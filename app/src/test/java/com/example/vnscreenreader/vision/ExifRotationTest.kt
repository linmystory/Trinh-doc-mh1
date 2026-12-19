package com.example.vnscreenreader.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExifRotationTest {

    @Test
    fun theEightExifOrientationsMapToFlipThenRotate() {
        assertEquals(ExifRotation.Transform(0, false), ExifRotation.transform(1))
        assertEquals(ExifRotation.Transform(0, true), ExifRotation.transform(2))
        assertEquals(ExifRotation.Transform(180, false), ExifRotation.transform(3))
        assertEquals(ExifRotation.Transform(180, true), ExifRotation.transform(4))
        assertEquals(ExifRotation.Transform(270, true), ExifRotation.transform(5))
        assertEquals(ExifRotation.Transform(90, false), ExifRotation.transform(6))
        assertEquals(ExifRotation.Transform(90, true), ExifRotation.transform(7))
        assertEquals(ExifRotation.Transform(270, false), ExifRotation.transform(8))
    }

    @Test
    fun unknownValuesLeaveTheImageAlone() {
        for (v in listOf(0, -1, 9, 100, Int.MAX_VALUE, Int.MIN_VALUE)) assertTrue("v=$v", ExifRotation.transform(v).isIdentity)
    }

    @Test
    fun onlyQuarterTurnsSwapTheAxes() {
        assertTrue(ExifRotation.transform(6).swapsAxes)
        assertTrue(ExifRotation.transform(8).swapsAxes)
        assertTrue(ExifRotation.transform(5).swapsAxes)
        assertTrue(ExifRotation.transform(7).swapsAxes)
        assertFalse(ExifRotation.transform(1).swapsAxes)
        assertFalse(ExifRotation.transform(3).swapsAxes)
        assertFalse(ExifRotation.transform(4).swapsAxes)
    }

    /** Kiểm đại số thay vì tin vào bảng: áp lật-rồi-xoay lên một điểm phải ra đúng phép biến đổi EXIF mô tả. */
    @Test
    fun transformsMatchTheExifDefinitionOnAnAsymmetricPixel() {
        val w = 4
        val h = 3
        // Điểm (x, y) = (1, 0): gần góc trên-trái của ảnh gốc rộng 4 cao 3.
        fun apply(t: ExifRotation.Transform, x: Int, y: Int): Pair<Int, Int> {
            var px = x
            var py = y
            var cw = w
            var ch = h
            if (t.flipHorizontal) px = cw - 1 - px
            repeat(t.degrees / 90) {
                // Xoay 90 độ thuận chiều: (x, y) -> (ch - 1 - y, x), rộng và cao đổi chỗ.
                val nx = ch - 1 - py
                val ny = px
                px = nx
                py = ny
                val tmp = cw
                cw = ch
                ch = tmp
            }
            return px to py
        }
        // Theo chuẩn EXIF: 6 = xoay 90 thuận; 8 = xoay 270 thuận; 3 = xoay 180; 2 = lật ngang; 4 = lật dọc; 5 = chuyển vị (x,y)->(y,x); 7 = (x,y)->(h-1-y, w-1-x).
        assertEquals((h - 1 - 0) to 1, apply(ExifRotation.transform(6), 1, 0))
        assertEquals(0 to (w - 1 - 1), apply(ExifRotation.transform(8), 1, 0))
        assertEquals((w - 1 - 1) to (h - 1 - 0), apply(ExifRotation.transform(3), 1, 0))
        assertEquals((w - 1 - 1) to 0, apply(ExifRotation.transform(2), 1, 0))
        assertEquals(1 to (h - 1 - 0), apply(ExifRotation.transform(4), 1, 0))
        assertEquals(0 to 1, apply(ExifRotation.transform(5), 1, 0))
        assertEquals((h - 1 - 0) to (w - 1 - 1), apply(ExifRotation.transform(7), 1, 0))
    }
}

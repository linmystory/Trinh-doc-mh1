package com.example.vnscreenreader.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CropMathTest {

    private fun inside(b: PixelBox, w: Int, h: Int) = b.left >= 0 && b.top >= 0 && b.right <= w && b.bottom <= h && b.right > b.left && b.bottom > b.top

    @Test
    fun padsTheBoxByTheFractionOfEachSide() {
        val crop = CropMath.paddedCrop(PixelBox(200, 200, 400, 600), 1000, 1000, padFraction = 0.10, minEdge = 10)
        assertEquals(PixelBox(180, 160, 420, 640), crop)
    }

    @Test
    fun clampsToTheImage() {
        val crop = CropMath.paddedCrop(PixelBox(-50, -30, 120, 90), 1000, 800, padFraction = 0.2, minEdge = 10)!!
        assertEquals(0, crop.left)
        assertEquals(0, crop.top)
        assertTrue(inside(crop, 1000, 800))
    }

    @Test
    fun aBoxSpillingPastTheEdgeIsClampedBeforePadding() {
        val crop = CropMath.paddedCrop(PixelBox(900, 700, 1500, 1200), 1000, 800, padFraction = 0.0, minEdge = 10)
        assertEquals(PixelBox(900, 700, 1000, 800), crop)
    }

    @Test
    fun aTinyBoxIsGrownAroundItsCenterToTheMinimumEdge() {
        val crop = CropMath.paddedCrop(PixelBox(500, 400, 510, 410), 1000, 800, padFraction = 0.0, minEdge = 64)!!
        assertEquals(64, crop.right - crop.left)
        assertEquals(64, crop.bottom - crop.top)
        assertTrue(crop.left <= 500 && crop.right >= 510 && crop.top <= 400 && crop.bottom >= 410)
    }

    @Test
    fun aTinyBoxInACornerKeepsTheMinimumEdgeByShiftingInward() {
        val crop = CropMath.paddedCrop(PixelBox(0, 0, 8, 8), 1000, 800, padFraction = 0.0, minEdge = 64)!!
        assertEquals(PixelBox(0, 0, 64, 64), crop)
        val far = CropMath.paddedCrop(PixelBox(992, 792, 1000, 800), 1000, 800, padFraction = 0.0, minEdge = 64)!!
        assertEquals(PixelBox(936, 736, 1000, 800), far)
    }

    @Test
    fun anImageSmallerThanTheMinimumEdgeYieldsTheWholeDimension() {
        val crop = CropMath.paddedCrop(PixelBox(10, 10, 20, 20), 40, 30, padFraction = 0.0, minEdge = 64)!!
        assertEquals(PixelBox(0, 0, 40, 30), crop)
    }

    @Test
    fun degenerateOrOutsideBoxesAndImagesGiveNull() {
        assertNull(CropMath.paddedCrop(PixelBox(10, 10, 10, 50), 100, 100))
        assertNull(CropMath.paddedCrop(PixelBox(50, 50, 40, 60), 100, 100))
        assertNull(CropMath.paddedCrop(PixelBox(200, 200, 300, 300), 100, 100))
        assertNull(CropMath.paddedCrop(PixelBox(-80, -80, -10, -10), 100, 100))
        assertNull(CropMath.paddedCrop(PixelBox(0, 0, 10, 10), 0, 100))
        assertNull(CropMath.paddedCrop(PixelBox(0, 0, 10, 10), 100, -1))
    }

    @Test
    fun anAbsurdPaddingFractionIsBounded() {
        val crop = CropMath.paddedCrop(PixelBox(100, 100, 200, 200), 1000, 1000, padFraction = 50.0, minEdge = 10)
        assertNotNull(crop)
        assertTrue(inside(crop!!, 1000, 1000))
        // Đệm tối đa bằng đúng bề rộng hộp mỗi phía.
        assertEquals(PixelBox(0, 0, 300, 300), crop)
    }

    @Test
    fun everyRandomBoxStaysInsideTheImage() {
        val rnd = java.util.Random(7)
        repeat(2_000) {
            val w = 1 + rnd.nextInt(2_000)
            val h = 1 + rnd.nextInt(2_000)
            val x1 = rnd.nextInt(w + 400) - 200
            val y1 = rnd.nextInt(h + 400) - 200
            val box = PixelBox(x1, y1, x1 + rnd.nextInt(600) - 50, y1 + rnd.nextInt(600) - 50)
            val crop = CropMath.paddedCrop(box, w, h)
            if (crop != null) assertTrue("$box in ${w}x$h -> $crop", inside(crop, w, h))
        }
    }

    @Test
    fun significanceDropsSpecks() {
        assertTrue(CropMath.isSignificant(PixelBox(0, 0, 200, 200), 1000, 1000))
        assertFalse(CropMath.isSignificant(PixelBox(0, 0, 20, 20), 1000, 1000))
        assertFalse(CropMath.isSignificant(PixelBox(0, 0, 20, 20), 0, 1000))
        assertFalse(CropMath.isSignificant(PixelBox(5, 5, 5, 5), 100, 100))
    }
}

package com.example.vnscreenreader.core

import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TapPassthroughPolicyTest {

    private val width = 1080
    private val height = 2340

    private fun plan(left: Int, top: Int, right: Int, bottom: Int, w: Int = width, h: Int = height) =
        TapPassthroughPolicy.plan(TapBox(left, top, right, bottom), w, h)

    // ---- TapBox ----

    @Test
    fun aBoxIsHalfOpenSoItsFarEdgeIsOutside() {
        val box = TapBox(10, 20, 30, 40)
        assertTrue(box.contains(10, 20))
        assertTrue(box.contains(29, 39))
        assertFalse(box.contains(30, 39))
        assertFalse(box.contains(29, 40))
        assertFalse(box.contains(9, 20))
        assertFalse(box.contains(10, 19))
    }

    @Test
    fun aBoxWithNoAreaIsEmpty() {
        assertTrue(TapBox(5, 5, 5, 10).isEmpty)
        assertTrue(TapBox(5, 5, 10, 5).isEmpty)
        assertTrue(TapBox(10, 5, 5, 10).isEmpty)
        assertTrue(TapBox(5, 10, 10, 5).isEmpty)
        assertFalse(TapBox(5, 5, 6, 6).isEmpty)
    }

    // ---- Điểm chạm ----

    @Test
    fun theTapLandsInTheMiddleOfAKey() {
        val p = plan(100, 1500, 200, 1600)!!
        assertEquals(150f, p.x, 0f)
        assertEquals(1550f, p.y, 0f)
    }

    @Test
    fun theMiddleOfAnOddSizedBoxIsHalfAPixel() {
        val p = plan(0, 0, 1, 1)!!
        assertEquals(0.5f, p.x, 0f)
        assertEquals(0.5f, p.y, 0f)
        // Hệ thống kiểm tra vùng bằng toạ độ nguyên cắt phần lẻ: vùng vẫn phải chứa điểm đó.
        assertTrue(p.region.contains(p.x.toInt(), p.y.toInt()))
    }

    @Test
    fun anElementScrolledHalfOffTheScreenIsTappedInItsVisiblePart() {
        // Tâm của cả khung (x=0) nằm đúng mép; chạm vào phần nhìn thấy [0, 50) thì trúng chính phần tử.
        val left = plan(-50, 100, 50, 200)!!
        assertEquals(25f, left.x, 0f)
        val right = plan(1000, 100, 1200, 200)!!
        assertEquals(1040f, right.x, 0f)
        val top = plan(100, -300, 200, 100)!!
        assertEquals(50f, top.y, 0f)
        val bottom = plan(100, 2300, 200, 2500)!!
        assertEquals(2320f, bottom.y, 0f)
    }

    @Test
    fun aTapIsNeverPlannedOffTheScreen() {
        val p = plan(-500, -500, 5000, 5000)!!
        assertEquals(width / 2f, p.x, 0f)
        assertEquals(height / 2f, p.y, 0f)
    }

    @Test
    fun anElementWithNothingVisibleIsNotTapped() {
        assertNull(plan(-100, -100, 0, 0))
        assertNull(plan(width, 0, width + 100, 100))
        assertNull(plan(0, height, 100, height + 100))
        assertNull(plan(-100, 0, 0, 100))
        assertNull(plan(500, 500, 500, 600)) // rộng 0
        assertNull(plan(500, 500, 600, 500)) // cao 0
        assertNull(plan(600, 500, 500, 600)) // ngược
        assertNull(plan(500, 600, 600, 500)) // ngược
    }

    @Test
    fun aScreenWithNoSizeCannotBeTapped() {
        assertNull(plan(0, 0, 100, 100, w = 0))
        assertNull(plan(0, 0, 100, 100, h = 0))
        assertNull(plan(0, 0, 100, 100, w = -1))
        assertNull(plan(0, 0, 100, 100, h = -1))
    }

    // ---- Vùng chạm xuyên ----

    @Test
    fun theRegionIsASmallSquareAroundTheTap() {
        val p = plan(100, 1500, 200, 1600)!!
        // Phím 100 px: vùng 97 px bị cắt vừa trong phím, không tràn sang phím bên cạnh.
        assertEquals(TapBox(102, 1502, 199, 1599), p.region)
        assertTrue(p.region.contains(p.x.toInt(), p.y.toInt()))
    }

    @Test
    fun aBigElementGetsOnlyASmallRegionSoTheRestOfTheScreenStillExplores() {
        val p = plan(40, 600, 1040, 1100)!!
        val side = TapPassthroughPolicy.MAX_HALF_SIDE_PX * 2 + 1
        assertEquals(side, p.region.right - p.region.left)
        assertEquals(side, p.region.bottom - p.region.top)
        assertTrue(p.region.contains(p.x.toInt(), p.y.toInt()))
        // Tâm vùng trùng điểm chạm.
        assertEquals(p.x.toInt(), (p.region.left + p.region.right - 1) / 2)
        assertEquals(p.y.toInt(), (p.region.top + p.region.bottom - 1) / 2)
    }

    @Test
    fun aTinyElementGetsARegionNoBiggerThanItself() {
        val p = plan(100, 100, 120, 120)!!
        assertEquals(TapBox(100, 100, 120, 120), p.region)
    }

    @Test
    fun theRegionStaysInsideTheVisiblePartOfTheElement() {
        val p = plan(-50, 100, 50, 200)!!
        assertTrue(p.region.left >= 0)
        assertTrue(p.region.right <= 50)
        assertTrue(p.region.top >= 100)
        assertTrue(p.region.bottom <= 200)
    }

    @Test
    fun theRegionNeverLeavesTheScreen() {
        val p = plan(width - 30, height - 30, width + 400, height + 400)!!
        assertTrue(p.region.right <= width)
        assertTrue(p.region.bottom <= height)
        assertTrue(p.region.left >= 0 && p.region.top >= 0)
    }

    @Test
    fun anyElementThatIsPartlyVisibleYieldsAPlanInsideItsVisiblePart() {
        val random = Random(20261201L)
        repeat(3_000) {
            val left = random.nextInt(width + 400) - 200
            val top = random.nextInt(height + 400) - 200
            val right = left + random.nextInt(900) - 50
            val bottom = top + random.nextInt(900) - 50
            val visibleLeft = maxOf(left, 0)
            val visibleTop = maxOf(top, 0)
            val visibleRight = minOf(right, width)
            val visibleBottom = minOf(bottom, height)
            val visible = visibleRight > visibleLeft && visibleBottom > visibleTop
            val p = plan(left, top, right, bottom)
            if (!visible) {
                assertNull("hộp $left,$top,$right,$bottom", p)
                return@repeat
            }
            assertNotNull("hộp $left,$top,$right,$bottom", p)
            val visibleBox = TapBox(visibleLeft, visibleTop, visibleRight, visibleBottom)
            val tapX = p!!.x.toInt()
            val tapY = p.y.toInt()
            assertTrue("điểm chạm ngoài phần nhìn thấy: $left,$top,$right,$bottom", visibleBox.contains(tapX, tapY))
            assertTrue("vùng không chứa điểm chạm: $left,$top,$right,$bottom", p.region.contains(tapX, tapY))
            assertFalse("vùng rỗng: $left,$top,$right,$bottom", p.region.isEmpty)
            assertTrue("vùng tràn khỏi phần nhìn thấy: $left,$top,$right,$bottom", visibleBox.contains(p.region.left, p.region.top))
            assertTrue(p.region.right <= visibleRight && p.region.bottom <= visibleBottom)
            assertTrue(p.region.right - p.region.left <= TapPassthroughPolicy.MAX_HALF_SIDE_PX * 2 + 1)
            assertTrue(p.region.bottom - p.region.top <= TapPassthroughPolicy.MAX_HALF_SIDE_PX * 2 + 1)
        }
    }

    // ---- Hằng thời gian ----

    @Test
    fun theTimingsFormAWorkableSequence() {
        // Chạm phải ngắn hơn thời gian nhấn giữ của Android (400 ms) nếu không sẽ thành nhấn giữ.
        assertTrue(TapPassthroughPolicy.TAP_DURATION_MS in 10L..200L)
        // Phải chờ một chút cho hệ thống áp vùng, nhưng không lâu tới mức người gõ thấy trễ.
        assertTrue(TapPassthroughPolicy.SETTLE_MS in 10L..150L)
        // Vùng phải còn mở suốt cú chạm (chờ + chạm) với dư dả, và không mở quá lâu: mở lâu là mất khám phá bằng chạm ở chỗ đó.
        val tapTotal = TapPassthroughPolicy.SETTLE_MS + TapPassthroughPolicy.TAP_DURATION_MS
        assertTrue(TapPassthroughPolicy.HOLD_MAX_MS >= tapTotal * 3)
        assertTrue(TapPassthroughPolicy.HOLD_MAX_MS <= 2_000L)
        // Thăm dò chữ đổi chờ đủ lâu cho sự kiện của ứng dụng tới nơi.
        assertTrue(TapPassthroughPolicy.PROBE_DELAY_MS in 200L..2_000L)
    }
}

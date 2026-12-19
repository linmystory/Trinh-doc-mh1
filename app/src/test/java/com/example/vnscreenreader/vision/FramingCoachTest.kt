package com.example.vnscreenreader.vision

import com.example.vnscreenreader.vision.FrameQuality.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FramingCoachTest {
    private val w = 1000
    private val h = 800
    private fun hint(vararg boxes: PixelBox, q: Verdict = Verdict.OK) = FramingCoach.forText(boxes.toList(), w, h, q)
    private val center = PixelBox(300, 300, 700, 500)

    @Test fun lightComesFirst() {
        assertEquals(FramingHint.TOO_DARK, hint(center, q = Verdict.TOO_DARK))
        assertEquals(FramingHint.TOO_BRIGHT, hint(PixelBox(0, 0, 1000, 800), q = Verdict.TOO_BRIGHT))
    }

    @Test fun noTextMeansSilenceExceptBlur() {
        assertEquals(FramingHint.NONE, hint())
        assertEquals(FramingHint.BLURRY, hint(q = Verdict.BLURRY))
    }

    @Test fun textCutAtAnEdgeMovesThePhoneTowardThatEdge() {
        assertEquals(FramingHint.MOVE_LEFT, hint(PixelBox(0, 300, 500, 400)))
        assertEquals(FramingHint.MOVE_RIGHT, hint(PixelBox(500, 300, 1000, 400)))
        assertEquals(FramingHint.MOVE_UP, hint(PixelBox(300, 0, 600, 100)))
        assertEquals(FramingHint.MOVE_DOWN, hint(PixelBox(300, 700, 600, 800)))
    }

    @Test fun textCutOnOppositeEdgesMeansBackAway() {
        assertEquals(FramingHint.BACK, hint(PixelBox(0, 300, 1000, 400)))
        assertEquals(FramingHint.BACK, hint(PixelBox(300, 0, 600, 100), PixelBox(300, 700, 600, 800)))
    }

    @Test fun horizontalEdgesOutrankVerticalOnes() {
        assertEquals(FramingHint.MOVE_LEFT, hint(PixelBox(0, 0, 300, 100)))
    }

    @Test fun marginIsAboutTwoPercentOfTheShortSide() {
        assertEquals(FramingHint.MOVE_LEFT, hint(PixelBox(15, 300, 500, 400))) // margin = 16
        assertEquals(FramingHint.NONE, hint(PixelBox(17, 300, 500, 500), PixelBox(100, 100, 900, 700)))
    }

    @Test fun tinyTextAsksToGetCloserAndBlurBeatsThat() {
        assertEquals(FramingHint.CLOSER, hint(PixelBox(400, 400, 500, 420)))
        assertEquals(FramingHint.NONE, hint(center))
        assertEquals(FramingHint.BLURRY, hint(center, q = Verdict.BLURRY))
    }

    @Test fun everyHintExceptNoneHasAPhrase() {
        assertNull(FramingHint.NONE.phrase)
        FramingHint.entries.filter { it != FramingHint.NONE }.forEach { assertTrue(it.name, !it.phrase.isNullOrBlank()) }
    }

    @Test fun gateNeedsAStableHintThenRepeatsSlowly() {
        val g = HintGate()
        assertNull(g.offer(FramingHint.MOVE_LEFT, 0))
        assertNull(g.offer(FramingHint.MOVE_LEFT, 100))
        assertEquals(FramingHint.MOVE_LEFT, g.offer(FramingHint.MOVE_LEFT, 200))
        assertNull(g.offer(FramingHint.MOVE_LEFT, 300))
        assertEquals(FramingHint.MOVE_LEFT, g.offer(FramingHint.MOVE_LEFT, 8_300))
    }

    @Test fun gateLetsADifferentHintThroughSoonerAndNoneResetsStability() {
        val g = HintGate()
        repeat(3) { g.offer(FramingHint.MOVE_LEFT, it * 100L) } // nói ở mốc 200ms
        assertNull(g.offer(FramingHint.MOVE_UP, 300))
        assertNull(g.offer(FramingHint.MOVE_UP, 400))
        assertNull(g.offer(FramingHint.MOVE_UP, 500)) // đã ổn định nhưng mới 0,3 giây kể từ lời nhắc trước
        assertEquals(FramingHint.MOVE_UP, g.offer(FramingHint.MOVE_UP, 3_000)) // lời nhắc khác chỉ chờ 2,5 giây
        assertNull(g.offer(FramingHint.NONE, 3_100)) // NONE xóa độ ổn định
        assertNull(g.offer(FramingHint.MOVE_DOWN, 20_000))
        assertNull(g.offer(FramingHint.MOVE_DOWN, 20_100))
        assertEquals(FramingHint.MOVE_DOWN, g.offer(FramingHint.MOVE_DOWN, 20_200))
    }

    @Test fun gateResetForgetsTheLastHint() {
        val g = HintGate()
        repeat(3) { g.offer(FramingHint.CLOSER, it * 100L) }
        g.reset()
        assertNull(g.offer(FramingHint.CLOSER, 300))
        assertNull(g.offer(FramingHint.CLOSER, 400))
        assertEquals(FramingHint.CLOSER, g.offer(FramingHint.CLOSER, 500)) // không phải chờ 8 giây vì đã reset
    }
}

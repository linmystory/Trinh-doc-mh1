package com.example.vnscreenreader.vision

import com.example.vnscreenreader.core.S
import com.example.vnscreenreader.core.t
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ColorNamerTest {
    private fun n(r: Int, g: Int, b: Int) = ColorNamer.name(r, g, b)

    @Test fun primaryColors() {
        assertEquals(NamedColor(BaseColor.RED, Shade.NORMAL), n(255, 0, 0))
        assertEquals(NamedColor(BaseColor.GREEN, Shade.NORMAL), n(0, 255, 0))
        assertEquals(NamedColor(BaseColor.BLUE, Shade.NORMAL), n(0, 0, 255))
        assertEquals(NamedColor(BaseColor.YELLOW, Shade.NORMAL), n(255, 255, 0))
        assertEquals(NamedColor(BaseColor.ORANGE, Shade.NORMAL), n(255, 165, 0))
        assertEquals(NamedColor(BaseColor.TEAL, Shade.NORMAL), n(0, 128, 128))
    }

    @Test fun achromaticColors() {
        assertEquals(NamedColor(BaseColor.BLACK, Shade.NORMAL), n(0, 0, 0))
        assertEquals(NamedColor(BaseColor.BLACK, Shade.NORMAL), n(20, 20, 20))
        assertEquals(NamedColor(BaseColor.WHITE, Shade.NORMAL), n(255, 255, 255))
        assertEquals(NamedColor(BaseColor.GRAY, Shade.NORMAL), n(128, 128, 128))
        assertEquals(NamedColor(BaseColor.GRAY, Shade.LIGHT), n(200, 200, 200))
        assertEquals(NamedColor(BaseColor.GRAY, Shade.DARK), n(60, 60, 60))
    }

    @Test fun brownPinkAndPurpleNeedSpecialRules() {
        assertEquals(NamedColor(BaseColor.BROWN, Shade.NORMAL), n(139, 69, 19))
        assertEquals(BaseColor.PINK, n(255, 192, 203).base)
        assertEquals(BaseColor.PINK, n(255, 105, 180).base)
        assertEquals(BaseColor.PURPLE, n(128, 0, 128).base)
        assertEquals(BaseColor.PURPLE, n(255, 0, 255).base)
    }

    @Test fun lightAndDarkShades() {
        assertEquals(NamedColor(BaseColor.BLUE, Shade.LIGHT), n(173, 216, 230))
        assertEquals(NamedColor(BaseColor.BLUE, Shade.DARK), n(0, 0, 90))
        assertEquals(NamedColor(BaseColor.RED, Shade.DARK), n(100, 0, 0))
    }

    @Test fun channelsAreClamped() {
        assertEquals(n(255, 0, 0), n(300, -5, 0))
    }

    @Test fun averageIgnoresAlphaAndRoundsPerChannel() {
        assertNull(ColorNamer.averageRgb(IntArray(0)))
        val avg = ColorNamer.averageRgb(intArrayOf(0x00FF0000, 0xFF0000FF.toInt()))
        assertEquals(0x800080, avg) // (255+0)/2 làm tròn lên = 128 cho R và B, G = 0
        assertEquals(BaseColor.RED, ColorNamer.nameOfPacked(0xFF0000).base)
    }

    @Test fun phraseAddsLightOrDark() {
        assertEquals(t(S.CAM_COL_BLUE), NamedColor(BaseColor.BLUE, Shade.NORMAL).phrase())
        assertEquals("xanh dương nhạt", NamedColor(BaseColor.BLUE, Shade.LIGHT).phrase())
        assertEquals("đỏ đậm", NamedColor(BaseColor.RED, Shade.DARK).phrase())
        assertEquals("Màu: đỏ. Ánh sáng: sáng", ScenePhrases.colorAndLight(NamedColor(BaseColor.RED, Shade.NORMAL), LightLevel.BRIGHT))
        assertEquals("đỏ", ScenePhrases.colorAndLight(NamedColor(BaseColor.RED, Shade.NORMAL), null))
    }

    @Test fun lightFromLuxThresholds() {
        assertEquals(LightLevel.DARK, LightLevel.fromLux(0f))
        assertEquals(LightLevel.DARK, LightLevel.fromLux(9.9f))
        assertEquals(LightLevel.DIM, LightLevel.fromLux(10f))
        assertEquals(LightLevel.NORMAL, LightLevel.fromLux(60f))
        assertEquals(LightLevel.NORMAL, LightLevel.fromLux(1999f))
        assertEquals(LightLevel.BRIGHT, LightLevel.fromLux(2000f))
        assertEquals(LightLevel.GLARE, LightLevel.fromLux(20000f))
        assertNull(LightLevel.fromLux(Float.NaN))
        assertNull(LightLevel.fromLux(-1f))
    }

    @Test fun lightFromFrameMeanThresholds() {
        assertEquals(LightLevel.DARK, LightLevel.fromMeanLuma(34f))
        assertEquals(LightLevel.DIM, LightLevel.fromMeanLuma(35f))
        assertEquals(LightLevel.NORMAL, LightLevel.fromMeanLuma(85f))
        assertEquals(LightLevel.BRIGHT, LightLevel.fromMeanLuma(185f))
        assertEquals(LightLevel.GLARE, LightLevel.fromMeanLuma(225f))
        assertNull(LightLevel.fromMeanLuma(Float.NaN))
    }
}

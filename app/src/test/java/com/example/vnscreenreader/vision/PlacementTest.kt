package com.example.vnscreenreader.vision

import com.example.vnscreenreader.core.S
import com.example.vnscreenreader.core.t
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlacementTest {
    @Test fun pointsMapToTheThreeByThreeGrid() {
        assertEquals(Placement.TOP_LEFT, Placement.ofPoint(0f, 0f, 300f, 300f))
        assertEquals(Placement.TOP, Placement.ofPoint(150f, 10f, 300f, 300f))
        assertEquals(Placement.TOP_RIGHT, Placement.ofPoint(299f, 10f, 300f, 300f))
        assertEquals(Placement.LEFT, Placement.ofPoint(10f, 150f, 300f, 300f))
        assertEquals(Placement.CENTER, Placement.ofPoint(150f, 150f, 300f, 300f))
        assertEquals(Placement.RIGHT, Placement.ofPoint(290f, 150f, 300f, 300f))
        assertEquals(Placement.BOTTOM_LEFT, Placement.ofPoint(10f, 290f, 300f, 300f))
        assertEquals(Placement.BOTTOM, Placement.ofPoint(150f, 290f, 300f, 300f))
        assertEquals(Placement.BOTTOM_RIGHT, Placement.ofPoint(299f, 299f, 300f, 300f))
    }

    @Test fun pointsOutsideTheFrameAreClampedAndBadInputIsRejected() {
        assertEquals(Placement.BOTTOM_LEFT, Placement.ofPoint(-50f, 400f, 300f, 300f))
        assertEquals(Placement.TOP_RIGHT, Placement.ofPoint(900f, -1f, 300f, 300f))
        assertNull(Placement.ofPoint(Float.NaN, 1f, 300f, 300f))
        assertNull(Placement.ofPoint(1f, 1f, 0f, 300f))
        assertNull(Placement.ofPoint(1f, 1f, 300f, -5f))
    }

    @Test fun boxUsesItsCenter() {
        assertEquals(Placement.TOP_LEFT, Placement.ofBox(0f, 0f, 100f, 100f, 300f, 300f))
        assertEquals(Placement.CENTER, Placement.ofBox(100f, 100f, 200f, 200f, 300f, 300f))
        assertNull(Placement.ofBox(200f, 0f, 100f, 100f, 300f, 300f)) // hộp ngược
    }

    @Test fun geminiBoxOrderIsYminXminYmaxXmax() {
        assertEquals(Placement.TOP_LEFT, Placement.ofBox1000(0.0, 0.0, 100.0, 100.0))
        assertEquals(Placement.CENTER, Placement.ofBox1000(450.0, 450.0, 550.0, 550.0))
        assertEquals(Placement.BOTTOM_RIGHT, Placement.ofBox1000(900.0, 900.0, 1000.0, 1000.0))
        // ymin=100, xmin=700, ymax=200, xmax=900: hàng trên, cột phải (nếu nhầm thứ tự x/y sẽ ra ô khác)
        assertEquals(Placement.TOP_RIGHT, Placement.ofBox1000(100.0, 700.0, 200.0, 900.0))
        assertNull(Placement.ofBox1000(Double.NaN, 0.0, 10.0, 10.0))
        assertNull(Placement.ofBox1000(0.0, 0.0, Double.POSITIVE_INFINITY, 10.0))
        assertNull(Placement.ofBox1000(500.0, 0.0, 100.0, 10.0))
    }

    @Test fun modelWordsAreAClosedSet() {
        assertEquals(Placement.TOP_LEFT, Placement.fromWord("top-left"))
        assertEquals(Placement.TOP_LEFT, Placement.fromWord("TOP_LEFT"))
        assertEquals(Placement.CENTER, Placement.fromWord(" Center "))
        assertEquals(Placement.CENTER, Placement.fromWord("middle"))
        assertEquals(Placement.BOTTOM_RIGHT, Placement.fromWord("bottom right"))
        assertNull(Placement.fromWord("somewhere over the rainbow"))
        assertNull(Placement.fromWord(""))
        assertNull(Placement.fromWord(null))
    }

    @Test fun everyCellHasItsOwnSpokenPhrase() {
        val phrases = Placement.entries.map { it.phrase }
        assertEquals(9, phrases.toSet().size)
        assertTrue(phrases.all { it.isNotBlank() })
        assertEquals(t(S.CAM_POS_C), Placement.CENTER.phrase)
        assertNotNull(Placement.entries.firstOrNull { it.phrase == "ở giữa" })
    }
}

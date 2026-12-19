package com.example.vnscreenreader.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeakGateTest {
    @Test fun shortOrEmptyTextIsNeverSpoken() {
        val g = SpeakGate()
        repeat(5) { assertNull(g.offer("ab", it * 1000L)) }
        assertNull(g.offer("   ", 9_000))
        assertNull(g.lastSpoken)
    }

    @Test fun textMustBeStableForTwoFramesBeforeItIsSpoken() {
        val g = SpeakGate()
        assertNull(g.offer("Hello world text", 0))
        assertEquals("Hello world text", g.offer("Hello world text", 700))
        assertEquals("Hello world text", g.lastSpoken)
    }

    @Test fun sameTextIsNotReadAgainEvenWithRecognitionJitter() {
        val g = SpeakGate()
        g.offer("Hello world text here", 0)
        assertEquals("Hello world text here", g.offer("Hello world text here", 700))
        repeat(10) { i ->
            assertNull(g.offer("Hello w0rld text here", 10_000L + i * 700))
            assertNull(g.offer("hello world, text here!", 10_000L + i * 700 + 1))
        }
    }

    @Test fun newTextWaitsForStabilityAndCooldown() {
        val g = SpeakGate()
        g.offer("Hello world text", 0)
        g.offer("Hello world text", 700)
        assertNull(g.offer("Completely different words", 1_000))
        assertNull(g.offer("Completely different words", 1_700)) // ổn định rồi nhưng mới 1 giây kể từ lần nói trước
        assertEquals("Completely different words", g.offer("Completely different words", 3_300))
    }

    @Test fun flickerBetweenDifferentTextsNeverSpeaks() {
        val g = SpeakGate()
        for (i in 0 until 20) {
            val text = if (i % 2 == 0) "first piece of text" else "totally other sentence"
            assertNull(g.offer(text, i * 700L))
        }
    }

    @Test fun keepsTheMoreCompleteReadingOfTheSameText() {
        val g = SpeakGate()
        g.offer("The quick brown fox", 0)
        assertEquals("The quick brown fox jumps", g.offer("The quick brown fox jumps", 700))
    }

    @Test fun resetForgetsEverything() {
        val g = SpeakGate()
        g.offer("Hello world text", 0)
        g.offer("Hello world text", 700)
        g.reset()
        assertNull(g.lastSpoken)
        assertNull(g.offer("Hello world text", 800))
        assertEquals("Hello world text", g.offer("Hello world text", 900)) // không bị cooldown/đã nói của lần trước chặn
    }

    @Test fun normalizeKeepsLettersAndDigitsOnly() {
        assertEquals("hello world 42", SpeakGate.normalize("  Hello,  WORLD!! 42 "))
        assertEquals("xin chào", SpeakGate.normalize("Xin chào..."))
        assertEquals(4_000, SpeakGate.normalize("a".repeat(50_000)).length)
    }

    @Test fun similarityIsDiceOnBigrams() {
        assertEquals(1.0, SpeakGate.similarity("abc", "abc"), 0.0)
        assertEquals(0.0, SpeakGate.similarity("abcd", "wxyz"), 0.0)
        assertEquals(0.0, SpeakGate.similarity("a", "b"), 0.0)
        assertTrue(SpeakGate.similarity("hello world text", "hello w0rld text") > 0.8)
        assertTrue(SpeakGate.similarity("hello world text", "something else entirely") < 0.5)
    }
}

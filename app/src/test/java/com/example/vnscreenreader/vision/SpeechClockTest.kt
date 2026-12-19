package com.example.vnscreenreader.vision

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechClockTest {

    @Test
    fun isIdleUntilSomethingIsSpoken() {
        assertFalse(SpeechClock().isBusy(0))
    }

    @Test
    fun isBusyForAboutTheEstimatedDuration() {
        val clock = SpeechClock(msPerChar = 100, baseMs = 200)
        clock.spoke("a".repeat(10), interrupt = true, nowMs = 1_000) // 200 + 1000 = 1200 ms
        assertTrue(clock.isBusy(1_000))
        assertTrue(clock.isBusy(2_199))
        assertFalse(clock.isBusy(2_200))
    }

    @Test
    fun interruptReplacesAndQueueAppends() {
        val clock = SpeechClock(msPerChar = 100, baseMs = 0)
        clock.spoke("a".repeat(30), interrupt = true, nowMs = 0) // đến 3000
        clock.spoke("b".repeat(10), interrupt = true, nowMs = 500) // thay: 500 + 1000
        assertTrue(clock.isBusy(1_400))
        assertFalse(clock.isBusy(1_500))
        clock.spoke("c".repeat(10), interrupt = false, nowMs = 600) // xếp hàng sau 1500: đến 2500
        assertTrue(clock.isBusy(2_400))
        assertFalse(clock.isBusy(2_500))
    }

    @Test
    fun blankTextChangesNothing() {
        val clock = SpeechClock()
        clock.spoke("   ", interrupt = true, nowMs = 0)
        assertFalse(clock.isBusy(0))
    }

    @Test
    fun veryLongTextIsCapped() {
        val clock = SpeechClock(maxMs = 10_000)
        clock.spoke("x".repeat(100_000), interrupt = true, nowMs = 0)
        assertTrue(clock.isBusy(9_999))
        assertFalse(clock.isBusy(10_000))
    }

    @Test
    fun resetForgetsEverything() {
        val clock = SpeechClock()
        clock.spoke("xin chào", interrupt = true, nowMs = 0)
        clock.reset()
        assertFalse(clock.isBusy(1))
    }
}

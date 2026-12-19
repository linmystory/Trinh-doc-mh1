package com.example.vnscreenreader.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChangeGateTest {

    @Test
    fun speaksOnlyAfterTheSamePhraseIsStableForTwoFrames() {
        val gate = ChangeGate()
        assertNull(gate.offer("cốc ở giữa", 0))
        assertEquals("cốc ở giữa", gate.offer("cốc ở giữa", 600))
        assertEquals("cốc ở giữa", gate.lastSpoken)
    }

    @Test
    fun aFlickeringPhraseNeverSpeaks() {
        val gate = ChangeGate()
        var t = 0L
        repeat(6) { i ->
            assertNull(gate.offer(if (i % 2 == 0) "đỏ" else "cam", t))
            t += 600
        }
    }

    @Test
    fun theSamePhraseIsNotRepeated() {
        val gate = ChangeGate()
        gate.offer("chai nước", 0)
        assertEquals("chai nước", gate.offer("chai nước", 600))
        assertNull(gate.offer("chai nước", 5_000))
        assertNull(gate.offer("chai nước", 9_000))
    }

    @Test
    fun aDifferentStablePhraseSpeaksAfterTheCooldown() {
        val gate = ChangeGate(stableFrames = 2, cooldownMs = 2_000)
        gate.offer("chai nước", 0)
        assertEquals("chai nước", gate.offer("chai nước", 100))
        // Ổn định rồi nhưng còn trong thời gian chờ: chưa nói.
        assertNull(gate.offer("bàn phím", 500))
        assertNull(gate.offer("bàn phím", 900))
        // Hết thời gian chờ: nói ngay ở khung kế (câu ứng viên vẫn giữ).
        assertEquals("bàn phím", gate.offer("bàn phím", 2_200))
    }

    @Test
    fun emptyOrBlankPhrasesBreakStabilityAndNeverSpeak() {
        val gate = ChangeGate()
        assertNull(gate.offer("cốc", 0))
        assertNull(gate.offer("   ", 600))
        assertNull(gate.offer("cốc", 1_200))
        assertEquals("cốc", gate.offer("cốc", 1_800))
    }

    @Test
    fun lookingAwayForAWhileForgetsTheSpokenPhraseSoTheSameObjectIsAnnouncedAgain() {
        val gate = ChangeGate(quietResetMs = 4_000)
        gate.offer("cốc", 0)
        assertEquals("cốc", gate.offer("cốc", 600))
        // Quay đi: nhiều khung rỗng liên tiếp đủ 4 giây.
        for (t in listOf(1_000L, 2_000L, 3_000L, 5_200L)) assertNull(gate.offer("", t))
        gate.offer("cốc", 6_000)
        assertEquals("cốc", gate.offer("cốc", 6_600))
    }

    @Test
    fun aShortGapDoesNotForgetTheSpokenPhrase() {
        val gate = ChangeGate(quietResetMs = 4_000)
        gate.offer("cốc", 0)
        assertEquals("cốc", gate.offer("cốc", 600))
        assertNull(gate.offer("", 1_000))
        assertNull(gate.offer("", 2_000))
        gate.offer("cốc", 3_000)
        assertNull(gate.offer("cốc", 3_600))
    }

    @Test
    fun resetForgetsEverything() {
        val gate = ChangeGate()
        gate.offer("cốc", 0)
        gate.offer("cốc", 100)
        gate.reset()
        assertNull(gate.lastSpoken)
        assertNull(gate.offer("cốc", 200))
        assertEquals("cốc", gate.offer("cốc", 300))
    }
}

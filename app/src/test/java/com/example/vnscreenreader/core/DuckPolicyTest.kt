package com.example.vnscreenreader.core

import com.example.vnscreenreader.core.DuckPolicy.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DuckPolicyTest {

    private fun policy(mode: DuckMode) = DuckPolicy().also { it.setMode(mode, 0) }

    @Test fun offModeNeverActsAndNeverHolds() {
        val p = DuckPolicy()
        assertEquals(DuckMode.OFF, p.mode)
        assertEquals(Step.None, p.onSpeak(0))
        assertEquals(Step.None, p.onTick(speaking = true, nowMs = 100))
        assertEquals(Step.None, p.onTick(speaking = false, nowMs = 10_000))
        assertFalse(p.isHeld)
        assertEquals(Step.None, p.onShutdown())
    }

    @Test fun speakingAcquiresOnceThenDoesNotRepeat() {
        val p = policy(DuckMode.DUCK)
        assertEquals(Step.Acquire(DuckMode.DUCK), p.onSpeak(0))
        assertTrue(p.isHeld)
        assertEquals(Step.None, p.onSpeak(50))
        assertEquals(Step.None, p.onSpeak(100))
    }

    @Test fun pauseModeAcquiresThePauseKind() {
        assertEquals(Step.Acquire(DuckMode.PAUSE), policy(DuckMode.PAUSE).onSpeak(0))
    }

    @Test fun releasesOnlyAfterTheQuietPeriod() {
        val p = policy(DuckMode.DUCK)
        p.onSpeak(0)
        assertEquals(Step.None, p.onTick(speaking = true, nowMs = 200))
        assertEquals(Step.None, p.onTick(speaking = false, nowMs = 400)) // bắt đầu im
        assertEquals(Step.None, p.onTick(speaking = false, nowMs = 400 + DuckPolicy.QUIET_MS - 1))
        assertTrue(p.isHeld)
        assertEquals(Step.Release, p.onTick(speaking = false, nowMs = 400 + DuckPolicy.QUIET_MS))
        assertFalse(p.isHeld)
        // Đã trả rồi thì các lần hỏi sau không làm gì.
        assertEquals(Step.None, p.onTick(speaking = false, nowMs = 5000))
    }

    @Test fun speakingAgainRestartsTheQuietTimer() {
        val p = policy(DuckMode.DUCK)
        p.onSpeak(0)
        p.onTick(speaking = false, nowMs = 100) // im từ 100
        p.onTick(speaking = true, nowMs = 500) // lại đọc: đồng hồ im phải đặt lại
        assertEquals(Step.None, p.onTick(speaking = false, nowMs = 600)) // im từ 600
        assertEquals(Step.None, p.onTick(speaking = false, nowMs = 600 + DuckPolicy.QUIET_MS - 1))
        assertEquals(Step.Release, p.onTick(speaking = false, nowMs = 600 + DuckPolicy.QUIET_MS))
    }

    @Test fun aNewSpeakDuringTheQuietPeriodKeepsTheFocus() {
        val p = policy(DuckMode.DUCK)
        p.onSpeak(0)
        p.onTick(speaking = false, nowMs = 100)
        assertEquals(Step.None, p.onSpeak(500)) // câu kế tiếp tới: không trả rồi xin lại (nhạc không lên xuống)
        assertEquals(Step.None, p.onTick(speaking = false, nowMs = 100 + DuckPolicy.QUIET_MS)) // đồng hồ im bị đặt lại bởi onSpeak
        assertTrue(p.isHeld)
    }

    @Test fun speakAfterReleaseAcquiresAgain() {
        val p = policy(DuckMode.DUCK)
        p.onSpeak(0)
        p.onTick(false, 100)
        assertEquals(Step.Release, p.onTick(false, 100 + DuckPolicy.QUIET_MS))
        assertEquals(Step.Acquire(DuckMode.DUCK), p.onSpeak(5000))
    }

    @Test fun turningOffWhileHeldReleasesAtOnce() {
        val p = policy(DuckMode.DUCK)
        p.onSpeak(0)
        assertEquals(Step.Release, p.setMode(DuckMode.OFF, 10))
        assertFalse(p.isHeld)
        assertEquals(Step.None, p.onSpeak(20))
    }

    @Test fun changingKindWhileHeldReacquiresTheNewKind() {
        val p = policy(DuckMode.DUCK)
        p.onSpeak(0)
        assertEquals(Step.Acquire(DuckMode.PAUSE), p.setMode(DuckMode.PAUSE, 10))
        assertTrue(p.isHeld)
        assertEquals(Step.None, p.onSpeak(20)) // đang giữ đúng kiểu mới
    }

    @Test fun changingModeWhileNotHeldOnlyRemembersIt() {
        val p = DuckPolicy()
        assertEquals(Step.None, p.setMode(DuckMode.DUCK, 0))
        assertEquals(Step.None, p.setMode(DuckMode.DUCK, 1)) // đặt lại cùng chế độ: không việc gì
        assertEquals(Step.Acquire(DuckMode.DUCK), p.onSpeak(2))
    }

    @Test fun holdingTooLongReleasesEvenIfStillSpeaking() {
        val p = policy(DuckMode.DUCK)
        p.onSpeak(0)
        assertEquals(Step.None, p.onTick(speaking = true, nowMs = DuckPolicy.MAX_HOLD_MS - 1))
        assertEquals(Step.Release, p.onTick(speaking = true, nowMs = DuckPolicy.MAX_HOLD_MS))
        // Chốt chặn chỉ trả; lời đọc kế tiếp xin lại như thường.
        assertEquals(Step.Acquire(DuckMode.DUCK), p.onSpeak(DuckPolicy.MAX_HOLD_MS + 1))
    }

    /** Mọi lần đổi cài đặt đều gọi lại setMode với chế độ cũ: đang giữ thì không được xin lại (nhạc nền sẽ lên xuống một nhịp). */
    @Test fun settingTheSameModeWhileHeldDoesNothing() {
        for (mode in listOf(DuckMode.DUCK, DuckMode.PAUSE)) {
            val p = policy(mode)
            p.onSpeak(0)
            assertTrue(p.isHeld)
            assertEquals(Step.None, p.setMode(mode, 5))
            assertTrue(p.isHeld)
        }
    }

    /** Giờ thật là uptime của máy (hàng giờ, hàng ngày), không phải số nhỏ: mọi mốc phải tính từ lúc xin tiêu điểm, không từ số 0. */
    @Test fun timersCountFromTheMomentOfAcquiringNotFromZero() {
        val boot = 3L * 24 * 3_600_000 // máy đã chạy 3 ngày
        val p = policy(DuckMode.DUCK)
        // Chưa giữ gì: dù giờ rất lớn, nhịp hỏi cũng không được báo "trả".
        assertEquals(Step.None, p.onTick(speaking = true, nowMs = boot))
        assertEquals(Step.None, p.onTick(speaking = false, nowMs = boot + 1))
        assertEquals(Step.Acquire(DuckMode.DUCK), p.onSpeak(boot + 10))
        assertEquals(Step.None, p.onTick(speaking = true, nowMs = boot + 10 + DuckPolicy.MAX_HOLD_MS - 1))
        assertEquals(Step.Release, p.onTick(speaking = true, nowMs = boot + 10 + DuckPolicy.MAX_HOLD_MS))
    }

    @Test fun shutdownReleasesOnlyWhenHeld() {
        val p = policy(DuckMode.DUCK)
        assertEquals(Step.None, p.onShutdown())
        p.onSpeak(0)
        assertEquals(Step.Release, p.onShutdown())
        assertEquals(Step.None, p.onShutdown())
    }

    @Test fun customTimingsAreHonoured() {
        val p = DuckPolicy(quietMs = 50, maxHoldMs = 1000).also { it.setMode(DuckMode.DUCK, 0) }
        p.onSpeak(0)
        p.onTick(false, 10)
        assertEquals(Step.Release, p.onTick(false, 60))
    }

    @Test fun prefValuesRoundTripAndUnknownMeansOff() {
        for (m in DuckMode.entries) assertEquals(m, DuckMode.fromPref(m.prefValue))
        assertEquals(0, DuckMode.OFF.prefValue)
        assertEquals(DuckMode.OFF, DuckMode.fromPref(-1))
        assertEquals(DuckMode.OFF, DuckMode.fromPref(3))
        assertEquals(DuckMode.OFF, DuckMode.fromPref(Int.MAX_VALUE))
        // Số lưu trong cài đặt/bản sao lưu không được đổi chỗ giữa các bản.
        assertEquals(listOf(0, 1, 2), DuckMode.entries.map { it.prefValue })
    }
}

package com.example.vnscreenreader.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionRetryPolicyTest {

    @Test
    fun delaysNeverShrinkAndTheFirstRetryIsQuick() {
        val d = SessionRetryPolicy.DELAYS_MS
        assertEquals(d.sorted(), d)
        // Lỗi lúc máy vừa khởi động thường tự hết sau vài giây: lần thử đầu phải nhanh.
        assertTrue(d.first() in 500L..2_000L)
    }

    @Test
    fun theWholeScheduleIsAboutTwoMinutesSoAPermanentFailureDoesNotLoopForever() {
        val total = SessionRetryPolicy.DELAYS_MS.sum()
        assertTrue("tổng $total ms", total in 60_000L..300_000L)
    }

    @Test
    fun everyAttemptHasItsDelayThenNull() {
        val d = SessionRetryPolicy.DELAYS_MS
        for (i in d.indices) assertEquals(d[i], SessionRetryPolicy.delayBefore(i))
        assertNull(SessionRetryPolicy.delayBefore(d.size))
        assertNull(SessionRetryPolicy.delayBefore(d.size + 100))
    }

    @Test
    fun anInvalidAttemptNumberHasNoDelay() {
        assertNull(SessionRetryPolicy.delayBefore(-1))
        assertNull(SessionRetryPolicy.delayBefore(Int.MIN_VALUE))
    }
}

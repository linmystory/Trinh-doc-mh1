package com.example.vnscreenreader.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FailureGateTest {

    @Test
    fun reportsOnlyWhenThresholdIsReached() {
        val gate = FailureGate(threshold = 3)
        assertFalse(gate.failed(CameraMode.OBJECT))
        assertFalse(gate.failed(CameraMode.OBJECT))
        assertTrue(gate.failed(CameraMode.OBJECT))
    }

    @Test
    fun reportsExactlyOncePerStreak() {
        val gate = FailureGate(threshold = 2)
        val reports = (1..50).count { gate.failed(CameraMode.TEXT) }
        assertEquals("một chuỗi lỗi chỉ được báo một lần, không lặp mỗi khung", 1, reports)
    }

    @Test
    fun aSuccessfulFrameClearsTheStreakAndAllowsAnotherReport() {
        val gate = FailureGate(threshold = 2)
        assertFalse(gate.failed(CameraMode.OBJECT))
        gate.succeeded()
        assertFalse("lỗi lẻ tẻ xen kẽ thành công không bao giờ được báo", gate.failed(CameraMode.OBJECT))
        assertTrue(gate.failed(CameraMode.OBJECT))
        gate.succeeded()
        assertFalse(gate.failed(CameraMode.OBJECT))
        assertTrue("sau khi hồi phục rồi hỏng lại thì được báo lại", gate.failed(CameraMode.OBJECT))
    }

    @Test
    fun changingModeStartsANewStreak() {
        val gate = FailureGate(threshold = 2)
        assertFalse(gate.failed(CameraMode.OBJECT))
        assertFalse("lỗi của chế độ trước không được cộng sang chế độ mới", gate.failed(CameraMode.TEXT))
        assertTrue(gate.failed(CameraMode.TEXT))
    }

    @Test
    fun resetForgetsEverything() {
        val gate = FailureGate(threshold = 2)
        assertFalse(gate.failed(CameraMode.COLOR))
        assertTrue(gate.failed(CameraMode.COLOR))
        gate.reset()
        assertFalse(gate.failed(CameraMode.COLOR))
        assertTrue(gate.failed(CameraMode.COLOR))
    }

    @Test
    fun thresholdOfOneReportsImmediately() {
        val gate = FailureGate(threshold = 1)
        assertTrue(gate.failed(CameraMode.TEXT))
        assertFalse(gate.failed(CameraMode.TEXT))
    }

    @Test
    fun defaultThresholdIsThree() {
        val gate = FailureGate()
        assertFalse(gate.failed(CameraMode.TEXT))
        assertFalse(gate.failed(CameraMode.TEXT))
        assertTrue(gate.failed(CameraMode.TEXT))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsAThresholdBelowOne() {
        FailureGate(threshold = 0)
    }
}

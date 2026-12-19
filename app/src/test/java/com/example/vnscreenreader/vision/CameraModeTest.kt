package com.example.vnscreenreader.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraModeTest {
    @Test fun orderIsStableBecauseItIsAlsoTheSavedIndexAndTheButtonOrder() {
        assertEquals(listOf("TEXT", "OBJECT", "COLOR", "CODE"), CameraMode.entries.map { it.name })
        assertEquals(CameraMode.CODE, CameraMode.fromOrdinal(3))
        assertEquals(CameraMode.TEXT, CameraMode.fromOrdinal(99))
        assertEquals(CameraMode.TEXT, CameraMode.fromOrdinal(-1))
    }

    @Test fun codeModeNeedsASharpImageAndHasItsOwnLabel() {
        assertTrue(CameraMode.CODE.expectsDetail)
        assertTrue(CameraMode.entries.all { it.intervalMs > 0 })
        assertEquals(CameraMode.entries.size, CameraMode.entries.map { it.label }.toSet().size)
        assertEquals("Quét mã QR, mã vạch", CameraMode.CODE.label)
    }
}

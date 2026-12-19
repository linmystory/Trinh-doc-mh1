package com.example.vnscreenreader.vision

import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameQualityTest {
    private fun frame(w: Int, h: Int, rowStride: Int = w, pixelStride: Int = 1, pad: Int = 0, f: (Int, Int) -> Int): ByteBuffer {
        val a = ByteArray(rowStride * h) { pad.toByte() }
        for (y in 0 until h) for (x in 0 until w) a[y * rowStride + x * pixelStride] = f(x, y).toByte()
        return ByteBuffer.wrap(a)
    }

    @Test fun darkAndBrightFramesAreReported() {
        val dark = FrameQuality.analyze(frame(64, 48) { _, _ -> 0 }, 64, 48, 64)!!
        assertEquals(0f, dark.meanLuma, 0.01f)
        assertEquals(FrameQuality.Verdict.TOO_DARK, FrameQuality.verdict(dark, expectDetail = true))
        val bright = FrameQuality.analyze(frame(64, 48) { _, _ -> 255 }, 64, 48, 64)!!
        assertEquals(255f, bright.meanLuma, 0.01f)
        assertEquals(FrameQuality.Verdict.TOO_BRIGHT, FrameQuality.verdict(bright, expectDetail = false))
    }

    @Test fun flatSceneIsBlurryOnlyWhenDetailIsExpected() {
        val flat = FrameQuality.analyze(frame(64, 48) { _, _ -> 128 }, 64, 48, 64)!!
        assertEquals(0f, flat.sharpness, 0.001f)
        assertEquals(FrameQuality.Verdict.BLURRY, FrameQuality.verdict(flat, expectDetail = true))
        assertEquals(FrameQuality.Verdict.OK, FrameQuality.verdict(flat, expectDetail = false))
    }

    @Test fun sharpEdgesScoreFarHigherThanASmoothRamp() {
        val stripes = FrameQuality.analyze(frame(64, 48) { x, y -> if ((x + y) % 2 == 0) 0 else 255 }, 64, 48, 64, step = 1)!!
        val ramp = FrameQuality.analyze(frame(64, 48) { x, _ -> x * 255 / 63 }, 64, 48, 64, step = 1)!!
        assertTrue("${stripes.sharpness}", stripes.sharpness > 10_000f)
        assertTrue("${ramp.sharpness}", ramp.sharpness < FrameQuality.BLUR_VARIANCE)
        assertEquals(FrameQuality.Verdict.OK, FrameQuality.verdict(stripes, expectDetail = true))
        assertEquals(FrameQuality.Verdict.BLURRY, FrameQuality.verdict(ramp, expectDetail = true))
    }

    @Test fun rowPaddingIsIgnored() {
        // Phần đệm cuối mỗi hàng là 255 nhưng nội dung là 100: trung bình phải là 100, không bị phần đệm kéo lên.
        val s = FrameQuality.analyze(frame(64, 48, rowStride = 80, pad = 255) { _, _ -> 100 }, 64, 48, 80)!!
        assertEquals(100f, s.meanLuma, 0.01f)
    }

    @Test fun pixelStrideIsHonoured() {
        val s = FrameQuality.analyze(frame(32, 32, rowStride = 64, pixelStride = 2, pad = 255) { _, _ -> 60 }, 32, 32, 64, pixelStride = 2)!!
        assertEquals(60f, s.meanLuma, 0.01f)
    }

    @Test fun invalidInputNeverThrows() {
        val buf = frame(64, 48) { _, _ -> 10 }
        assertNull(FrameQuality.analyze(buf, 4, 4, 64))
        assertNull(FrameQuality.analyze(buf, 64, 48, 32)) // bước hàng nhỏ hơn bề rộng
        assertNull(FrameQuality.analyze(buf, 64, 100, 64)) // bộ đệm ngắn hơn cần
        assertNull(FrameQuality.analyze(buf, 64, 48, 64, step = 0))
        assertNull(FrameQuality.analyze(buf, 64, 48, 64, pixelStride = 0))
        assertNull(FrameQuality.analyze(buf, Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE))
        assertNotNull(FrameQuality.analyze(buf, 64, 48, 64, step = 100))
    }
}

package com.example.vnscreenreader.vision

import com.example.vnscreenreader.core.S
import com.example.vnscreenreader.core.t
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudPolicyTest {
    private fun state(
        enabled: Boolean = true, hasKey: Boolean = true, modelOk: Boolean = true,
        consent: ConsentMode = ConsentMode.ASK_EACH_TIME, ack: Boolean = true,
    ) = CloudState(enabled, hasKey, modelOk, consent, ack)

    @Test fun nothingIsSentUnlessEnabledAndConfigured() {
        assertEquals(CloudGate.NotReady, CloudPolicy.gate(state(enabled = false)))
        assertEquals(CloudGate.NotReady, CloudPolicy.gate(state(hasKey = false)))
        assertEquals(CloudGate.NotReady, CloudPolicy.gate(state(modelOk = false)))
        // Chưa cấu hình thì không bao giờ hỏi/đòi đồng ý, kể cả khi đã chọn "luôn cho phép".
        assertEquals(CloudGate.NotReady, CloudPolicy.gate(state(enabled = false, consent = ConsentMode.ALWAYS, ack = true)))
    }

    @Test fun firstUseNoticeComesBeforeAnythingElse() {
        assertEquals(CloudGate.FirstUseNotice, CloudPolicy.gate(state(ack = false)))
        assertEquals(CloudGate.FirstUseNotice, CloudPolicy.gate(state(ack = false, consent = ConsentMode.ALWAYS)))
    }

    @Test fun consentModeDecidesBetweenAskingAndGoing() {
        assertEquals(CloudGate.AskThisTime, CloudPolicy.gate(state()))
        assertEquals(CloudGate.Go, CloudPolicy.gate(state(consent = ConsentMode.ALWAYS)))
    }

    @Test fun consentPrefsRoundTripAndUnknownValuesAreSafe() {
        ConsentMode.entries.forEach { assertEquals(it, ConsentMode.fromPref(it.pref)) }
        assertEquals(ConsentMode.ASK_EACH_TIME, ConsentMode.fromPref(99)) // lạ thì hỏi lại (an toàn hơn là cho phép)
    }

    @Test fun providerIdsRoundTripAndUnknownFallsBackToGemini() {
        CloudProvider.entries.forEach { assertEquals(it, CloudProvider.fromId(it.id)) }
        assertEquals(CloudProvider.GEMINI, CloudProvider.fromId("nonsense"))
        assertEquals(CloudProvider.GEMINI, CloudProvider.fromId(null))
        assertTrue(CloudProvider.OPENAI.needsModelInput)
        assertFalse(CloudProvider.GEMINI.needsModelInput)
        assertTrue(CloudProvider.entries.all { ModelRules.sanitize(it.defaultModel) != null || it.defaultModel.isEmpty() })
    }

    @Test fun apiKeysAreNormalizedAndStrictlyValidated() {
        val k = "AIzaSyA-1234567890abcdefghijklmnop"
        assertEquals(k, ApiKeyRules.normalize(k))
        assertEquals(k, ApiKeyRules.normalize("  $k\n"))
        assertEquals(k, ApiKeyRules.normalize("\"$k\""))
        assertEquals(k, ApiKeyRules.normalize("'$k'"))
        assertNull(ApiKeyRules.normalize("short"))
        assertNull(ApiKeyRules.normalize("this is a sentence pasted by mistake"))
        assertNull(ApiKeyRules.normalize("${k}tiếng-việt"))
        assertNull(ApiKeyRules.normalize("a".repeat(ApiKeyRules.MAX_LENGTH + 1)))
        assertNull(ApiKeyRules.normalize(""))
        assertNull(ApiKeyRules.normalize(null))
    }

    @Test fun imageScalingNeverUpscalesAndKeepsTheAspectRatio() {
        assertEquals(1280 to 960, ImageScaler.targetSize(4000, 3000, 1280))
        assertEquals(960 to 1280, ImageScaler.targetSize(3000, 4000, 1280))
        assertEquals(800 to 600, ImageScaler.targetSize(800, 600, 1280))
        assertEquals(1280 to 1, ImageScaler.targetSize(10_000, 1, 1280))
    }

    @Test fun decodeSampleSizeKeepsEnoughPixels() {
        assertEquals(2, ImageScaler.sampleSize(4000, 3000, 1280))
        assertEquals(1, ImageScaler.sampleSize(1000, 800, 1280))
        assertEquals(8, ImageScaler.sampleSize(12_000, 9_000, 1280))
        assertTrue(ImageScaler.decodable(8000, 6000))
        assertFalse(ImageScaler.decodable(0, 10))
        assertFalse(ImageScaler.decodable(-1, 10))
        assertFalse(ImageScaler.decodable(20_000, 20_000)) // 400 triệu điểm ảnh
    }

    @Test fun shareFilesUseAFixedNamePatternAndExpire() {
        assertEquals("IMG_19700101_000000.jpg", ShareFiles.fileName(0))
        assertTrue(ShareFiles.isOurs(ShareFiles.fileName(1_800_000_000_000L)))
        assertFalse(ShareFiles.isOurs("../IMG_20261208_101112.jpg"))
        assertFalse(ShareFiles.isOurs("IMG_1.jpg"))
        assertFalse(ShareFiles.isOurs("notes.txt"))
        assertFalse(ShareFiles.isStale(10_000, 9_000))
        assertTrue(ShareFiles.isStale(ShareFiles.MAX_AGE_MS + 2, 1))
        assertTrue(ShareFiles.isStale(10, 0)) // không rõ ngày sửa: coi là cũ
    }

    @Test fun secretEnvelopeRoundTripsAndRejectsGarbage() {
        val iv = ByteArray(12) { it.toByte() }
        val ct = ByteArray(40) { (it * 3).toByte() }
        val (iv2, ct2) = SecretEnvelope.decode(SecretEnvelope.encode(iv, ct))!!
        assertArrayEquals(iv, iv2)
        assertArrayEquals(ct, ct2)
        assertNull(SecretEnvelope.decode(null))
        assertNull(SecretEnvelope.decode(""))
        assertNull(SecretEnvelope.decode("v2:AAAA:BBBB"))
        assertNull(SecretEnvelope.decode("v1:AAAA"))
        assertNull(SecretEnvelope.decode("v1:AAAA:BBBB:CCCC"))
        assertNull(SecretEnvelope.decode("v1:!!!:???"))
        assertNull(SecretEnvelope.decode("v1::BBBB"))
    }

    @Test fun sceneSpeechOrdersPartsAndSkipsAPositionlessObjectList() {
        val withPos = SceneResult("Một cái bàn.", listOf(SceneObject("cốc", Placement.CENTER)), "MUỐI", listOf("Bếp nóng"))
        assertEquals("Một cái bàn. Vật thể: cốc, ở giữa. Chữ trong ảnh: MUỐI. Lưu ý: Bếp nóng", ScenePhrases.scene(withPos))
        val noPos = SceneResult("Một cái bàn.", listOf(SceneObject("cốc", null)), "", emptyList())
        assertEquals("Một cái bàn", ScenePhrases.scene(noPos))
        assertEquals("", ScenePhrases.objectsSentence(emptyList()))
        assertEquals(t(S.CAM_OBJECTS, "cốc, ở giữa"), ScenePhrases.objectsSentence(listOf(SceneObject("cốc", Placement.CENTER))))
        val many = (1..10).map { SceneObject("v$it", Placement.CENTER) }
        assertEquals(ScenePhrases.MAX_SPOKEN_OBJECTS, ScenePhrases.objectList(many).split(". ").size)
    }

    @Test fun cameraModesRestoreSafely() {
        assertEquals(CameraMode.COLOR, CameraMode.fromOrdinal(CameraMode.COLOR.ordinal))
        assertEquals(CameraMode.TEXT, CameraMode.fromOrdinal(-1))
        assertEquals(CameraMode.TEXT, CameraMode.fromOrdinal(99))
        assertTrue(CameraMode.entries.all { it.label.isNotBlank() && it.intervalMs > 0 })
    }
}

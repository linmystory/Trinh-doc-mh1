package com.example.vnscreenreader.vision

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudTranslationPolicyTest {
    private fun state(
        enabled: Boolean = true, hasKey: Boolean = true, modelOk: Boolean = true,
        consent: ConsentMode = ConsentMode.ASK_EACH_TIME, ack: Boolean = true,
    ) = CloudState(enabled, hasKey, modelOk, consent, ack)

    @Test
    fun translationNeedsEverythingAndItsOwnConsent() {
        assertTrue(CloudPolicy.translationReady(state(), translationAllowed = true))
        assertFalse("chưa đồng ý riêng cho việc dịch", CloudPolicy.translationReady(state(), translationAllowed = false))
        assertFalse(CloudPolicy.translationReady(state(enabled = false), true))
        assertFalse(CloudPolicy.translationReady(state(hasKey = false), true))
        assertFalse(CloudPolicy.translationReady(state(modelOk = false), true))
    }

    @Test
    fun thePhotoConsentSettingsDoNotGrantTranslation() {
        // Đã bấm "luôn cho phép gửi ảnh" cũng không có nghĩa là cho phép gửi chữ trên màn hình đi dịch, và ngược lại.
        for (consent in ConsentMode.entries) {
            for (ack in listOf(true, false)) {
                assertFalse("$consent/$ack", CloudPolicy.translationReady(state(consent = consent, ack = ack), translationAllowed = false))
                assertTrue("$consent/$ack", CloudPolicy.translationReady(state(consent = consent, ack = ack), translationAllowed = true))
            }
        }
    }

    @Test
    fun theTimeoutsNestSoTheOuterOneNeverCutsALegitimateRead() {
        assertTrue(CloudPolicy.TRANSLATE_CONNECT_TIMEOUT_MS > 0)
        assertTrue(CloudPolicy.TRANSLATE_CONNECT_TIMEOUT_MS < CloudPolicy.TRANSLATE_READ_TIMEOUT_MS)
        // Gemini có đường lùi (hai lần gọi): tổng phải đủ rộng hơn một lần đọc.
        assertTrue(CloudPolicy.TRANSLATE_TOTAL_TIMEOUT_MS > CloudPolicy.TRANSLATE_READ_TIMEOUT_MS.toLong())
        assertTrue("tổng không quá 30 giây để người dùng không chờ vô hạn", CloudPolicy.TRANSLATE_TOTAL_TIMEOUT_MS <= 30_000L)
    }
}

package com.example.vnscreenreader.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslationMessagesTest {
    private val names: (List<String>) -> String = { it.joinToString(" và ") }

    private fun say(result: TranslationResult) = TranslationMessages.forNoTranslation(result, names)

    @Test
    fun nothingIsSaidWhenThereIsATranslationOrTheWorkWasCancelled() {
        assertNull(say(TranslationResult.Translated("x", EngineKind.ON_DEVICE, false)))
        assertNull(say(TranslationResult.Cancelled))
    }

    @Test
    fun notNeededDistinguishesTheTargetLanguageFromPlainNothing() {
        assertEquals(t(S.MSG_TR_SAME), say(TranslationResult.NotNeeded(NotNeededReason.SAME_LANGUAGE)))
        assertEquals(t(S.MSG_TR_NOTHING), say(TranslationResult.NotNeeded(NotNeededReason.NOT_TEXT)))
        assertEquals(t(S.MSG_TR_NOTHING), say(TranslationResult.NotNeeded(NotNeededReason.SOURCE_MISMATCH)))
        assertNotEquals(t(S.MSG_TR_SAME), t(S.MSG_TR_NOTHING))
    }

    @Test
    fun failuresAndUnavailableReasonsHaveTheirOwnWording() {
        assertEquals(t(S.MSG_TR_FAILED), say(TranslationResult.Failed("whatever")))
        assertEquals(t(S.MSG_TR_MODEL_DOWNLOAD, "vi và en"), say(TranslationResult.Unavailable(UnavailableReason.MODEL_DOWNLOADING, listOf("vi", "en"))))
        assertEquals(t(S.CLOUD_ERR_OFFLINE), say(TranslationResult.Unavailable(UnavailableReason.OFFLINE)))
        assertEquals(t(S.CLOUD_ERR_LIMIT), say(TranslationResult.Unavailable(UnavailableReason.RATE_LIMITED)))
        for (reason in listOf(UnavailableReason.NOT_ALLOWED, UnavailableReason.NOT_READY, UnavailableReason.MODEL_MISSING, UnavailableReason.UNSUPPORTED_PAIR)) {
            assertEquals("reason=$reason", t(S.MSG_TR_NEED_SETUP), say(TranslationResult.Unavailable(reason)))
        }
    }

    @Test
    fun everyKindOfResultIsHandledAndNeverReadsOutTheFailureDetail() {
        for (reason in UnavailableReason.entries) {
            val said = say(TranslationResult.Unavailable(reason, listOf("vi")))
            assertNotNull("reason=$reason", said)
            assertTrue("reason=$reason", said!!.isNotBlank())
        }
        // Mã lỗi nội bộ chỉ để ghi nhật ký: không được lọt vào lời đọc.
        assertTrue(!say(TranslationResult.Failed("http_500_secret"))!!.contains("secret"))
    }

    @Test
    fun modelEventsNameTheLanguages() {
        assertEquals(t(S.MSG_TR_MODEL_DOWNLOAD, "vi và en"), TranslationMessages.forModelEvent(ModelEvent.Downloading(listOf("vi", "en")), names))
        assertEquals(t(S.MSG_TR_MODEL_READY, "vi"), TranslationMessages.forModelEvent(ModelEvent.Ready(listOf("vi")), names))
        assertEquals(t(S.MSG_TR_MODEL_FAILED, "ja"), TranslationMessages.forModelEvent(ModelEvent.Failed(listOf("ja")), names))
        assertTrue(t(S.MSG_TR_MODEL_READY, "vi").contains("vi"))
    }
}

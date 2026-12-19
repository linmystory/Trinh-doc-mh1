package com.example.vnscreenreader.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationScreenModeTest {
    private val noQuiet = QuietRules(false, false, false, false)
    private val calm = NotificationContext(fingerDown = false, inCall = false, dnd = false, mediaPlaying = false)

    private fun decide(
        screenOn: Boolean,
        mode: NotificationScreenMode? = null,
        master: Boolean = true,
        black: List<String> = emptyList(),
        white: List<String> = emptyList(),
        text: String = "Zalo: Mẹ gọi",
    ) = if (mode == null) {
        // Không truyền chế độ: phải giữ hành vi từ các bản trước (chỉ đọc khi màn hình sáng).
        NotificationRules.shouldRead(screenOn, master, noQuiet, { calm }, text, black, white)
    } else {
        NotificationRules.shouldRead(screenOn, master, noQuiet, { calm }, text, black, white, screenMode = mode)
    }

    @Test fun defaultIsScreenOnOnlyLikeEveryEarlierVersion() {
        assertEquals(NotificationScreenMode.SCREEN_ON, NotificationScreenMode.fromPref(0))
        assertEquals(0, NotificationScreenMode.SCREEN_ON.prefValue)
        assertTrue(decide(screenOn = true))
        assertFalse(decide(screenOn = false))
    }

    @Test fun eachModeAllowsTheRightScreenState() {
        assertTrue(NotificationScreenMode.SCREEN_ON.allows(true))
        assertFalse(NotificationScreenMode.SCREEN_ON.allows(false))
        assertFalse(NotificationScreenMode.SCREEN_OFF.allows(true))
        assertTrue(NotificationScreenMode.SCREEN_OFF.allows(false))
        assertTrue(NotificationScreenMode.BOTH.allows(true))
        assertTrue(NotificationScreenMode.BOTH.allows(false))
    }

    @Test fun shouldReadFollowsTheChosenMode() {
        assertTrue(decide(true, NotificationScreenMode.SCREEN_ON))
        assertFalse(decide(false, NotificationScreenMode.SCREEN_ON))
        assertFalse(decide(true, NotificationScreenMode.SCREEN_OFF))
        assertTrue(decide(false, NotificationScreenMode.SCREEN_OFF))
        assertTrue(decide(true, NotificationScreenMode.BOTH))
        assertTrue(decide(false, NotificationScreenMode.BOTH))
    }

    @Test fun otherRulesStillApplyWhateverTheMode() {
        val black = KeywordList.parse("quảng cáo")
        val white = KeywordList.parse("ngân hàng")
        for (mode in NotificationScreenMode.entries) {
            val allowedScreen = mode != NotificationScreenMode.SCREEN_OFF // trạng thái màn hình mà chế độ này cho phép
            assertFalse(mode.name, decide(allowedScreen, mode, master = false)) // công tắc chính tắt: không đọc
            assertTrue(mode.name, decide(allowedScreen, mode, master = true))
        }
        // Danh sách chặn thắng mọi thứ, kể cả khi màn hình đang ở trạng thái được phép.
        assertFalse(decide(false, NotificationScreenMode.BOTH, black = black, text = "Shop: quảng cáo"))
        assertFalse(decide(true, NotificationScreenMode.BOTH, black = black, text = "Shop: quảng cáo"))
        // Danh sách luôn đọc chỉ vượt qua công tắc chính, KHÔNG vượt qua luật màn hình.
        assertFalse(decide(false, NotificationScreenMode.SCREEN_ON, master = false, white = white, text = "Ngân hàng: OTP"))
        assertTrue(decide(false, NotificationScreenMode.SCREEN_OFF, master = false, white = white, text = "Ngân hàng: OTP"))
        assertFalse(decide(true, NotificationScreenMode.SCREEN_OFF, master = false, white = white, text = "Ngân hàng: OTP"))
    }

    @Test fun unknownStoredValuesFallBackToTheDefault() {
        for (bad in listOf(-1, 3, 99, Int.MIN_VALUE, Int.MAX_VALUE)) {
            assertEquals(NotificationScreenMode.SCREEN_ON, NotificationScreenMode.fromPref(bad))
        }
        for (m in NotificationScreenMode.entries) assertEquals(m, NotificationScreenMode.fromPref(m.prefValue))
        // Số lưu trong cài đặt/bản sao lưu không được đổi chỗ giữa các bản.
        assertEquals(listOf(0, 1, 2), NotificationScreenMode.entries.map { it.prefValue })
    }
}

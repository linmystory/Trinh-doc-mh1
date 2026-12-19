package com.example.vnscreenreader.core

import com.example.vnscreenreader.core.CallActionPolicy.CallState
import com.example.vnscreenreader.core.CallActionPolicy.Explicit
import com.example.vnscreenreader.core.CallActionPolicy.MediaGesture
import org.junit.Assert.assertEquals
import org.junit.Test

class CallActionPolicyTest {

    /** Hằng của android.jar được nhúng lúc biên dịch nên so được ở đây mà không cần Android lúc chạy: bắt ngay nếu khai báo lại sai số. */
    @Test fun modeConstantsMatchTheRealAndroidValues() {
        assertEquals(android.media.AudioManager.MODE_NORMAL, CallActionPolicy.MODE_NORMAL)
        assertEquals(android.media.AudioManager.MODE_RINGTONE, CallActionPolicy.MODE_RINGTONE)
        assertEquals(android.media.AudioManager.MODE_IN_CALL, CallActionPolicy.MODE_IN_CALL)
        assertEquals(android.media.AudioManager.MODE_IN_COMMUNICATION, CallActionPolicy.MODE_IN_COMMUNICATION)
    }

    @Test fun audioModeMapsToCallState() {
        assertEquals(CallState.RINGING, CallActionPolicy.stateOf(CallActionPolicy.MODE_RINGTONE))
        assertEquals(CallState.IN_CALL, CallActionPolicy.stateOf(CallActionPolicy.MODE_IN_CALL))
        assertEquals(CallState.IN_CALL, CallActionPolicy.stateOf(CallActionPolicy.MODE_IN_COMMUNICATION))
        assertEquals(CallState.OTHER, CallActionPolicy.stateOf(CallActionPolicy.MODE_NORMAL))
    }

    @Test fun unknownAudioModesAreNeverTreatedAsACall() {
        // MODE_CALL_SCREENING (4) và các số lạ/âm: không được coi là đang đổ chuông hay đang gọi.
        for (mode in listOf(4, 5, 99, -1, Int.MIN_VALUE, Int.MAX_VALUE)) {
            assertEquals("mode=$mode", CallState.OTHER, CallActionPolicy.stateOf(mode))
        }
    }

    @Test fun mediaGestureAnswersOnlyWhileRinging() {
        assertEquals(MediaGesture.ANSWER, CallActionPolicy.forMediaGesture(CallState.RINGING))
        assertEquals(MediaGesture.PLAY_PAUSE, CallActionPolicy.forMediaGesture(CallState.OTHER))
    }

    @Test fun mediaGestureNeverEndsACall() {
        // Đang đàm thoại: hai ngón chạm hai lần vẫn là phát/tạm dừng nhạc, tuyệt đối không cúp máy.
        assertEquals(MediaGesture.PLAY_PAUSE, CallActionPolicy.forMediaGesture(CallState.IN_CALL))
        assertEquals(MediaGesture.values().toSet(), setOf(MediaGesture.ANSWER, MediaGesture.PLAY_PAUSE))
    }

    @Test fun explicitGestureAnswersEndsOrJustSends() {
        assertEquals(Explicit.ANSWER, CallActionPolicy.forExplicit(CallState.RINGING))
        assertEquals(Explicit.END, CallActionPolicy.forExplicit(CallState.IN_CALL))
        // Không rõ trạng thái (ví dụ chuông im lặng, gọi qua ứng dụng): người dùng đã yêu cầu rõ nên vẫn gửi nút.
        assertEquals(Explicit.SEND, CallActionPolicy.forExplicit(CallState.OTHER))
    }
}

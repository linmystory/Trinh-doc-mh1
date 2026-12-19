package com.example.vnscreenreader.core

import com.example.vnscreenreader.core.TtsHealthPolicy.Action
import com.example.vnscreenreader.core.TtsStallDetector.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TtsHealthPolicyTest {

    private fun assess(
        busyMs: Long = 0,
        ready: Boolean = true,
        connectingMs: Long = 0,
        failures: Int = 0,
        stall: Verdict = Verdict.HEALTHY,
    ): Action = TtsHealthPolicy.assess(busyMs, ready, connectingMs, failures, stall)

    // ---- Hạn khởi tạo ----

    @Test
    fun initTimeoutStartsAt20SecondsAndGrows10SecondsPerFailureUpTo60() {
        assertEquals(20_000L, TtsHealthPolicy.initTimeoutMs(0))
        assertEquals(30_000L, TtsHealthPolicy.initTimeoutMs(1))
        assertEquals(40_000L, TtsHealthPolicy.initTimeoutMs(2))
        assertEquals(50_000L, TtsHealthPolicy.initTimeoutMs(3))
        assertEquals(60_000L, TtsHealthPolicy.initTimeoutMs(4))
        assertEquals("không vượt mức tối đa", 60_000L, TtsHealthPolicy.initTimeoutMs(5))
        assertEquals(60_000L, TtsHealthPolicy.initTimeoutMs(1_000))
    }

    @Test
    fun initTimeoutToleratesNegativeAndHugeFailureCounts() {
        assertEquals(20_000L, TtsHealthPolicy.initTimeoutMs(-1))
        assertEquals(20_000L, TtsHealthPolicy.initTimeoutMs(Int.MIN_VALUE))
        assertEquals("không tràn số", 60_000L, TtsHealthPolicy.initTimeoutMs(Int.MAX_VALUE))
    }

    // ---- Chưa sẵn sàng: chỉ hạn khởi tạo tính ----

    @Test
    fun whileConnectingASlowCommandIsNormalAndNeverTriggersTheStuckWorkerRule() {
        // Lúc vừa khởi động máy một lệnh TTS từng chậm gần 14 giây mà engine vẫn bình thường: không được coi là treo trước hạn khởi tạo.
        assertEquals(Action.NONE, assess(busyMs = 14_000, ready = false, connectingMs = 14_500))
        assertEquals(Action.NONE, assess(busyMs = 19_000, ready = false, connectingMs = 19_999))
    }

    @Test
    fun whileConnectingAStallVerdictIsIgnored() {
        assertEquals(Action.NONE, assess(ready = false, connectingMs = 5_000, stall = Verdict.START_STALLED))
        assertEquals(Action.NONE, assess(ready = false, connectingMs = 5_000, stall = Verdict.PLAY_OVERRUN))
    }

    @Test
    fun theInitDeadlineIsInclusive() {
        assertEquals(Action.NONE, assess(ready = false, connectingMs = 19_999))
        assertEquals(Action.INIT_TIMEOUT, assess(ready = false, connectingMs = 20_000))
        assertEquals(Action.INIT_TIMEOUT, assess(ready = false, connectingMs = 90_000, busyMs = 90_000))
    }

    @Test
    fun anInitTimeoutIsDeclaredEvenWhenTheWorkerIsIdle() {
        // Engine không bao giờ gọi onInit: luồng TTS đã rảnh (constructor đã trả về) nhưng không có tiếng trả lời.
        assertEquals(Action.INIT_TIMEOUT, assess(busyMs = 0, ready = false, connectingMs = 25_000))
    }

    @Test
    fun eachFailureGivesTheNextConnectionMoreTime() {
        assertEquals(Action.INIT_TIMEOUT, assess(ready = false, connectingMs = 25_000, failures = 0))
        assertEquals(Action.NONE, assess(ready = false, connectingMs = 25_000, failures = 1))
        assertEquals(Action.INIT_TIMEOUT, assess(ready = false, connectingMs = 30_000, failures = 1))
        assertEquals(Action.NONE, assess(ready = false, connectingMs = 59_999, failures = 10))
        assertEquals(Action.INIT_TIMEOUT, assess(ready = false, connectingMs = 60_000, failures = 10))
    }

    // ---- Đã sẵn sàng ----

    @Test
    fun aHealthyReadyEngineNeedsNothing() {
        assertEquals(Action.NONE, assess())
        assertEquals(Action.NONE, assess(busyMs = 50))
        assertEquals(Action.NONE, assess(busyMs = TtsHealthPolicy.WORKER_STUCK_MS - 1))
    }

    @Test
    fun aWorkerStuckInOneCommandForTooLongWhileReadyIsReported() {
        assertEquals(Action.WORKER_STUCK, assess(busyMs = TtsHealthPolicy.WORKER_STUCK_MS))
        assertEquals(Action.WORKER_STUCK, assess(busyMs = 10 * TtsHealthPolicy.WORKER_STUCK_MS))
    }

    @Test
    fun aStuckWorkerOutranksAStallVerdict() {
        assertEquals(Action.WORKER_STUCK, assess(busyMs = 9_000, stall = Verdict.START_STALLED))
        assertEquals(Action.WORKER_STUCK, assess(busyMs = 9_000, stall = Verdict.PLAY_OVERRUN))
    }

    @Test
    fun theStallVerdictsMapOneToOne() {
        assertEquals(Action.NONE, assess(stall = Verdict.HEALTHY))
        assertEquals(Action.START_STALLED, assess(stall = Verdict.START_STALLED))
        assertEquals(Action.PLAY_OVERRUN, assess(stall = Verdict.PLAY_OVERRUN))
    }

    @Test
    fun everyVerdictAndEveryActionIsCoveredByTheMapping() {
        // Thêm một Verdict mới mà quên ánh xạ sang Action sẽ làm biên dịch lỗi (when không đủ nhánh); bài này khóa thêm số lượng để ai thêm giá trị phải xem lại chính sách.
        assertEquals(3, Verdict.values().size)
        assertEquals(5, Action.values().size)
        for (verdict in Verdict.values()) assess(stall = verdict)
    }

    // ---- Khi nào dừng canh ----

    @Test
    fun keepWatchingWhileNotReady() {
        assertTrue(TtsHealthPolicy.keepWatching(ready = false, outstanding = 0, workerBusyMs = 0, workerQueued = 0))
    }

    @Test
    fun anIdleReadyEngineStopsTheTickSoRestCostsNothing() {
        assertFalse(TtsHealthPolicy.keepWatching(ready = true, outstanding = 0, workerBusyMs = 0, workerQueued = 0))
    }

    @Test
    fun anyOutstandingWorkKeepsTheTickRunning() {
        assertTrue(TtsHealthPolicy.keepWatching(ready = true, outstanding = 1, workerBusyMs = 0, workerQueued = 0))
        assertTrue(TtsHealthPolicy.keepWatching(ready = true, outstanding = 0, workerBusyMs = 1, workerQueued = 0))
        assertTrue(TtsHealthPolicy.keepWatching(ready = true, outstanding = 0, workerBusyMs = 0, workerQueued = 1))
    }

    // ---- Quan hệ giữa các hằng ----

    @Test
    fun theDocumentedTimingValuesArePinned() {
        // Người dùng cảm nhận trực tiếp các con số này (bao lâu thì máy "tự sửa giọng"): đổi chúng phải là quyết định có chủ đích, kèm sửa bài này.
        assertEquals(2_000L, TtsHealthPolicy.TICK_MS)
        assertEquals(8_000L, TtsHealthPolicy.WORKER_STUCK_MS)
    }

    @Test
    fun theTimingConstantsAreMutuallyConsistent() {
        // Nhịp canh phải dày hơn ngưỡng kẹt để phát hiện trong khoảng ngưỡng + một nhịp.
        assertTrue(TtsHealthPolicy.TICK_MS * 2 <= TtsHealthPolicy.WORKER_STUCK_MS)
        // Luồng kẹt khi đã sẵn sàng bị phát hiện sớm hơn hạn khởi tạo (engine đã chạy rồi mà kẹt là bất thường hơn lúc đang khởi tạo).
        assertTrue(TtsHealthPolicy.WORKER_STUCK_MS < TtsHealthPolicy.initTimeoutMs(0))
        // Hạn khởi tạo tăng dần, không bao giờ giảm.
        for (n in 0..8) assertTrue(TtsHealthPolicy.initTimeoutMs(n + 1) >= TtsHealthPolicy.initTimeoutMs(n))
    }
}

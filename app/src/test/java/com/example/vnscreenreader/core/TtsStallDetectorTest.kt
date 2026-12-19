package com.example.vnscreenreader.core

import com.example.vnscreenreader.core.TtsStallDetector.Verdict
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TtsStallDetectorTest {

    private val cold = TtsStallDetector.DEFAULT_COLD_START_DEADLINE_MS // 20 000
    private val warm = TtsStallDetector.DEFAULT_START_DEADLINE_MS // 12 000
    private val playBase = TtsStallDetector.DEFAULT_PLAY_BASE_MS // 20 000

    /** Một lần đọc xong bình thường để engine được coi là đã "ấm" (hạn bắt đầu về mức 12 giây). */
    private fun warmedUp(): TtsStallDetector = TtsStallDetector().also {
        it.issued("warm", expectedMs = 100, now = 0)
        it.started("warm", now = 50)
        it.ended("warm", now = 400)
    }

    @Test
    fun nothingPendingIsAlwaysHealthy() {
        val d = TtsStallDetector()
        assertEquals(Verdict.HEALTHY, d.verdict(0))
        assertEquals(Verdict.HEALTHY, d.verdict(Long.MAX_VALUE / 4))
        assertEquals(0, d.outstanding())
    }

    @Test
    fun theFirstUtteranceAfterConnectingGetsTheLongColdStartDeadline() {
        val d = TtsStallDetector()
        d.reset(now = 1_000)
        d.issued("a", 500, now = 1_000)
        assertEquals(Verdict.HEALTHY, d.verdict(1_000 + cold))
        assertEquals(Verdict.START_STALLED, d.verdict(1_000 + cold + 1))
    }

    @Test
    fun onceTheEngineHasAnsweredTheStartDeadlineDropsToTheWarmValue() {
        val d = warmedUp()
        d.issued("b", 500, now = 1_000)
        assertEquals(Verdict.HEALTHY, d.verdict(1_000 + warm))
        assertEquals(Verdict.START_STALLED, d.verdict(1_000 + warm + 1))
    }

    @Test
    fun resetMakesTheNextUtteranceColdAgainAndForgetsOldOnes() {
        val d = warmedUp()
        d.issued("old", 500, now = 1_000)
        d.reset(now = 2_000)
        assertEquals("nối engine mới bỏ mọi đoạn cũ", 0, d.outstanding())
        d.issued("new", 500, now = 2_000)
        assertEquals(Verdict.HEALTHY, d.verdict(2_000 + warm + 1)) // còn trong hạn lạnh
        assertEquals(Verdict.START_STALLED, d.verdict(2_000 + cold + 1))
    }

    @Test
    fun thePlayingUtteranceIsJudgedByItsOwnExpectedLengthPlusTheBase() {
        val d = warmedUp()
        d.issued("a", expectedMs = 1_000, now = 10_000)
        assertEquals(500L, d.started("a", now = 10_500))
        val limit = playBase + 1_000
        assertEquals(Verdict.HEALTHY, d.verdict(10_500 + limit))
        assertEquals(Verdict.PLAY_OVERRUN, d.verdict(10_500 + limit + 1))
    }

    @Test
    fun aNegativeExpectedLengthIsTreatedAsZero() {
        val d = warmedUp()
        d.issued("a", expectedMs = -5_000, now = 0)
        d.started("a", now = 0)
        assertEquals(Verdict.HEALTHY, d.verdict(playBase))
        assertEquals(Verdict.PLAY_OVERRUN, d.verdict(playBase + 1))
    }

    @Test
    fun anUtteranceQueuedBehindALongOneIsNotBlamedForTheWait() {
        // A đọc rất lâu (hợp lệ); B xếp ngay sau A. Hạn của B chỉ tính từ lúc A xong (sự kiện engine gần nhất), không từ lúc B được xếp.
        val d = warmedUp()
        d.issued("A", expectedMs = 60_000, now = 1_000)
        d.started("A", now = 1_100)
        d.issued("B", expectedMs = 100, now = 1_200)
        assertEquals("A còn trong hạn đọc, B đang chờ đúng lượt", Verdict.HEALTHY, d.verdict(50_000))
        d.ended("A", now = 50_000)
        assertEquals(Verdict.HEALTHY, d.verdict(50_000 + warm))
        assertEquals(Verdict.START_STALLED, d.verdict(50_000 + warm + 1))
    }

    @Test
    fun theWaitIsCountedFromTheLaterOfIssuedAndLastEngineEvent() {
        val d = warmedUp() // sự kiện engine gần nhất: 400
        d.issued("late", 100, now = 90_000) // xếp rất lâu sau đó
        assertEquals(Verdict.HEALTHY, d.verdict(90_000 + warm))
        assertEquals(Verdict.START_STALLED, d.verdict(90_000 + warm + 1))
    }

    @Test
    fun whileOneUtteranceIsPlayingAWaitingOneIsNeverReportedAsAStartStall() {
        val d = warmedUp()
        d.issued("A", expectedMs = 30_000, now = 0)
        d.started("A", now = 10)
        d.issued("B", expectedMs = 100, now = 20)
        // B chờ lâu hơn cả hạn bắt đầu nhưng A đang đọc trong hạn của nó.
        assertEquals(Verdict.HEALTHY, d.verdict(30_000))
    }

    @Test
    fun startedReturnsTheLatencyOrMinusOneForAnUnknownId() {
        val d = TtsStallDetector()
        d.issued("a", 100, now = 1_000)
        assertEquals(750L, d.started("a", now = 1_750))
        assertEquals("id không biết (đã hủy)", -1L, d.started("ghost", now = 2_000))
    }

    @Test
    fun aSecondStartedDoesNotMoveTheStartTime() {
        val d = warmedUp()
        d.issued("a", 0, now = 0)
        d.started("a", now = 1_000)
        d.started("a", now = 15_000) // báo lặp
        assertEquals(Verdict.PLAY_OVERRUN, d.verdict(1_000 + playBase + 1))
    }

    @Test
    fun endingAnUnknownIdIsNotAnEngineAnswer() {
        val d = TtsStallDetector()
        d.issued("a", 100, now = 0)
        d.ended("ghost", now = 19_000) // không phải phản hồi của engine với đoạn nào ta đang chờ
        assertEquals(Verdict.HEALTHY, d.verdict(cold))
        assertEquals("hạn vẫn tính từ lúc xếp, không bị đẩy lùi", Verdict.START_STALLED, d.verdict(cold + 1))
    }

    @Test
    fun clearDropsPendingWithoutChangingTheDeadlinesOrBackoff() {
        val d = TtsStallDetector()
        d.noteStallRecovery()
        d.issued("a", 100, now = 0)
        d.clear(now = 5_000) // người dùng ngắt: không phải lỗi engine
        assertEquals(0, d.outstanding())
        d.issued("b", 100, now = 5_000)
        val limit = cold * 2 // mức dãn do treo vẫn còn, engine vẫn chưa phản hồi lần nào (lạnh)
        assertEquals(Verdict.HEALTHY, d.verdict(5_000 + limit))
        assertEquals(Verdict.START_STALLED, d.verdict(5_000 + limit + 1))
    }

    @Test
    fun clearMakesTheWaitStartFromTheInterruptNotFromTheOlderIssueTime() {
        val d = warmedUp()
        d.issued("a", 100, now = 0)
        d.clear(now = 30_000)
        d.issued("b", 100, now = 29_000) // xếp "trước" mốc xóa (đua nhau giữa hai luồng)
        assertEquals(Verdict.HEALTHY, d.verdict(30_000 + warm))
        assertEquals(Verdict.START_STALLED, d.verdict(30_000 + warm + 1))
    }

    @Test
    fun eachStallRecoveryDoublesTheDeadlineUpToTheCap() {
        val d = TtsStallDetector()
        d.issued("a", 100, now = 0)
        assertEquals(Verdict.START_STALLED, d.verdict(cold + 1))
        d.noteStallRecovery() // ×2
        assertEquals(Verdict.HEALTHY, d.verdict(cold * 2))
        assertEquals(Verdict.START_STALLED, d.verdict(cold * 2 + 1))
        d.noteStallRecovery() // ×4
        assertEquals(Verdict.HEALTHY, d.verdict(cold * 4))
        assertEquals(Verdict.START_STALLED, d.verdict(cold * 4 + 1))
        repeat(10) { d.noteStallRecovery() } // vượt mức tối đa không dãn thêm
        assertEquals(Verdict.HEALTHY, d.verdict(cold * 4))
        assertEquals(Verdict.START_STALLED, d.verdict(cold * 4 + 1))
        assertEquals(2, TtsStallDetector.MAX_BACKOFF_STEPS)
    }

    @Test
    fun theBackoffAlsoWidensThePlayLimit() {
        val d = warmedUp()
        d.issued("a", expectedMs = 1_000, now = 0)
        d.started("a", now = 0) // engine phản hồi: mức dãn về 0
        d.noteStallRecovery() // một lần phục hồi vì treo SAU phản hồi đó: hạn đọc dãn gấp đôi
        val limit = (playBase + 1_000) * 2
        assertEquals(Verdict.HEALTHY, d.verdict(limit))
        assertEquals(Verdict.PLAY_OVERRUN, d.verdict(limit + 1))
    }

    @Test
    fun anEngineAnswerResetsTheBackoff() {
        val d = TtsStallDetector()
        d.noteStallRecovery()
        d.noteStallRecovery()
        assertTrue(d.describe(0).contains("backoff=2"))
        d.issued("a", 100, now = 0)
        d.started("a", now = 10)
        assertTrue(d.describe(10), d.describe(10).contains("backoff=0"))
        d.noteStallRecovery()
        d.ended("a", now = 20)
        assertTrue(d.describe(20), d.describe(20).contains("backoff=0"))
    }

    @Test
    fun theBackoffSurvivesReconnectingSoASlowEngineIsNotHammered() {
        val d = TtsStallDetector()
        d.noteStallRecovery()
        d.reset(now = 1_000)
        d.issued("a", 100, now = 1_000)
        assertEquals(Verdict.HEALTHY, d.verdict(1_000 + cold * 2))
        assertEquals(Verdict.START_STALLED, d.verdict(1_000 + cold * 2 + 1))
    }

    @Test
    fun describeReportsTheNumbersAndNeverTheSpokenText() {
        val d = TtsStallDetector()
        assertEquals("outstanding=0 playing=false waitedMs=0 playedMs=0 cold=true backoff=0", d.describe(5_000))
        d.issued("secret-utterance-id", 100, now = 1_000)
        val waiting = d.describe(4_000)
        assertEquals("outstanding=1 playing=false waitedMs=3000 playedMs=0 cold=true backoff=0", waiting)
        d.started("secret-utterance-id", now = 4_500)
        // Engine vừa phản hồi lúc 4_500 nên cả thời gian chờ lẫn thời gian đã đọc đều tính từ đó.
        assertEquals("outstanding=1 playing=true waitedMs=500 playedMs=500 cold=false backoff=0", d.describe(5_000))
    }

    @Test
    fun customDeadlinesAreHonoured() {
        val d = TtsStallDetector(startDeadlineMs = 100, coldStartDeadlineMs = 300, playBaseMs = 50)
        d.issued("a", 10, now = 0)
        assertEquals(Verdict.HEALTHY, d.verdict(300))
        assertEquals(Verdict.START_STALLED, d.verdict(301))
        d.started("a", now = 301)
        assertEquals(Verdict.HEALTHY, d.verdict(301 + 60))
        assertEquals(Verdict.PLAY_OVERRUN, d.verdict(301 + 61))
        d.ended("a", now = 400)
        d.issued("b", 10, now = 400)
        assertEquals(Verdict.HEALTHY, d.verdict(500))
        assertEquals(Verdict.START_STALLED, d.verdict(501))
    }

    @Test
    fun theDocumentedDefaultsArePinned() {
        assertEquals(12_000L, TtsStallDetector.DEFAULT_START_DEADLINE_MS)
        assertEquals(20_000L, TtsStallDetector.DEFAULT_COLD_START_DEADLINE_MS)
        assertEquals(20_000L, TtsStallDetector.DEFAULT_PLAY_BASE_MS)
        assertEquals(300L, TtsStallDetector.PLAY_PER_CHAR_MS)
    }

    @Test
    fun theDeadlinesAreOrderedSoThatAColdEngineGetsMoreTimeAndAHealthyOneIsCaughtSoonerThanThePlayLimit() {
        assertTrue(TtsStallDetector.DEFAULT_START_DEADLINE_MS < TtsStallDetector.DEFAULT_COLD_START_DEADLINE_MS)
        assertTrue(TtsStallDetector.DEFAULT_START_DEADLINE_MS <= TtsStallDetector.DEFAULT_PLAY_BASE_MS)
        // Tốc độ đọc dự kiến phải rộng hơn tốc độ thật (~70 ms/ký tự) để tốc độ chậm không bị tính oan.
        assertTrue(TtsStallDetector.PLAY_PER_CHAR_MS >= 150)
    }

    @Test
    fun concurrentCallbacksAndChecksNeverThrowAndLeaveNothingOutstanding() {
        // Callback của TTS đến từ luồng binder trong khi nhịp canh chạy trên luồng chính và việc xếp đoạn chạy trên luồng khác.
        val d = TtsStallDetector()
        val pool = Executors.newFixedThreadPool(4)
        val failure = AtomicReference<Throwable?>(null)
        val done = CountDownLatch(4)
        try {
            for (t in 0 until 3) {
                pool.execute {
                    try {
                        for (i in 0 until 2_000) {
                            val id = "t$t-$i"
                            d.issued(id, 10, now = i.toLong())
                            d.started(id, now = i.toLong() + 1)
                            d.ended(id, now = i.toLong() + 2)
                        }
                    } catch (e: Throwable) {
                        failure.compareAndSet(null, e)
                    } finally {
                        done.countDown()
                    }
                }
            }
            pool.execute {
                try {
                    for (i in 0 until 5_000) {
                        d.verdict(i.toLong())
                        d.describe(i.toLong())
                        d.outstanding()
                    }
                } catch (e: Throwable) {
                    failure.compareAndSet(null, e)
                } finally {
                    done.countDown()
                }
            }
            assertTrue(done.await(20, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }
        assertNull(failure.get())
        assertEquals(0, d.outstanding())
    }
}

package com.example.vnscreenreader.core

import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class TtsWorkerTest {

    /** Hạn chờ cho các chốt đồng bộ: đủ rộng cho máy chậm, nhưng nếu hỏng thì bài thất bại thay vì treo mãi. */
    private val waitSeconds = 5L

    private val workers = mutableListOf<TtsWorker>()
    private val latches = mutableListOf<CountDownLatch>()
    private val pools = mutableListOf<java.util.concurrent.ExecutorService>()
    private var baselineStuck = 0

    @Before
    fun rememberBaseline() {
        // Luồng kẹt của bài trước thoát bất đồng bộ sau khi @After nhả chốt: chờ bộ đếm của cả tiến trình lắng xuống rồi mới lấy mốc.
        eventually { TtsWorker.stuckAbandonedCount() == 0 }
        baselineStuck = TtsWorker.stuckAbandonedCount()
    }

    @After
    fun cleanUp() {
        // Nhả mọi chốt để không bài nào để lại luồng kẹt (bộ đếm "kẹt" là của cả tiến trình kiểm thử).
        latches.forEach { it.countDown() }
        workers.forEach { it.abandon() }
        pools.forEach { it.shutdownNow() }
    }

    private fun worker(
        name: String = "tts-test",
        clock: () -> Long = { System.nanoTime() / 1_000_000L },
        onError: (String, RuntimeException) -> Unit = { _, _ -> },
    ): TtsWorker = TtsWorker(name, clock, onError).also { workers += it }

    private fun latch(count: Int = 1): CountDownLatch = CountDownLatch(count).also { latches += it }

    /** Chờ có hạn cho tới khi điều kiện đúng; trả về giá trị cuối của điều kiện. */
    private fun eventually(timeoutMs: Long = waitSeconds * 1000, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return true
            Thread.sleep(5)
        }
        return condition()
    }

    /** Một lệnh kẹt cho tới khi [release] được nhả (hình dung lời gọi binder tới engine treo); [started] báo đã vào lệnh. */
    private fun stuckTask(started: CountDownLatch, release: CountDownLatch): () -> Unit = {
        started.countDown()
        release.await(waitSeconds, TimeUnit.SECONDS)
    }

    @Test
    fun tasksRunInPostedOrderOnOneDaemonThreadThatIsNotTheCaller() {
        val w = worker("vn-tts-order")
        val order = Collections.synchronizedList(mutableListOf<Int>())
        val threads = Collections.synchronizedSet(mutableSetOf<Thread>())
        val done = latch(20)
        repeat(20) { i ->
            assertTrue(
                w.post("t$i") {
                    order += i
                    threads += Thread.currentThread()
                    done.countDown()
                },
            )
        }
        assertTrue(done.await(waitSeconds, TimeUnit.SECONDS))
        assertEquals((0 until 20).toList(), order.toList())
        val thread = threads.single()
        assertTrue("luồng TTS phải là daemon để không giữ tiến trình sống", thread.isDaemon)
        assertEquals("vn-tts-order", thread.name)
        assertTrue(thread !== Thread.currentThread())
    }

    @Test
    fun postNeverBlocksTheCallerEvenWhileAnEarlierTaskIsStuck() {
        // Đây là điểm mấu chốt của cả thiết kế: engine treo thì luồng TTS kẹt, nhưng nơi gọi (luồng chính khi có cử chỉ, luồng xử lý sự kiện khi đọc) không kẹt theo.
        val w = worker()
        val started = latch()
        val release = latch()
        assertTrue(w.post("stuck", stuckTask(started, release)))
        assertTrue(started.await(waitSeconds, TimeUnit.SECONDS))
        val caller = Executors.newSingleThreadExecutor().also { pools += it }
        val call = caller.submit<Boolean> { w.post("behind") { } }
        try {
            assertTrue(call.get(waitSeconds, TimeUnit.SECONDS))
        } catch (e: TimeoutException) {
            release.countDown()
            fail("post() chặn nơi gọi khi luồng TTS đang kẹt")
        }
        assertEquals("lệnh xếp sau lệnh kẹt phải nằm chờ", 1, w.queued())
    }

    @Test
    fun busyLabelAndDurationFollowTheInjectedClockAndResetWhenIdle() {
        val clock = AtomicLong(1_000L)
        val w = worker(clock = { clock.get() })
        assertEquals(0L, w.busyForMs())
        assertNull(w.busyLabel())
        val started = latch()
        val release = latch()
        w.post("speak", stuckTask(started, release))
        assertTrue(started.await(waitSeconds, TimeUnit.SECONDS))
        assertEquals("speak", w.busyLabel())
        clock.addAndGet(7_500L)
        assertEquals(7_500L, w.busyForMs())
        release.countDown()
        assertTrue("luồng phải trở về rảnh khi lệnh xong", eventually { w.busyLabel() == null })
        assertEquals(0L, w.busyForMs())
    }

    @Test
    fun aClockThatGoesBackwardsNeverGivesANegativeBusyTime() {
        val clock = AtomicLong(10_000L)
        val w = worker(clock = { clock.get() })
        val started = latch()
        val release = latch()
        w.post("x", stuckTask(started, release))
        assertTrue(started.await(waitSeconds, TimeUnit.SECONDS))
        clock.set(5_000L)
        assertEquals(0L, w.busyForMs())
    }

    @Test
    fun aTaskThatThrowsIsReportedWithItsLabelAndTheWorkerKeepsRunning() {
        val errors = Collections.synchronizedList(mutableListOf<Pair<String, RuntimeException>>())
        val w = worker(onError = { label, e -> errors += label to e })
        val boom = IllegalStateException("boom")
        val after = latch()
        w.post("bad") { throw boom }
        w.post("good") { after.countDown() }
        assertTrue("lệnh sau lệnh lỗi vẫn phải chạy", after.await(waitSeconds, TimeUnit.SECONDS))
        assertEquals(1, errors.size)
        assertEquals("bad", errors[0].first)
        assertTrue(errors[0].second === boom)
        assertTrue("sau lỗi luồng phải trở về rảnh", eventually { w.busyLabel() == null })
    }

    @Test
    fun anErrorHandlerThatItselfThrowsDoesNotKillTheWorker() {
        val calls = AtomicInteger()
        val w = worker(onError = { _, _ -> calls.incrementAndGet(); throw IllegalArgumentException("handler broke") })
        val after = latch()
        w.post("bad") { throw RuntimeException("x") }
        w.post("good") { after.countDown() }
        assertTrue(after.await(waitSeconds, TimeUnit.SECONDS))
        assertEquals(1, calls.get())
    }

    @Test
    fun abandonWhileIdleRefusesNewTasksAndTheThreadExits() {
        val w = worker("vn-tts-idle-abandon")
        val ran = latch()
        w.post("warm") { ran.countDown() }
        assertTrue(ran.await(waitSeconds, TimeUnit.SECONDS))
        assertFalse(w.isAbandoned)
        w.abandon()
        assertTrue(w.isAbandoned)
        assertFalse("luồng đã bỏ không nhận việc", w.post("late") { fail("không được chạy") })
        assertTrue("luồng rảnh bị bỏ phải thoát", eventually { w.stack().isEmpty() })
        assertEquals("luồng rảnh bị bỏ không bị tính là kẹt", baselineStuck, TtsWorker.stuckAbandonedCount())
    }

    @Test
    fun abandonDropsQueuedTasksLetsTheRunningOneFinishAndCountsTheStuckThreadUntilItExits() {
        val w = worker("vn-tts-stuck-abandon")
        val started = latch()
        val release = latch()
        val ranBehind = AtomicInteger()
        w.post("stuck", stuckTask(started, release))
        assertTrue(started.await(waitSeconds, TimeUnit.SECONDS))
        w.post("behind-1") { ranBehind.incrementAndGet() }
        w.post("behind-2") { ranBehind.incrementAndGet() }
        assertEquals(2, w.queued())

        w.abandon()
        assertEquals("luồng đang kẹt trong lời gọi binder phải được đếm là rò", baselineStuck + 1, TtsWorker.stuckAbandonedCount())
        assertEquals("việc đang chờ bị hủy", 0, w.queued())
        assertEquals("lệnh đang chạy vẫn được ghi nhận là đang chạy", "stuck", w.busyLabel())

        release.countDown()
        assertTrue("lời gọi kẹt xong thì luồng thoát và hết bị tính", eventually { TtsWorker.stuckAbandonedCount() == baselineStuck })
        assertTrue(eventually { w.stack().isEmpty() })
        assertEquals("việc xếp sau khi bị bỏ không bao giờ chạy", 0, ranBehind.get())
    }

    @Test
    fun abandonTwiceCountsTheStuckThreadOnlyOnce() {
        val w = worker()
        val started = latch()
        val release = latch()
        w.post("stuck", stuckTask(started, release))
        assertTrue(started.await(waitSeconds, TimeUnit.SECONDS))
        w.abandon()
        w.abandon()
        w.abandon()
        assertEquals(baselineStuck + 1, TtsWorker.stuckAbandonedCount())
        release.countDown()
        assertTrue(eventually { TtsWorker.stuckAbandonedCount() == baselineStuck })
    }

    @Test
    fun abandonFromInsideTheRunningTaskIsSafeAndTheThreadStillExits() {
        // VoiceEngine.recover() chạy trên luồng TTS (khi speak trả ERROR) rồi gọi retire() → abandon() ngay trong lệnh đang chạy của chính luồng đó.
        val inside = latch()
        val w = worker("vn-tts-self-abandon")
        w.post("self") {
            w.abandon()
            inside.countDown()
        }
        assertTrue(inside.await(waitSeconds, TimeUnit.SECONDS))
        assertTrue("luồng tự bỏ mình phải thoát sau lệnh hiện tại", eventually { w.stack().isEmpty() && TtsWorker.stuckAbandonedCount() == baselineStuck })
        assertFalse(w.post("after") { })
    }

    @Test
    fun theStuckCounterReturnsToItsBaselineUnderRacingAbandonAndPost() {
        // Cái chốt "đánh dấu bận TRƯỚC khi kiểm tra cờ bỏ": bỏ luồng đúng lúc nó vừa nhận việc không được làm bộ đếm lệch (dư hoặc âm) vĩnh viễn.
        val created = mutableListOf<TtsWorker>()
        repeat(300) { i ->
            val w = TtsWorker("vn-tts-race-$i")
            created += w
            w.post("a") { Thread.yield() }
            w.post("b") { Thread.yield() }
            if (i % 2 == 0) Thread.yield()
            w.abandon()
        }
        assertTrue(
            "bộ đếm luồng kẹt phải về mốc ban đầu sau khi mọi luồng thoát, đang là ${TtsWorker.stuckAbandonedCount()} (mốc $baselineStuck)",
            eventually { TtsWorker.stuckAbandonedCount() == baselineStuck },
        )
        assertTrue("mọi luồng đã bỏ phải thoát", eventually { created.all { it.stack().isEmpty() } })
    }

    @Test
    fun stackShowsWhereAStuckThreadIs() {
        val w = worker("vn-tts-stack")
        val started = latch()
        val release = latch()
        w.post("stuck", stuckTask(started, release))
        assertTrue(started.await(waitSeconds, TimeUnit.SECONDS))
        val stack = w.stack()
        assertTrue("phải có khung ngăn xếp của luồng đang kẹt", stack.isNotEmpty())
        assertNotNull(stack.firstOrNull { it.className.contains("TtsWorker") })
    }

    @Test
    fun manyWorkersStayIndependent() {
        // Mỗi kết nối TTS một luồng riêng: luồng này kẹt không làm luồng kia đứng.
        val stuck = worker("vn-tts-a")
        val healthy = worker("vn-tts-b")
        val started = latch()
        val release = latch()
        stuck.post("stuck", stuckTask(started, release))
        assertTrue(started.await(waitSeconds, TimeUnit.SECONDS))
        val ran = latch()
        healthy.post("ok") { ran.countDown() }
        assertTrue(ran.await(waitSeconds, TimeUnit.SECONDS))
        assertTrue(stuck.busyLabel() == "stuck")
    }
}

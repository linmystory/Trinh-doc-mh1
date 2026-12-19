package com.example.vnscreenreader.core

import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StallWatchTest {

    private val waitMs = 5_000L

    private val watches = mutableListOf<StallWatch>()
    private val threads = mutableListOf<Thread>()
    private val latches = mutableListOf<CountDownLatch>()
    private val pools = mutableListOf<java.util.concurrent.ExecutorService>()

    @After
    fun cleanUp() {
        watches.forEach { it.stop() }
        latches.forEach { it.countDown() } // các luồng phụ chờ chốt thì tự thoát khi chốt được nhả
        pools.forEach { it.shutdownNow() }
    }

    private fun eventually(timeoutMs: Long = waitMs, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return true
            Thread.sleep(2)
        }
        return condition()
    }

    private fun watchThreads(name: String): List<Thread> = Thread.getAllStackTraces().keys.filter { it.name == "vn-watch-$name" && it.isAlive }

    /**
     * Môi trường giả: đồng hồ chỉ do chính luồng canh đẩy tới (qua [sleeper]) nên số mili giây trong dòng báo là xác định; ngủ thật chỉ 1 ms mỗi bước để bài chạy nhanh.
     * [blocked] bật: việc rỗng được giữ lại (luồng đích "bị chặn") cho tới khi bài gọi [release]; tắt: chạy ngay.
     */
    private class Harness {
        val clock = AtomicLong(0)
        val reports: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val pings = AtomicInteger()
        val blocked = AtomicBoolean(false)
        val held = AtomicReference<Runnable?>(null)
        val sleeps = Collections.synchronizedList(mutableListOf<Long>())

        val sleeper: (Long) -> Unit = { ms ->
            sleeps += ms
            clock.addAndGet(ms)
            Thread.sleep(1)
        }

        val ping: (Runnable) -> Boolean = { beat ->
            pings.incrementAndGet()
            if (blocked.get()) held.set(beat) else beat.run()
            true
        }

        fun release() {
            held.getAndSet(null)?.run()
        }
    }

    private fun watch(
        h: Harness,
        name: String = "t",
        describe: () -> String = { "the-stack" },
        ping: (Runnable) -> Boolean = h.ping,
        interval: Long = 1_500,
        sampleEvery: Long = 5_000,
        maxSamples: Int = 4,
        poll: Long = 250,
    ): StallWatch = StallWatch(
        name = name,
        clock = { h.clock.get() },
        ping = ping,
        describeBlocked = describe,
        report = { h.reports += it },
        intervalMs = interval,
        sampleEveryMs = sampleEvery,
        maxSamples = maxSamples,
        pollMs = poll,
        sleeper = h.sleeper,
    ).also { watches += it }

    @Test
    fun aResponsiveThreadProducesNoReportsAtAll() {
        val h = Harness()
        val w = watch(h)
        w.start()
        assertTrue(eventually { h.pings.get() >= 20 })
        w.stop()
        assertEquals(emptyList<String>(), h.reports.toList())
    }

    @Test
    fun aBlockedThreadIsReportedWithTheStackThenSampledAgainThenReportedAsReleased() {
        val h = Harness()
        h.blocked.set(true)
        val w = watch(h, name = "main", describe = { "Foo.bar(Foo.kt:1) < Baz.qux(Baz.kt:2)" })
        w.start()
        // Mặc định tối đa 4 mẫu: 1 dòng "blocked" + 3 dòng "still blocked".
        assertTrue(eventually { h.reports.size >= 4 })
        h.blocked.set(false)
        h.release()
        assertTrue("thả thì phải có dòng released", eventually { h.reports.any { it.startsWith("main released after ") } })
        w.stop()

        val lines = h.reports.toList()
        assertEquals("main blocked 1500ms at Foo.bar(Foo.kt:1) < Baz.qux(Baz.kt:2)", lines[0])
        assertEquals("main still blocked 5000ms at Foo.bar(Foo.kt:1) < Baz.qux(Baz.kt:2)", lines[1])
        assertEquals("main still blocked 10000ms at Foo.bar(Foo.kt:1) < Baz.qux(Baz.kt:2)", lines[2])
        assertEquals("main still blocked 15000ms at Foo.bar(Foo.kt:1) < Baz.qux(Baz.kt:2)", lines[3])
        assertEquals("không lấy mẫu quá số tối đa", 1, lines.count { it.contains("released") })
        assertEquals("chỉ có đúng 4 dòng mẫu rồi tới dòng released", 5, lines.size)
        val releasedMs = lines.last().removePrefix("main released after ").removeSuffix("ms").toLong()
        assertTrue("thời gian bị chặn tính từ lúc đặt việc rỗng: $releasedMs", releasedMs >= 15_000)
    }

    @Test
    fun theSampleCapIsHonouredAndCustomisable() {
        val h = Harness()
        h.blocked.set(true)
        val w = watch(h, maxSamples = 2, sampleEvery = 2_000)
        w.start()
        assertTrue(eventually { h.reports.size >= 2 })
        Thread.sleep(150) // cho luồng canh thêm thời gian: không được có mẫu thứ ba
        h.blocked.set(false)
        h.release()
        assertTrue(eventually { h.reports.any { it.contains("released") } })
        w.stop()
        assertEquals(1, h.reports.count { it.contains(" blocked 1500ms ") })
        assertEquals(1, h.reports.count { it.contains("still blocked") })
    }

    @Test
    fun aThreadThatRecoversAfterTheNextBeatIsWatchedAgainFromScratch() {
        val h = Harness()
        h.blocked.set(true)
        val w = watch(h)
        w.start()
        assertTrue(eventually { h.reports.isNotEmpty() })
        h.blocked.set(false)
        h.release()
        assertTrue(eventually { h.reports.any { it.contains("released") } })
        val before = h.reports.size
        assertTrue(eventually { h.pings.get() >= 10 }) // vẫn đang canh nhưng không có gì để báo
        h.blocked.set(true)
        assertTrue("bị chặn lần nữa phải báo lại", eventually { h.reports.size > before && h.reports.last().contains("blocked") })
        w.stop()
    }

    @Test
    fun aTargetThatRefusesTheBeatIsNotReportedAsBlocked() {
        // Luồng đích đã đóng (Handler hết nhận việc...): không có gì để canh nhịp này.
        val h = Harness()
        val w = watch(h, ping = { false })
        w.start()
        assertTrue(eventually { h.sleeps.size >= 10 })
        w.stop()
        assertEquals(emptyList<String>(), h.reports.toList())
    }

    @Test
    fun aTargetThatThrowsWhenGivenABeatNeitherReportsNorKillsTheWatcher() {
        // Luồng đích hết nhận việc theo nhiều cách (Handler đã đóng, bộ thực thi từ chối việc, bị từ chối quyền...): luồng canh phải sống sót qua MỌI RuntimeException,
        // không riêng IllegalStateException. Quay vòng đủ bốn loại, hai vòng, để một chỗ bắt hẹp hơn RuntimeException bị lộ ngay.
        val h = Harness()
        val calls = AtomicInteger()
        val failures = listOf<() -> Nothing>(
            { throw IllegalStateException("handler dead") },
            { throw java.util.concurrent.RejectedExecutionException("executor shut down") },
            { throw UnsupportedOperationException("no beats") },
            { throw SecurityException("denied") },
        )
        val w = watch(h, ping = { failures[calls.getAndIncrement() % failures.size]() })
        w.start()
        assertTrue("luồng canh vẫn sống và tiếp tục thử sau cả bốn loại lỗi", eventually { calls.get() >= 2 * failures.size })
        w.stop()
        assertEquals(emptyList<String>(), h.reports.toList())
    }

    @Test
    fun aStackDescriberThatThrowsIsReplacedByAShortNoticeAndTheWatcherKeepsGoing() {
        val h = Harness()
        h.blocked.set(true)
        val w = watch(h, describe = { throw IllegalStateException("cannot read stack") })
        w.start()
        assertTrue(eventually { h.reports.size >= 2 })
        h.blocked.set(false)
        h.release()
        assertTrue(eventually { h.reports.any { it.contains("released") } })
        w.stop()
        assertTrue(h.reports.first(), h.reports.first().endsWith("at (stack unavailable: IllegalStateException)"))
    }

    @Test
    fun stopMakesTheWatcherThreadExit() {
        val h = Harness()
        val w = watch(h, name = "exits")
        w.start()
        assertTrue(eventually { watchThreads("exits").size == 1 })
        w.stop()
        assertTrue("luồng canh phải thoát sau stop", eventually { watchThreads("exits").isEmpty() })
    }

    @Test
    fun stopInterruptsALongRealSleepPromptly() {
        // Dùng chính bộ ngủ mặc định (Thread.sleep): stop() ngắt giấc ngủ 60 giây để luồng thoát ngay, không chờ hết nhịp.
        val reports = Collections.synchronizedList(mutableListOf<String>())
        val w = StallWatch(
            name = "realsleep",
            clock = { System.nanoTime() / 1_000_000 },
            ping = { beat -> beat.run(); true },
            describeBlocked = { "-" },
            report = { reports += it },
            intervalMs = 60_000,
        ).also { watches += it }
        w.start()
        assertTrue(eventually { watchThreads("realsleep").size == 1 })
        val began = System.currentTimeMillis()
        w.stop()
        assertTrue(eventually(2_000) { watchThreads("realsleep").isEmpty() })
        assertTrue("stop() không được chờ hết nhịp", System.currentTimeMillis() - began < 3_000)
        assertTrue(reports.isEmpty())
    }

    @Test
    fun startingTwiceCreatesOnlyOneWatcherThreadAndCallsAreIdempotent() {
        val h = Harness()
        val w = watch(h, name = "once")
        w.start()
        w.start()
        w.start()
        assertTrue(eventually { watchThreads("once").isNotEmpty() })
        assertEquals(1, watchThreads("once").size)
        w.stop()
        w.stop()
        assertTrue(eventually { watchThreads("once").isEmpty() })
    }

    @Test
    fun theWatcherCanBeStartedAgainAfterStop() {
        val h = Harness()
        val w = watch(h, name = "again")
        w.start()
        assertTrue(eventually { h.pings.get() >= 3 })
        w.stop()
        assertTrue(eventually { watchThreads("again").isEmpty() })
        val seen = h.pings.get()
        w.start()
        assertTrue("canh lại sau khi dừng", eventually { h.pings.get() >= seen + 3 })
        w.stop()
    }

    @Test
    fun theWatcherThreadIsADaemonSoItNeverKeepsTheProcessAlive() {
        val h = Harness()
        val w = watch(h, name = "daemon")
        w.start()
        assertTrue(eventually { watchThreads("daemon").isNotEmpty() })
        assertTrue(watchThreads("daemon").single().isDaemon)
        w.stop()
    }

    @Test
    fun stoppingWhileTheTargetIsBlockedEndsTheSamplingLoop() {
        val h = Harness()
        h.blocked.set(true)
        val w = watch(h, name = "stopblocked")
        w.start()
        assertTrue(eventually { h.reports.isNotEmpty() })
        w.stop()
        assertTrue("đang theo dõi một luồng bị chặn mà stop() vẫn phải làm luồng canh thoát", eventually { watchThreads("stopblocked").isEmpty() })
    }

    // ---- ThreadStacks ----

    private fun frame(cls: String, method: String): StackTraceElement = StackTraceElement(cls, method, "X.java", 1)

    @Test
    fun describeShowsTheCurrentStackOnOneLine() {
        val text = ThreadStacks.describe(Thread.currentThread(), maxFrames = 8)
        assertFalse(text.contains('\n'))
        assertTrue(text, text.contains("StallWatchTest.describeShowsTheCurrentStackOnOneLine("))
    }

    @Test
    fun anIdlePoolThreadParkedInLibraryCodeIsNotBusy() {
        val stack = arrayOf(
            frame("jdk.internal.misc.Unsafe", "park"),
            frame("java.util.concurrent.locks.LockSupport", "park"),
            frame("java.util.concurrent.locks.AbstractQueuedSynchronizer\$ConditionObject", "await"),
            frame("kotlinx.coroutines.scheduling.CoroutineScheduler\$Worker", "park"),
            frame("kotlinx.coroutines.scheduling.CoroutineScheduler\$Worker", "run"),
        )
        assertTrue(ThreadStacks.isParked(stack))
        assertTrue(ThreadStacks.isParked(arrayOf(frame("java.lang.Object", "wait"), frame("java.lang.Object", "wait"), frame("x.Y", "run"))))
        assertTrue(ThreadStacks.isParked(arrayOf(frame("jdk.internal.misc.Unsafe", "parkNanos"), frame("x.Y", "run"))))
    }

    @Test
    fun aThreadParkedInsideAppCodeIsStuckNotIdle() {
        val stack = arrayOf(
            frame("jdk.internal.misc.Unsafe", "park"),
            frame("java.util.concurrent.locks.LockSupport", "park"),
            frame("com.example.vnscreenreader.core.VoiceEngine", "speak"),
            frame("kotlinx.coroutines.scheduling.CoroutineScheduler\$Worker", "run"),
        )
        assertFalse(ThreadStacks.isParked(stack))
    }

    @Test
    fun aRunningThreadOrAnEmptyOrDeeplyParkedStackIsNotParked() {
        assertFalse(ThreadStacks.isParked(arrayOf(frame("a.B", "compute"), frame("a.B", "run"))))
        assertFalse(ThreadStacks.isParked(emptyArray()))
        // park nằm quá sâu (ngoài 4 khung đầu) thì thread đang làm việc khác ở trên cùng.
        assertFalse(
            ThreadStacks.isParked(
                arrayOf(frame("a.B", "x1"), frame("a.B", "x2"), frame("a.B", "x3"), frame("a.B", "x4"), frame("java.util.concurrent.locks.LockSupport", "park")),
            ),
        )
    }

    @Test
    fun busyDefaultWorkersListsOnlyBusyOnesAndSaysSoWhenThereAreNone() {
        // Luồng đỗ nhàn rỗi trong thư viện (hồ luồng không việc): không được liệt kê.
        val idle = Executors.newSingleThreadExecutor { r -> Thread(r, "tw-idle-1").also { threads += it } }.also { pools += it }
        val ran = CountDownLatch(1)
        idle.execute { ran.countDown() }
        assertTrue(ran.await(5, TimeUnit.SECONDS))
        assertTrue(
            "luồng nhàn rỗi không được coi là bận",
            eventually { ThreadStacks.busyDefaultWorkers(prefix = "tw-idle") == "(no busy tw-idle thread)" },
        )
        assertEquals("(no busy tw-nonexistent thread)", ThreadStacks.busyDefaultWorkers(prefix = "tw-nonexistent"))

        // Luồng đang kẹt chờ trong mã của ứng dụng (ở đây là mã kiểm thử, cùng gói): được liệt kê kèm khung ngăn xếp.
        val gate = CountDownLatch(1).also { latches += it }
        val entered = CountDownLatch(1)
        val busy = Thread({
            entered.countDown()
            gate.await()
        }, "tw-busy-1").also { threads += it; it.isDaemon = true; it.start() }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        assertTrue(eventually { ThreadStacks.busyDefaultWorkers(prefix = "tw-busy").startsWith("[tw-busy-1] ") })
        assertTrue(busy.isAlive)
        gate.countDown()
    }

    @Test
    fun busyDefaultWorkersCapsTheNumberOfThreadsListed() {
        val gate = CountDownLatch(1).also { latches += it }
        val entered = CountDownLatch(4)
        repeat(4) { i ->
            Thread({
                entered.countDown()
                gate.await()
            }, "tw-many-$i").also { threads += it; it.isDaemon = true; it.start() }
        }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        assertTrue(eventually { Thread.getAllStackTraces().keys.count { it.name.startsWith("tw-many-") && it.isAlive } == 4 })
        val text = ThreadStacks.busyDefaultWorkers(maxThreads = 2, prefix = "tw-many")
        assertTrue(text, eventually { ThreadStacks.busyDefaultWorkers(maxThreads = 2, prefix = "tw-many").split(" | ").size == 2 })
        assertEquals(2, text.split(" | ").size)
        assertTrue(text.startsWith("[tw-many-"))
        gate.countDown()
    }
}

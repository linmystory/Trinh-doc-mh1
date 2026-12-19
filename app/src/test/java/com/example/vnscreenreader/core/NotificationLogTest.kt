package com.example.vnscreenreader.core

import com.example.vnscreenreader.core.NotificationLog.Entry
import com.example.vnscreenreader.core.NotificationLog.Pick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference

class NotificationLogTest {

    private fun logOf(capacity: Int, vararg texts: String) = NotificationLog(capacity).also { l ->
        texts.forEachIndexed { i, t -> l.add(Entry(1000L + i, "App", t)) }
    }

    private fun found(pick: Pick): Pick.Found = pick as? Pick.Found ?: throw AssertionError("không phải Found: $pick")

    /** Đọc hết hộp từ mới nhất tới cũ nhất bằng "cũ hơn". */
    private fun drainOlder(l: NotificationLog): List<String> {
        val out = ArrayList<String>()
        while (true) {
            val p = l.older()
            if (p !is Pick.Found) break
            out += p.entry.text
        }
        return out
    }

    @Test fun emptyLogReportsEmptyForEveryPick() {
        val l = NotificationLog()
        assertEquals(Pick.Empty, l.latest())
        assertEquals(Pick.Empty, l.older())
        assertEquals(Pick.Empty, l.newer())
        assertEquals(0, l.size)
        assertEquals(0, l.clear())
    }

    @Test fun latestIsTheNewestWithItsPosition() {
        val l = logOf(5, "a", "b", "c")
        val f = found(l.latest())
        assertEquals("c", f.entry.text)
        assertEquals(1, f.number)
        assertEquals(3, f.total)
    }

    @Test fun olderWalksBackThenStopsAtTheOldestWithoutLosingPlace() {
        val l = logOf(5, "a", "b", "c")
        assertEquals("c", found(l.older()).entry.text) // chưa duyệt: bắt đầu từ mới nhất
        assertEquals("b", found(l.older()).entry.text)
        val last = found(l.older())
        assertEquals("a", last.entry.text)
        assertEquals(3, last.number)
        assertEquals(Pick.Edge(newest = false), l.older())
        assertEquals(Pick.Edge(newest = false), l.older())
        // Vẫn ở mục cũ nhất: "mới hơn" quay lại đúng chỗ.
        assertEquals("b", found(l.newer()).entry.text)
    }

    @Test fun newerWalksForwardThenStopsAtTheNewest() {
        val l = logOf(5, "a", "b", "c")
        assertEquals("c", found(l.newer()).entry.text) // chưa duyệt: bắt đầu từ mới nhất
        assertEquals(Pick.Edge(newest = true), l.newer())
        l.older()
        l.older()
        assertEquals("b", found(l.newer()).entry.text)
        assertEquals("c", found(l.newer()).entry.text)
        assertEquals(Pick.Edge(newest = true), l.newer())
    }

    @Test fun aNewNotificationResetsBrowsing() {
        val l = logOf(5, "a", "b", "c")
        l.older()
        l.older()
        l.add(Entry(2000, "App", "d"))
        assertEquals("d", found(l.older()).entry.text)
    }

    @Test fun capacityDropsTheOldestFirst() {
        val l = logOf(3, "a", "b", "c", "d", "e")
        assertEquals(3, l.size)
        assertEquals(listOf("e", "d", "c"), drainOlder(l))
    }

    @Test fun capacityOfOneKeepsOnlyTheLastOne() {
        val l = logOf(1, "a", "b")
        assertEquals(1, l.size)
        assertEquals("b", found(l.latest()).entry.text)
        assertEquals(Pick.Edge(newest = false), l.older().let { l.older() })
    }

    @Test fun consecutiveDuplicateOnlyRefreshesTheTime() {
        val l = NotificationLog(5)
        l.add(Entry(1, "Nhạc", "Đang phát"))
        l.add(Entry(2, "Nhạc", "Đang phát"))
        l.add(Entry(3, "Nhạc", "Đang phát"))
        assertEquals(1, l.size)
        assertEquals(3L, found(l.latest()).entry.timeMs)
    }

    @Test fun duplicatesThatAreNotConsecutiveAreKept() {
        val l = NotificationLog(5)
        l.add(Entry(1, "A", "x"))
        l.add(Entry(2, "B", "x"))
        l.add(Entry(3, "A", "x"))
        assertEquals(3, l.size)
    }

    @Test fun sameTextFromAnotherAppIsNotADuplicate() {
        val l = NotificationLog(5)
        l.add(Entry(1, "Zalo", "Xin chào"))
        l.add(Entry(2, "Messenger", "Xin chào"))
        assertEquals(2, l.size)
    }

    @Test fun blankTextIsIgnoredAndTextIsTrimmedAndLimited() {
        val l = NotificationLog(5)
        l.add(Entry(1, "A", "   "))
        l.add(Entry(2, "A", ""))
        assertEquals(0, l.size)
        l.add(Entry(3, "  " + "n".repeat(100) + "  ", "  " + "t".repeat(NotificationLog.MAX_TEXT_CHARS + 50) + "  "))
        val e = found(l.latest()).entry
        assertEquals(NotificationLog.MAX_APP_CHARS, e.app.length)
        assertEquals(NotificationLog.MAX_TEXT_CHARS, e.text.length)
        assertTrue(e.text.all { it == 't' })
    }

    @Test fun clearEmptiesTheLogAndResetsBrowsing() {
        val l = logOf(5, "a", "b", "c")
        l.older()
        assertEquals(3, l.clear())
        assertEquals(0, l.size)
        assertEquals(Pick.Empty, l.latest())
        l.add(Entry(9, "A", "mới"))
        assertEquals("mới", found(l.older()).entry.text)
    }

    @Test fun capacityMustBeInRange() {
        for (bad in listOf(0, -1, NotificationLog.MAX_CAPACITY + 1)) {
            try {
                NotificationLog(bad)
                fail("capacity=$bad phải bị từ chối")
            } catch (expected: IllegalArgumentException) {
                // đúng như mong đợi
            }
        }
        assertEquals(NotificationLog.DEFAULT_CAPACITY, NotificationLog().capacity)
        assertEquals(50, NotificationLog.DEFAULT_CAPACITY)
    }

    /**
     * Bài đua luồng chỉ bắt được lỗi theo xác suất; bài này chắc chắn: mọi thao tác công khai phải là `synchronized` (do `@Synchronized` sinh ra
     * cờ ACC_SYNCHRONIZED trên phương thức), kẻo ai bỏ chú thích đi thì hộp hỏng âm thầm.
     */
    @Test fun everyPublicOperationIsSynchronized() {
        val names = setOf("add", "latest", "older", "newer", "clear", "getSize")
        val found = NotificationLog::class.java.declaredMethods.filter { it.name in names }
        assertEquals(names, found.map { it.name }.toSet())
        for (method in found) {
            assertTrue("${method.name} phải synchronized", java.lang.reflect.Modifier.isSynchronized(method.modifiers))
        }
    }

    /** Dịch vụ ghi từ luồng sự kiện còn người dùng duyệt/xóa từ luồng khác: không được hỏng trạng thái hay ném lỗi. */
    @Test fun concurrentUseKeepsTheLogConsistent() {
        val l = NotificationLog(50)
        val failure = AtomicReference<Throwable?>(null)
        val start = CountDownLatch(1)
        val threads = (0 until 4).map { id ->
            Thread {
                try {
                    start.await()
                    repeat(2000) { n ->
                        when (id) {
                            0, 1 -> l.add(Entry(n.toLong(), "App$id", "tin $n"))
                            2 -> { l.older(); l.newer(); l.latest() }
                            else -> if (n % 100 == 0) l.clear() else l.size
                        }
                    }
                } catch (t: Throwable) {
                    failure.set(t)
                }
            }.also { it.start() }
        }
        start.countDown()
        threads.forEach { it.join(20_000) }
        assertNull(failure.get())
        assertTrue(l.size in 0..50)
    }
}

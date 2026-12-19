package com.example.vnscreenreader.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslationCacheTest {

    private fun key(text: String, source: String = "auto", target: String = "vi") = TranslationKey(source, target, text)

    @Test
    fun storesAndReturnsTranslations() {
        val cache = TranslationCache()
        cache.put(key("Hello"), CachedTranslation.translated("Xin chào", EngineKind.ON_DEVICE))
        val hit = cache.get(key("Hello"))
        assertNotNull(hit)
        assertEquals("Xin chào", hit!!.translation)
        assertEquals(EngineKind.ON_DEVICE, hit.engine)
        assertNull(hit.reason)
        assertNull(cache.get(key("Bye")))
    }

    @Test
    fun theKeyIncludesSourceAndTarget() {
        val cache = TranslationCache()
        cache.put(key("Hello", "auto", "vi"), CachedTranslation.translated("Xin chào", EngineKind.CLOUD))
        assertNull(cache.get(key("Hello", "auto", "fr")))
        assertNull(cache.get(key("Hello", "en", "vi")))
        assertNotNull(cache.get(key("Hello", "auto", "vi")))
    }

    @Test
    fun remembersThatNoTranslationWasNeeded() {
        val cache = TranslationCache()
        cache.put(key("Xin chào"), CachedTranslation.notNeeded(NotNeededReason.SAME_LANGUAGE))
        val hit = cache.get(key("Xin chào"))!!
        assertNull(hit.translation)
        assertEquals(NotNeededReason.SAME_LANGUAGE, hit.reason)
    }

    @Test
    fun evictsTheLeastRecentlyUsedEntryByCount() {
        val cache = TranslationCache(maxEntries = 3)
        for (i in 1..3) cache.put(key("t$i"), CachedTranslation.translated("v$i", null))
        cache.get(key("t1")) // t1 vừa dùng: t2 trở thành cũ nhất
        cache.put(key("t4"), CachedTranslation.translated("v4", null))
        assertEquals(3, cache.size)
        assertNotNull(cache.get(key("t1")))
        assertNull(cache.get(key("t2")))
        assertNotNull(cache.get(key("t3")))
        assertNotNull(cache.get(key("t4")))
    }

    @Test
    fun evictsByTotalCharactersToo() {
        val cache = TranslationCache(maxEntries = 100, maxChars = 100)
        cache.put(key("a".repeat(30)), CachedTranslation.translated("b".repeat(10), null)) // 40
        cache.put(key("c".repeat(30)), CachedTranslation.translated("d".repeat(10), null)) // 40
        cache.put(key("e".repeat(30)), CachedTranslation.translated("f".repeat(10), null)) // 40 -> tổng 120 > 100, bỏ mục cũ nhất
        assertNull(cache.get(key("a".repeat(30))))
        assertNotNull(cache.get(key("c".repeat(30))))
        assertNotNull(cache.get(key("e".repeat(30))))
        assertEquals(2, cache.size)
    }

    @Test
    fun anEntryLargerThanTheWholeBudgetIsNotStoredAndDoesNotEvictOthers() {
        val cache = TranslationCache(maxEntries = 10, maxChars = 50)
        cache.put(key("small"), CachedTranslation.translated("nhỏ", null))
        cache.put(key("x".repeat(100)), CachedTranslation.translated("y".repeat(100), null))
        assertNull(cache.get(key("x".repeat(100))))
        assertNotNull(cache.get(key("small")))
        assertEquals(1, cache.size)
    }

    @Test
    fun replacingAnEntryKeepsTheCharacterAccountingCorrect() {
        val cache = TranslationCache(maxEntries = 10, maxChars = 60)
        repeat(20) { cache.put(key("same"), CachedTranslation.translated("v".repeat(20), null)) }
        // Nếu lần thay thế không trừ chi phí cũ thì ngân sách bị "rò" và mục này bị đuổi dần.
        assertNotNull(cache.get(key("same")))
        assertEquals(1, cache.size)
        cache.put(key("other"), CachedTranslation.translated("w".repeat(20), null))
        assertEquals("cả hai vẫn vừa ngân sách 60", 2, cache.size)
    }

    @Test
    fun clearEmptiesEverythingAndResetsTheBudget() {
        val cache = TranslationCache(maxEntries = 10, maxChars = 50)
        cache.put(key("a".repeat(20)), CachedTranslation.translated("b".repeat(20), null))
        cache.clear()
        assertEquals(0, cache.size)
        assertNull(cache.get(key("a".repeat(20))))
        cache.put(key("c".repeat(20)), CachedTranslation.translated("d".repeat(20), null))
        assertEquals(1, cache.size)
    }

    @Test
    fun survivesConcurrentUse() {
        val cache = TranslationCache(maxEntries = 50, maxChars = 10_000)
        val threads = List(4) { t ->
            Thread {
                repeat(500) { i ->
                    cache.put(key("k${(i * 7 + t) % 80}"), CachedTranslation.translated("v$i", null))
                    cache.get(key("k${i % 80}"))
                }
            }
        }
        threads.forEach { it.start() }
        threads.forEach { it.join(10_000) }
        assertTrue(cache.size <= 50)
    }
}

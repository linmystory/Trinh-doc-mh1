package com.example.vnscreenreader.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TapRegionLeaseTest {

    @Test
    fun theLatestLeaseIsReleasedExactlyOnce() {
        val lease = TapRegionLease()
        val token = lease.acquire()
        assertTrue(lease.release(token))
        // Kết quả của cú chạm và hẹn giờ hết hạn cùng gọi: bên tới sau không được đóng vùng lần nữa.
        assertFalse(lease.release(token))
    }

    @Test
    fun anOlderTapMustNotCloseTheRegionOfANewerOne() {
        val lease = TapRegionLease()
        val first = lease.acquire()
        val second = lease.acquire() // cú chạm thứ hai mở vùng mới, thay vùng của cú chạm đầu
        assertFalse("cú chạm cũ kết thúc trễ không được đóng vùng của cú chạm mới", lease.release(first))
        assertTrue("vùng của cú chạm mới vẫn phải còn để đóng", lease.release(second))
    }

    @Test
    fun aStaleTokenStaysStaleAfterTheRegionWasReopened() {
        val lease = TapRegionLease()
        val first = lease.acquire()
        assertTrue(lease.release(first))
        val second = lease.acquire()
        assertFalse(lease.release(first))
        assertTrue(lease.release(second))
    }

    @Test
    fun tokensAreUniqueAndNeverTheNoneToken() {
        val lease = TapRegionLease()
        val seen = HashSet<Long>()
        repeat(100) {
            val token = lease.acquire()
            assertNotEquals(TapRegionLease.NONE, token)
            assertTrue("thẻ trùng $token", seen.add(token))
        }
    }

    @Test
    fun theNoneTokenNeverReleasesAnything() {
        val lease = TapRegionLease()
        assertFalse(lease.release(TapRegionLease.NONE))
        val token = lease.acquire()
        assertFalse(lease.release(TapRegionLease.NONE))
        assertTrue(lease.release(token))
        assertFalse(lease.release(TapRegionLease.NONE))
    }

    @Test
    fun aTokenThatWasNeverIssuedReleasesNothing() {
        val lease = TapRegionLease()
        val token = lease.acquire()
        assertFalse(lease.release(token + 1))
        assertFalse(lease.release(token - 1))
        assertFalse(lease.release(Long.MAX_VALUE))
        assertTrue("thẻ thật vẫn đóng được sau các lần thử sai", lease.release(token))
    }

    @Test
    fun releasingAnEmptyLeaseDoesNothing() {
        assertFalse(TapRegionLease().release(1L))
    }

    @Test
    fun closingEverythingReportsWhetherARegionWasStillOpen() {
        val lease = TapRegionLease()
        assertFalse("chưa mở vùng nào", lease.releaseAll())
        val token = lease.acquire()
        assertTrue("còn vùng đang mở: người gọi phải đóng", lease.releaseAll())
        assertFalse("đã đóng rồi", lease.releaseAll())
        assertFalse("thẻ cũ hết hiệu lực", lease.release(token))
    }

    @Test
    fun closingEverythingAfterANormalReleaseFindsNothingOpen() {
        val lease = TapRegionLease()
        val token = lease.acquire()
        assertTrue(lease.release(token))
        assertFalse(lease.releaseAll())
    }

    @Test
    fun theLeaseWorksAgainAfterCloseAll() {
        val lease = TapRegionLease()
        val old = lease.acquire()
        lease.releaseAll()
        val fresh = lease.acquire()
        assertNotEquals(old, fresh)
        assertFalse(lease.release(old))
        assertTrue(lease.release(fresh))
        assertEquals(false, lease.releaseAll())
    }
}

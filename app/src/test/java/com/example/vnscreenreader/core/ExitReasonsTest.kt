package com.example.vnscreenreader.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExitReasonsTest {

    @Test
    fun everyDocumentedReasonCodeHasItsOwnName() {
        // Các mã là hằng công khai ApplicationExitInfo.REASON_* (đã đối chiếu với android.jar của API 37).
        val expected = listOf(
            "UNKNOWN", "EXIT_SELF", "SIGNALED", "LOW_MEMORY", "CRASH", "CRASH_NATIVE", "ANR", "INITIALIZATION_FAILURE", "PERMISSION_CHANGE",
            "EXCESSIVE_RESOURCE_USAGE", "USER_REQUESTED", "USER_STOPPED", "DEPENDENCY_DIED", "OTHER", "FREEZER", "PACKAGE_STATE_CHANGE", "PACKAGE_UPDATED",
        )
        expected.forEachIndexed { code, name -> assertEquals("mã $code", name, ExitReasons.name(code)) }
        assertEquals("mỗi tên chỉ dùng một lần", expected.size, expected.toSet().size)
    }

    @Test
    fun anUnknownCodeIsShownAsItsNumberInsteadOfBeingHidden() {
        assertEquals("CODE_17", ExitReasons.name(17))
        assertEquals("CODE_99", ExitReasons.name(99))
        assertEquals("CODE_-1", ExitReasons.name(-1))
    }

    @Test
    fun describeNamesTheReasonAndCarriesTheNumbers() {
        val line = ExitReasons.describe(
            timestampMs = 1_700_000_000_000L,
            reason = 3,
            status = 0,
            importance = 400,
            pid = 1234,
            processName = "com.example.vnscreenreader",
            description = "low memory kill",
        )
        assertTrue(line, Regex("""^process exit at=\d\d-\d\d \d\d:\d\d:\d\d reason=LOW_MEMORY\(3\) status=0 importance=400 pid=1234 process=com\.example\.vnscreenreader desc="low memory kill"$""").matches(line))
        assertFalse(line.contains('\n'))
    }

    @Test
    fun describeFlattensLineBreaksTrimsAndCapsTheSystemDescription() {
        val line = ExitReasons.describe(0L, 4, 1, 100, 1, "p", "  first\nsecond\r\nthird  " + "x".repeat(500))
        assertFalse(line.contains('\n'))
        assertFalse(line.contains('\r'))
        val desc = Regex("""desc="(.*)"$""").find(line)!!.groupValues[1]
        assertTrue(desc, desc.startsWith("first second  third"))
        assertEquals("mô tả bị cắt ở 120 ký tự", 120, desc.length)
    }

    @Test
    fun describeOmitsTheDescriptionWhenThereIsNoneAndToleratesANullProcess() {
        for (empty in listOf(null, "", "   ", "\n\r")) {
            val line = ExitReasons.describe(0L, 10, 0, 1000, 7, null, empty)
            assertFalse(line, line.contains("desc="))
            assertTrue(line, line.endsWith("pid=7 process="))
        }
    }

    // ---- Chỉ ghi các lần kết thúc mới ----

    @Test
    fun newerThanKeepsOnlyEntriesStrictlyNewerThanTheMarkOldestFirst() {
        val stamps = listOf(500L, 100L, 300L, 200L, 400L)
        assertEquals(listOf(3, 2, 4, 0), ExitReasons.newerThan(stamps, lastLogged = 100L, limit = 10))
    }

    @Test
    fun anEntryEqualToTheMarkWasAlreadyLoggedAndIsSkipped() {
        assertEquals(emptyList<Int>(), ExitReasons.newerThan(listOf(100L, 100L), lastLogged = 100L, limit = 5))
        assertEquals(listOf(0), ExitReasons.newerThan(listOf(101L, 100L), lastLogged = 100L, limit = 5))
    }

    @Test
    fun theLimitKeepsTheMostRecentOnes() {
        val stamps = listOf(10L, 20L, 30L, 40L, 50L)
        assertEquals(listOf(3, 4), ExitReasons.newerThan(stamps, lastLogged = 0L, limit = 2))
        assertEquals(listOf(4), ExitReasons.newerThan(stamps, lastLogged = 0L, limit = 1))
    }

    @Test
    fun aZeroOrNegativeLimitOrAnEmptyListGivesNothing() {
        assertEquals(emptyList<Int>(), ExitReasons.newerThan(listOf(1L, 2L), 0L, 0))
        assertEquals(emptyList<Int>(), ExitReasons.newerThan(listOf(1L, 2L), 0L, -3))
        assertEquals(emptyList<Int>(), ExitReasons.newerThan(emptyList(), 0L, 5))
    }

    @Test
    fun theFirstRunWithNoMarkLogsEverythingUpToTheLimit() {
        assertEquals(listOf(0, 1, 2), ExitReasons.newerThan(listOf(1L, 2L, 3L), lastLogged = 0L, limit = 5))
    }
}

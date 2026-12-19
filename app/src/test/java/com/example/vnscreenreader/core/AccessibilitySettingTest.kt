package com.example.vnscreenreader.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccessibilitySettingTest {

    private val pkg = "com.example.vnscreenreader"
    private val cls = "com.example.vnscreenreader.service.ScreenReaderService"
    private val full = "$pkg/$cls"

    private fun enabled(setting: String?) = AccessibilitySetting.isEnabled(setting, pkg, cls)

    @Test
    fun nothingIsEnabledWhenTheListIsMissingOrBlank() {
        assertFalse(enabled(null))
        assertFalse(enabled(""))
        assertFalse(enabled("   "))
        assertFalse(enabled(":"))
        assertFalse(enabled("::"))
    }

    @Test
    fun theFullComponentNameIsFound() {
        assertTrue(enabled(full))
    }

    @Test
    fun theShortComponentNameIsFound() {
        // Hệ thống có thể lưu lớp viết tắt so với gói.
        assertTrue(enabled("$pkg/.service.ScreenReaderService"))
    }

    @Test
    fun theServiceIsFoundAnywhereInAListOfSeveral() {
        assertTrue(enabled("$full:com.other/com.other.Svc"))
        assertTrue(enabled("com.other/com.other.Svc:$full"))
        assertTrue(enabled("com.a/com.a.A:$full:com.b/.B"))
    }

    @Test
    fun spacesAroundAnEntryAreIgnored() {
        assertTrue(enabled(" $full "))
        assertTrue(enabled("com.other/com.other.Svc: $full "))
    }

    @Test
    fun anotherServiceIsNotMistakenForOurs() {
        assertFalse(enabled("com.other/com.other.Svc"))
        // Cùng lớp, gói khác.
        assertFalse(enabled("com.other/$cls"))
        // Cùng gói, lớp khác.
        assertFalse(enabled("$pkg/$pkg.service.OtherService"))
        // Lớp dài hơn hoặc ngắn hơn một chút.
        assertFalse(enabled("$full" + "X"))
        assertFalse(enabled("$pkg/com.example.vnscreenreader.service.ScreenReaderServic"))
        // Gói khác bắt đầu giống gói của ta.
        assertFalse(enabled("${pkg}2/${pkg}2.service.ScreenReaderService"))
        assertFalse(enabled("$pkg.pro/$cls"))
    }

    @Test
    fun aShortClassOfAnotherPackageIsNotOurs() {
        assertFalse(enabled("com.other/.service.ScreenReaderService"))
    }

    @Test
    fun malformedEntriesNeverMatch() {
        assertFalse(enabled(pkg))
        assertFalse(enabled("/$cls"))
        assertFalse(enabled("$pkg/"))
        assertFalse(enabled("/"))
        assertFalse(enabled("$pkg:$cls"))
    }

    @Test
    fun aMalformedEntryDoesNotHideAValidOne() {
        assertTrue(enabled("garbage::/:$full:/x"))
    }
}

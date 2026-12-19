package com.example.vnscreenreader.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class TranslationModelPlanTest {
    @Test
    fun anAutomaticSourceNeedsTheTargetAndEnglish() {
        assertEquals(listOf("vi", "en"), TranslationModelPlan.languagesFor("auto", "vi"))
        assertEquals(listOf("fr", "en"), TranslationModelPlan.languagesFor("auto", "fr"))
    }

    @Test
    fun anEnglishTargetIsNotListedTwice() {
        assertEquals(listOf("en"), TranslationModelPlan.languagesFor("auto", "en"))
    }

    @Test
    fun aFixedSourceNeedsExactlyThePair() {
        assertEquals(listOf("ja", "vi"), TranslationModelPlan.languagesFor("ja", "vi"))
        assertEquals(listOf("vi", "en"), TranslationModelPlan.languagesFor("vi", "en"))
    }

    @Test
    fun aPairOfTheSameLanguageNeedsOnePackage() {
        assertEquals(listOf("vi"), TranslationModelPlan.languagesFor("vi", "vi"))
    }

    @Test
    fun unsupportedCodesAreDropped() {
        assertEquals(listOf("vi"), TranslationModelPlan.languagesFor("xx", "vi"))
        assertEquals(listOf("en"), TranslationModelPlan.languagesFor("auto", "xx"))
        assertEquals(emptyList<String>(), TranslationModelPlan.languagesFor("xx", "yy"))
    }

    @Test
    fun theFailureExceptionNamesOnlyLanguageCodes() {
        val cause = IllegalStateException("gốc")
        val e = TranslationModelException(listOf("vi", "en"), cause)
        assertEquals("model:vi,en", e.message)
        assertEquals(listOf("vi", "en"), e.languages)
        assertSame(cause, e.cause)
        assertEquals("model:", TranslationModelException(emptyList()).message)
    }
}

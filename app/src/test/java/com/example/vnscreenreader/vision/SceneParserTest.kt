package com.example.vnscreenreader.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SceneParserTest {
    private val full = """
        {"description": "Một căn bếp nhỏ.", "objects": [
           {"name": "cái cốc", "box_2d": [450, 450, 550, 550]},
           {"name": "bếp gas", "position": "bottom-left"},
           {"name": "kệ", "box_2d": [100, 700, 200, 900]}],
         "text": "MUỐI", "warnings": ["Bếp đang nóng"]}
    """.trimIndent()

    @Test fun parsesAllFields() {
        val r = SceneParser.parse(full)!!
        assertEquals("Một căn bếp nhỏ.", r.description)
        assertEquals(listOf("cái cốc", "bếp gas", "kệ"), r.objects.map { it.name })
        assertEquals(listOf(Placement.CENTER, Placement.BOTTOM_LEFT, Placement.TOP_RIGHT), r.objects.map { it.placement })
        assertEquals("MUỐI", r.text)
        assertEquals(listOf("Bếp đang nóng"), r.warnings)
    }

    @Test fun toleratesMarkdownFencesAndTrailingChatter() {
        val r = SceneParser.parse("```json\n$full\n```\nHy vọng điều này giúp ích!")!!
        assertEquals(3, r.objects.size)
    }

    @Test fun proseAnswerIsReadAsTheDescription() {
        val r = SceneParser.parse("Đây là một căn phòng sáng sủa.")!!
        assertEquals("Đây là một căn phòng sáng sủa.", r.description)
        assertTrue(r.objects.isEmpty())
    }

    @Test fun brokenJsonIsNeverReadAloud() {
        assertNull(SceneParser.parse("{\"description\": \"abc\""))
        assertNull(SceneParser.parse("Kết quả: {oops}"))
        assertNull(SceneParser.parse("[1,2,3]"))
        assertNull(SceneParser.parse(""))
        assertNull(SceneParser.parse(null))
    }

    @Test fun deeplyNestedJsonIsRejectedWithoutStackOverflow() {
        val bomb = "{\"description\": \"x\", \"junk\": " + "[".repeat(60_000) + "]".repeat(60_000) + "}"
        assertNull(SceneParser.parse(bomb))
        assertFalse(JsonGuard.depthWithin("[".repeat(25)))
        assertTrue(JsonGuard.depthWithin("[".repeat(24)))
        // Ngoặc nằm trong chuỗi ký tự không tính vào độ sâu.
        assertTrue(JsonGuard.depthWithin("{\"a\": \"" + "[".repeat(500) + "\"}"))
        assertTrue(JsonGuard.depthWithin("{\"a\": \"\\\"" + "[".repeat(500) + "\"}"))
    }

    @Test fun oversizedInputIsRejected() {
        assertNull(SceneParser.parse("x".repeat(SceneParser.MAX_INPUT + 1)))
    }

    @Test fun nullAndWrongTypedFieldsBecomeEmptyNotTheWordNull() {
        val r = SceneParser.parse("""{"description": null, "text": "abc", "warnings": [null, 5, "ok"]}""")!!
        assertEquals("", r.description)
        assertEquals("abc", r.text)
        assertEquals(listOf("ok"), r.warnings)
        assertNull(SceneParser.parse("""{"description": 123}"""))
        assertNull(SceneParser.parse("{}"))
    }

    @Test fun limitsAreEnforced() {
        val objs = (1..40).joinToString(",") { """{"name": "o$it", "position": "center"}""" }
        val warns = (1..10).joinToString(",") { "\"w$it\"" }
        val r = SceneParser.parse("""{"description": "d", "objects": [$objs], "warnings": [$warns]}""")!!
        assertEquals(SceneParser.MAX_OBJECTS, r.objects.size)
        assertEquals(SceneParser.MAX_WARNINGS, r.warnings.size)
        val long = SceneParser.parse("""{"description": "${"a".repeat(5_000)}"}""")!!
        assertEquals(SceneParser.MAX_DESCRIPTION, long.description.length)
    }

    @Test fun objectsWithoutNamesAreSkippedAndBadPlacementsBecomeNull() {
        val r = SceneParser.parse(
            """{"description":"d","objects":[{"position":"center"},{"name":"  "},{"name":"a","box_2d":[1,2,3]},{"name":"b","box_2d":["x",0,1,1],"position":"nonsense"}]}""",
        )!!
        assertEquals(listOf("a", "b"), r.objects.map { it.name })
        assertEquals(listOf(null, null), r.objects.map { it.placement })
    }

    @Test fun cleanRemovesControlAndBidiCharactersAndCollapsesSpace() {
        assertEquals("abc", SceneParser.clean("a\u0000b‮c", 100))
        assertEquals("hello world", SceneParser.clean("  hello \n\t world  ", 100))
        assertEquals("ab", SceneParser.clean("a​b﻿", 100))
        assertEquals("a", SceneParser.clean("a😀b", 2)) // không cắt đôi cặp thay thế
    }

    @Test fun extractFindsTheFirstBalancedObjectAndIgnoresBracesInStrings() {
        assertEquals("""{"a":"}{"}""", SceneParser.extractJsonObject("""xx {"a":"}{"} yy {"b":1}"""))
        assertNull(SceneParser.extractJsonObject("no braces"))
        assertNull(SceneParser.extractJsonObject("{\"a\": 1"))
        assertNotNull(SceneParser.extractJsonObject("{}"))
    }
}

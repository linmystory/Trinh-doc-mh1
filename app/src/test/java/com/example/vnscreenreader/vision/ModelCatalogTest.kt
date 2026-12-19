package com.example.vnscreenreader.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Danh sách mô hình theo nhà cung cấp: yêu cầu GET, đọc trang, lọc, sắp xếp, phân trang, lỗi. */
class ModelCatalogTest {
    private val key = "SECRET-KEY-1234567890abcdef"

    private val geminiBody = """{"models":[
      {"name":"models/gemini-3.8-flash","displayName":"Gemini 3.8 Flash","supportedGenerationMethods":["generateContent","countTokens"]},
      {"name":"models/gemini-3.6-flash","displayName":"Gemini 3.6 Flash","supportedGenerationMethods":["generateContent"]},
      {"name":"models/gemini-3.8-flash-preview-09-2025","displayName":"Gemini 3.8 Flash Preview","supportedGenerationMethods":["generateContent"]},
      {"name":"models/gemini-embedding-001","displayName":"Embedding","supportedGenerationMethods":["embedContent"]},
      {"name":"models/gemini-live-9","supportedGenerationMethods":["bidiGenerateContent"]},
      {"name":"models/gemini-3.8-flash-image","supportedGenerationMethods":["generateContent"]},
      {"name":"models/gemini-3.8-flash-tts","supportedGenerationMethods":["generateContent"]},
      {"name":"models/gemini-countonly","supportedGenerationMethods":["countTokens"]},
      {"name":"models/gemma-3-27b-it","supportedGenerationMethods":["generateContent"]},
      {"name":"models/gemini-3.10-flash","displayName":"Gemini 3.10 Flash","supportedGenerationMethods":["generateContent"]},
      {"name":"models/gemini bad name","supportedGenerationMethods":["generateContent"]},
      {"name":"models/gemini-nomethods"},
      {"displayName":"không có name"},
      7, null
    ],"nextPageToken":"tok2"}"""

    private val anthropicBody = """{"data":[
      {"type":"model","id":"claude-haiku-5-5","display_name":"Claude Haiku 5.5","created_at":"2026-01-01T00:00:00Z","capabilities":{"image_input":{"supported":true}},"lifecycle":"active"},
      {"id":"claude-old-1","display_name":"Old","lifecycle":"retired"},
      {"id":"claude-dep-1","display_name":"Dep","lifecycle":"deprecated"},
      {"id":"claude-text-only","display_name":"Text","capabilities":{"image_input":{"supported":false}}},
      {"id":"claude-unknown-caps","display_name":"Unknown"},
      {"id":"claude-obj-retired","display_name":"Obj","lifecycle":{"status":"retired"}},
      {"id":"claude bad id","display_name":"Bad"},
      {"id":"claude-same-name","display_name":"claude-same-name"}
    ],"has_more":true,"first_id":"claude-haiku-5-5","last_id":"claude-same-name"}"""

    private val openAiBody = """{"object":"list","data":[
      {"id":"gpt-5.4-mini","object":"model","created":1700000200,"owned_by":"openai"},
      {"id":"gpt-5.4","object":"model","created":1700000300,"owned_by":"openai"},
      {"id":"o9","created":1700000100},
      {"id":"chatgpt-4o-latest","created":1700000050},
      {"id":"text-embedding-9","created":1},
      {"id":"whisper-1","created":2},
      {"id":"gpt-5.4-realtime-preview","created":3},
      {"id":"gpt-image-2","created":4},
      {"id":"gpt-5.4-transcribe","created":5},
      {"id":"dall-e-3","created":6},
      {"id":"davinci-002","created":7},
      {"id":"omni-moderation-latest","created":8},
      {"id":"gpt-4o-search-preview","created":9}
    ]}"""

    private fun ok(provider: CloudProvider, body: String): ModelPage =
        (ModelCatalog.parsePage(provider, 200, body) as ModelPageResult.Ok).page

    private fun failure(provider: CloudProvider, status: Int, body: String?) =
        (ModelCatalog.parsePage(provider, status, body) as ModelPageResult.Failure).kind

    // ---- Yêu cầu ----

    @Test fun geminiListRequest() {
        val r = ModelCatalog.listRequest(CloudProvider.GEMINI, key)!!
        assertEquals("GET", r.method)
        assertEquals("https://generativelanguage.googleapis.com/v1beta/models?pageSize=100", r.url)
        assertEquals(key, r.headers["x-goog-api-key"])
        assertEquals("", r.body)
        assertFalse("khóa không được nằm trong URL", r.url.contains(key))
        val next = ModelCatalog.listRequest(CloudProvider.GEMINI, key, "abc+/=_-")!!
        assertTrue(next.url, next.url.endsWith("&pageToken=abc%2B%2F%3D_-"))
    }

    @Test fun anthropicListRequest() {
        val r = ModelCatalog.listRequest(CloudProvider.ANTHROPIC, key)!!
        assertEquals("GET", r.method)
        assertEquals("https://api.anthropic.com/v1/models?limit=100", r.url)
        assertEquals(key, r.headers["x-api-key"])
        assertEquals("2023-06-01", r.headers["anthropic-version"])
        assertEquals("https://api.anthropic.com/v1/models?limit=100&after_id=claude-x-1", ModelCatalog.listRequest(CloudProvider.ANTHROPIC, key, "claude-x-1")!!.url)
    }

    @Test fun openAiListRequest() {
        val r = ModelCatalog.listRequest(CloudProvider.OPENAI, key)!!
        assertEquals("GET", r.method)
        assertEquals("https://api.openai.com/v1/models", r.url)
        assertEquals("Bearer $key", r.headers["Authorization"])
        assertEquals("OpenAI không phân trang: bỏ qua mã trang", r.url, ModelCatalog.listRequest(CloudProvider.OPENAI, key, "abc")!!.url)
    }

    @Test fun listRequestRejectsMissingKeyAndUnsafeCursors() {
        for (p in CloudProvider.entries) {
            assertNull(ModelCatalog.listRequest(p, ""))
            for (bad in listOf("a b", "x\ny", "a&b=c", "a?b", "%2e%2e", "é", "a#b", "", "x".repeat(513))) {
                assertNull("${p.name} '$bad'", ModelCatalog.listRequest(p, key, bad))
            }
        }
    }

    @Test fun everyListRequestStaysOnTheProviderHostOverHttps() {
        for (p in CloudProvider.entries) {
            val r = ModelCatalog.listRequest(p, key, "tok")!!
            assertTrue(r.url, r.url.startsWith("https://${p.host}/"))
            assertTrue(r.body.isEmpty())
            assertFalse("yêu cầu liệt kê không gửi ảnh hay nội dung", r.headers.containsKey("Content-Type"))
        }
    }

    // ---- Đọc trang ----

    @Test fun geminiPageKeepsOnlyGenerativeGeminiModels() {
        val page = ok(CloudProvider.GEMINI, geminiBody)
        assertEquals(
            listOf("gemini-3.8-flash", "gemini-3.6-flash", "gemini-3.8-flash-preview-09-2025", "gemini-3.10-flash", "gemini-nomethods"),
            page.models.map { it.id },
        )
        assertEquals("tok2", page.next)
        assertEquals("Gemini 3.8 Flash (gemini-3.8-flash)", page.models[0].label)
        assertEquals("thiếu tên hiển thị thì nhãn là id", "gemini-nomethods", page.models.last().label)
    }

    @Test fun geminiOrderPutsNewestStableFirstAndPreviewsLast() {
        val models = ModelCatalog.assemble(CloudProvider.GEMINI, listOf(ok(CloudProvider.GEMINI, geminiBody)))
        assertEquals(
            listOf("gemini-nomethods", "gemini-3.10-flash", "gemini-3.8-flash", "gemini-3.6-flash", "gemini-3.8-flash-preview-09-2025"),
            models.map { it.id },
        )
    }

    @Test fun geminiPageWithoutTokenHasNoNext() {
        assertNull(ok(CloudProvider.GEMINI, """{"models":[]}""").next)
        assertNull(ok(CloudProvider.GEMINI, """{"models":[],"nextPageToken":""}""").next)
        assertNull(ok(CloudProvider.GEMINI, """{"models":[],"nextPageToken":5}""").next)
    }

    @Test fun anthropicPageDropsRetiredDeprecatedAndTextOnlyModels() {
        val page = ok(CloudProvider.ANTHROPIC, anthropicBody)
        assertEquals(listOf("claude-haiku-5-5", "claude-unknown-caps", "claude-same-name"), page.models.map { it.id })
        assertEquals("Claude Haiku 5.5 (claude-haiku-5-5)", page.models[0].label)
        assertEquals("claude-same-name", page.models[2].label)
        assertEquals("claude-same-name", page.next)
    }

    @Test fun anthropicPageEndsWhenThereIsNoMore() {
        assertNull(ok(CloudProvider.ANTHROPIC, """{"data":[],"has_more":false,"last_id":"x"}""").next)
        assertNull(ok(CloudProvider.ANTHROPIC, """{"data":[],"has_more":true}""").next)
        assertNull(ok(CloudProvider.ANTHROPIC, """{"data":[],"has_more":"yes","last_id":"x"}""").next)
    }

    @Test fun openAiPageKeepsChatModelsNewestFirst() {
        val models = ModelCatalog.assemble(CloudProvider.OPENAI, listOf(ok(CloudProvider.OPENAI, openAiBody)))
        assertEquals(listOf("gpt-5.4", "gpt-5.4-mini", "o9", "chatgpt-4o-latest"), models.map { it.id })
        assertNull(ok(CloudProvider.OPENAI, openAiBody).next)
    }

    @Test fun errorStatusesMapToSpokenFailures() {
        for (p in CloudProvider.entries) {
            assertEquals(CloudFailure.AUTH, failure(p, 401, "{}"))
            assertEquals(CloudFailure.AUTH, failure(p, 403, ""))
            assertEquals(CloudFailure.LIMIT, failure(p, 429, null))
            assertEquals(CloudFailure.SERVER, failure(p, 500, "{}"))
            assertEquals(CloudFailure.MODEL, failure(p, 404, "{}"))
        }
        assertEquals(CloudFailure.AUTH, failure(CloudProvider.GEMINI, 400, """{"error":{"message":"API key not valid. Please pass a valid API key."}}"""))
    }

    @Test fun unusableBodiesAreEmptyNotCrashes() {
        for (p in CloudProvider.entries) {
            assertEquals(CloudFailure.EMPTY, failure(p, 200, null))
            assertEquals(CloudFailure.EMPTY, failure(p, 200, ""))
            assertEquals(CloudFailure.EMPTY, failure(p, 200, "not json"))
            assertEquals(CloudFailure.EMPTY, failure(p, 200, "[".repeat(50_000)))
            assertEquals(CloudFailure.EMPTY, failure(p, 200, "x".repeat(CloudCodec.MAX_BODY_CHARS + 1)))
            assertTrue("thân hợp lệ nhưng không có mô hình là trang rỗng", ok(p, "{}").models.isEmpty())
            assertTrue(ok(p, """{"models":"x","data":{"a":1}}""").models.isEmpty())
        }
    }

    // ---- Gộp trang, gợi ý, tiện ích ----

    @Test fun assembleRemovesDuplicatesAcrossPagesAndCapsTheList() {
        val a = ModelPage((1..30).map { ModelOption("gemini-$it", "gemini-$it") }, "next")
        val b = ModelPage((20..60).map { ModelOption("gemini-$it", "gemini-$it") }, null)
        val models = ModelCatalog.assemble(CloudProvider.GEMINI, listOf(a, b))
        assertEquals(ModelCatalog.MAX_MODELS, models.size)
        assertEquals(models.size, models.map { it.id }.toSet().size)
        assertEquals("gemini-60", models.first().id)
        assertEquals(emptyList<ModelOption>(), ModelCatalog.assemble(CloudProvider.OPENAI, emptyList()))
    }

    @Test fun builtInSuggestionsAreValidAndStartWithTheDefault() {
        for (p in CloudProvider.entries) {
            val list = ModelCatalog.suggestions(p)
            assertEquals(list.map { it.id }.toSet().size, list.size)
            for (m in list) {
                assertNotNull("${p.name} ${m.id}", ModelRules.sanitize(m.id))
                assertTrue(m.label.isNotBlank())
            }
            if (p.defaultModel.isNotEmpty()) assertEquals(p.defaultModel, list.first().id)
        }
        assertTrue("OpenAI chưa có mã mô hình đã kiểm: để trống thay vì đoán", ModelCatalog.suggestions(CloudProvider.OPENAI).isEmpty())
    }

    @Test fun modelFilters() {
        assertTrue(ModelCatalog.isGeminiChatId("gemini-3.8-flash"))
        assertTrue(ModelCatalog.isGeminiChatId("GEMINI-flash-latest"))
        for (bad in listOf("gemma-3", "gemini-embedding-1", "gemini-2-flash-live", "gemini-x-tts", "gemini-x-image-preview", "gemini-robotics-er", "text-bison")) {
            assertFalse(bad, ModelCatalog.isGeminiChatId(bad))
        }
        assertTrue(ModelCatalog.isOpenAiChatId("gpt-5.4"))
        assertTrue(ModelCatalog.isOpenAiChatId("o3-mini"))
        assertTrue(ModelCatalog.isOpenAiChatId("chatgpt-4o-latest"))
        for (bad in listOf("omni-moderation-latest", "whisper-1", "tts-1", "text-embedding-3-small", "gpt-4o-audio-preview", "dall-e-3", "gpt-image-1", "o3-deep-research", "ft:gpt-x")) {
            assertFalse(bad, ModelCatalog.isOpenAiChatId(bad))
        }
    }

    @Test fun naturalOrderComparesNumberChunksByValue() {
        assertTrue(NaturalOrder.compare("gemini-3.10", "gemini-3.8") > 0)
        assertTrue(NaturalOrder.compare("x2", "x10") < 0)
        assertEquals(0, NaturalOrder.compare("abc", "abc"))
        assertEquals(0, NaturalOrder.compare("a01", "a1"))
        assertTrue(NaturalOrder.compare("a1", "a") > 0)
        assertTrue("chữ số đứng trước chữ cái", NaturalOrder.compare("gemini-3", "gemini-x") < 0)
        assertTrue(NaturalOrder.compare("a", "b") < 0)
    }

    @Test fun urlQueryEncodesEverythingButUnreservedCharacters() {
        assertEquals("abc-._~XYZ019", UrlQuery.encode("abc-._~XYZ019"))
        assertEquals("%20%2F%2B%3D%26%3F%23%25%C3%A9", UrlQuery.encode(" /+=&?#%é"))
        assertEquals("", UrlQuery.encode(""))
    }
}

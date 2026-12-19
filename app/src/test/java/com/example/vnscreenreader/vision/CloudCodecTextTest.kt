package com.example.vnscreenreader.vision

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Yêu cầu/đáp án dạng CHỮ THUẦN (dịch): không ảnh, khóa chỉ ở tiêu đề, không lưu phía máy chủ khi có thể. */
class CloudCodecTextTest {
    private val key = "SECRET-KEY-1234567890abcdef"
    private val prompt = "Translate \"hello\"\nthành tiếng Việt — 100% {ok} \$x"

    private fun spec(p: CloudProvider, model: String = p.defaultModel.ifEmpty { "some-model" }, gemini: GeminiApi = GeminiApi.INTERACTIONS) =
        checkNotNull(CloudCodec.buildTextRequest(CloudConfig(p, model, key), prompt, gemini))

    // ---- Yêu cầu ----

    @Test
    fun geminiInteractionsRequestIsTextOnlyAndNotStored() {
        val r = spec(CloudProvider.GEMINI)
        assertEquals("https://generativelanguage.googleapis.com/v1beta/interactions", r.url)
        assertEquals(key, r.headers["x-goog-api-key"])
        val body = JSONObject(r.body)
        val input = body.getJSONArray("input")
        assertEquals(1, input.length())
        assertEquals("text", input.getJSONObject(0).getString("type"))
        assertEquals(prompt, input.getJSONObject(0).getString("text"))
        assertFalse("chữ trên màn hình không được lưu ở máy chủ", body.getBoolean("store"))
        assertFalse(r.body.contains("image"))
    }

    @Test
    fun geminiGenerateContentRequestIsTextOnly() {
        val r = spec(CloudProvider.GEMINI, gemini = GeminiApi.GENERATE_CONTENT)
        assertEquals("https://generativelanguage.googleapis.com/v1beta/models/${CloudProvider.GEMINI.defaultModel}:generateContent", r.url)
        val body = JSONObject(r.body)
        val content = body.getJSONArray("contents").getJSONObject(0)
        assertEquals("user", content.getString("role"))
        val parts = content.getJSONArray("parts")
        assertEquals(1, parts.length())
        assertEquals(prompt, parts.getJSONObject(0).getString("text"))
        assertEquals(0.2, body.getJSONObject("generationConfig").getDouble("temperature"), 1e-9)
        assertFalse(r.body.contains("inlineData"))
    }

    @Test
    fun anthropicRequestIsTextOnlyWithABoundedOutput() {
        val r = spec(CloudProvider.ANTHROPIC)
        assertEquals("https://api.anthropic.com/v1/messages", r.url)
        assertEquals(key, r.headers["x-api-key"])
        assertTrue(r.headers.getValue("anthropic-version").isNotBlank())
        val body = JSONObject(r.body)
        val maxTokens = body.getInt("max_tokens")
        assertTrue("max_tokens=$maxTokens", maxTokens in 1..8_192)
        val message = body.getJSONArray("messages").getJSONObject(0)
        assertEquals("user", message.getString("role"))
        val content = message.getJSONArray("content")
        assertEquals(1, content.length())
        assertEquals("text", content.getJSONObject(0).getString("type"))
        assertEquals(prompt, content.getJSONObject(0).getString("text"))
    }

    @Test
    fun openAiRequestIsTextOnly() {
        val r = spec(CloudProvider.OPENAI)
        assertEquals("https://api.openai.com/v1/chat/completions", r.url)
        assertEquals("Bearer $key", r.headers["Authorization"])
        val content = JSONObject(r.body).getJSONArray("messages").getJSONObject(0).getJSONArray("content")
        assertEquals(1, content.length())
        assertEquals(prompt, content.getJSONObject(0).getString("text"))
        assertFalse(r.body.contains("image_url"))
    }

    @Test
    fun theKeyNeverAppearsInTheUrlOrTheBody() {
        for (p in CloudProvider.entries) {
            for (api in GeminiApi.entries) {
                val r = spec(p, gemini = api)
                assertFalse("${p.id}/${api.name}: khóa nằm trong URL", r.url.contains(key))
                assertFalse("${p.id}/${api.name}: khóa nằm trong thân", r.body.contains(key))
                assertTrue("${p.id}/${api.name}: phải dùng HTTPS", r.url.startsWith("https://"))
            }
        }
    }

    @Test
    fun theHostIsAlwaysTheProvidersOwnHost() {
        for (p in CloudProvider.entries) {
            assertTrue(spec(p).url.startsWith("https://${p.host}/"))
        }
    }

    @Test
    fun aRequestIsRefusedWithoutAKeyAPromptOrAValidModel() {
        val good = CloudConfig(CloudProvider.OPENAI, "gpt-x", key)
        assertNotNull(CloudCodec.buildTextRequest(good, prompt))
        assertNull(CloudCodec.buildTextRequest(CloudConfig(CloudProvider.OPENAI, "gpt-x", ""), prompt))
        assertNull(CloudCodec.buildTextRequest(good, ""))
        assertNull(CloudCodec.buildTextRequest(CloudConfig(CloudProvider.OPENAI, "", key), prompt))
        assertNull(CloudCodec.buildTextRequest(CloudConfig(CloudProvider.GEMINI, "../evil?x=1", key), prompt))
        assertNull(CloudCodec.buildTextRequest(CloudConfig(CloudProvider.GEMINI, "model with space", key), prompt))
    }

    @Test
    fun aModelNameCannotInjectIntoTheGeminiPath() {
        for (bad in listOf("a/b", "a:b", "a?b", "a#b", "a b", "a%2Fb", "..", "-start")) {
            assertNull("model=$bad", CloudCodec.buildTextRequest(CloudConfig(CloudProvider.GEMINI, bad, key), prompt, GeminiApi.GENERATE_CONTENT))
        }
    }

    // ---- Đáp án ----

    @Test
    fun geminiGenerateContentAnswerIsRead() {
        val body = """{"candidates":[{"content":{"parts":[{"text":"Xin chào"}]}}]}"""
        assertEquals(TextOutcome.Text("Xin chào"), CloudCodec.extractText(CloudProvider.GEMINI, 200, body))
    }

    @Test
    fun geminiThoughtPartsAreNotTheAnswer() {
        val body = """{"candidates":[{"content":{"parts":[{"thought":true,"text":"suy nghĩ"},{"text":"Xin chào"}]}}]}"""
        assertEquals(TextOutcome.Text("Xin chào"), CloudCodec.extractText(CloudProvider.GEMINI, 200, body))
    }

    @Test
    fun geminiInteractionsAnswerIsReadFromTheLastModelOutputStep() {
        val body = """{"steps":[{"type":"thought","summary":"x"},{"type":"model_output","content":[{"type":"text","text":"Xin chào"}]}]}"""
        assertEquals(TextOutcome.Text("Xin chào"), CloudCodec.extractText(CloudProvider.GEMINI, 200, body))
    }

    @Test
    fun anthropicAnswerIsRead() {
        val body = """{"content":[{"type":"text","text":"Xin "},{"type":"text","text":"chào"}],"stop_reason":"end_turn"}"""
        assertEquals(TextOutcome.Text("Xin chào"), CloudCodec.extractText(CloudProvider.ANTHROPIC, 200, body))
    }

    @Test
    fun openAiAnswerIsReadFromAStringOrParts() {
        val s = """{"choices":[{"message":{"content":"Xin chào"}}]}"""
        val parts = """{"choices":[{"message":{"content":[{"type":"text","text":"Xin chào"}]}}]}"""
        assertEquals(TextOutcome.Text("Xin chào"), CloudCodec.extractText(CloudProvider.OPENAI, 200, s))
        assertEquals(TextOutcome.Text("Xin chào"), CloudCodec.extractText(CloudProvider.OPENAI, 200, parts))
    }

    @Test
    fun refusalsAndEmptyAnswersAreFailuresNotText() {
        assertEquals(TextOutcome.Failure(CloudFailure.BLOCKED), CloudCodec.extractText(CloudProvider.ANTHROPIC, 200, """{"content":[],"stop_reason":"refusal"}"""))
        assertEquals(TextOutcome.Failure(CloudFailure.EMPTY), CloudCodec.extractText(CloudProvider.ANTHROPIC, 200, """{"content":[{"type":"text","text":"  "}]}"""))
        assertEquals(TextOutcome.Failure(CloudFailure.BLOCKED), CloudCodec.extractText(CloudProvider.OPENAI, 200, """{"choices":[{"finish_reason":"content_filter","message":{"content":null}}]}"""))
        assertEquals(TextOutcome.Failure(CloudFailure.EMPTY), CloudCodec.extractText(CloudProvider.OPENAI, 200, """{"choices":[]}"""))
        assertEquals(TextOutcome.Failure(CloudFailure.BLOCKED), CloudCodec.extractText(CloudProvider.GEMINI, 200, """{"promptFeedback":{"blockReason":"SAFETY"}}"""))
    }

    @Test
    fun brokenBodiesAreFailuresNotCrashes() {
        for (p in CloudProvider.entries) {
            for (body in listOf(null, "", "not json", "[]", "{", """{"content":"x"}""", "null")) {
                val r = CloudCodec.extractText(p, 200, body)
                assertTrue("${p.id} body=$body -> $r", r is TextOutcome.Failure)
            }
        }
    }

    @Test
    fun httpErrorsMapToTheUsualFailures() {
        val expected = mapOf(
            401 to CloudFailure.AUTH, 403 to CloudFailure.AUTH, 429 to CloudFailure.LIMIT, 408 to CloudFailure.TIMEOUT,
            404 to CloudFailure.MODEL, 500 to CloudFailure.SERVER, 503 to CloudFailure.SERVER,
        )
        for ((status, failure) in expected) {
            assertEquals("status $status", TextOutcome.Failure(failure), CloudCodec.extractText(CloudProvider.OPENAI, status, "{}"))
        }
    }

    @Test
    fun anErrorBodyThatEchoesTheKeyOrTheTextIsNeverReturned() {
        // Kết quả lỗi chỉ mang loại lỗi (enum), không mang thân phản hồi: không thể lọt vào nhật ký/lời đọc.
        val r = CloudCodec.extractText(CloudProvider.OPENAI, 401, """{"error":{"message":"Incorrect API key provided: $key"}}""")
        assertEquals(TextOutcome.Failure(CloudFailure.AUTH), r)
        assertFalse(r.toString().contains(key))
    }
}

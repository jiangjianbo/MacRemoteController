package com.macscreen.core.voice

import org.json.JSONArray
import org.json.JSONObject
import kotlin.test.*

/** T59：本地大模型（OpenAI 兼容本地端点）转写器单测。 */
class LocalLlmTranscriberTest {
    private fun config(model: String = "gemma-3n") = LocalLlmTranscriberConfig(
        baseUrl = "http://127.0.0.1:8888/",
        model = model,
    )

    private fun chatResponse(content: String): String =
        JSONObject()
            .put("choices", JSONArray().put(
                JSONObject().put("message", JSONObject().put("content", content))))
            .toString()

    @Test
    fun chatRequestCarriesPromptAndBase64Wav() {
        val transcriber = LocalLlmTranscriber(config(), FakeHttpPoster())
        val wav = WavEncoder.encode(shortArrayOf(1, -1, 32767))
        val body = String(transcriber.buildChatRequest(wav, "m1"), Charsets.UTF_8)
        val obj = JSONObject(body)

        assertEquals("m1", obj.getString("model"))
        assertEquals(false, obj.getBoolean("stream"))
        val content = obj.getJSONArray("messages").getJSONObject(0).getJSONArray("content")
        assertEquals("text", content.getJSONObject(0).getString("type"))
        assertTrue(content.getJSONObject(0).getString("text").isNotBlank(), "应携带转写指令")
        val audio = content.getJSONObject(1)
        assertEquals("input_audio", audio.getString("type"))
        val payload = audio.getJSONObject("input_audio")
        assertEquals("wav", payload.getString("format"))
        val decoded = java.util.Base64.getDecoder().decode(payload.getString("data"))
        assertTrue(decoded.contentEquals(wav), "音频应为完整 WAV 的 base64")
    }

    @Test
    fun transcribePostsToChatCompletionsAndParsesStringContent() {
        val http = FakeHttpPoster().apply {
            nextResult = HttpPoster.HttpResult(200, chatResponse("你好世界").toByteArray())
        }
        val text = LocalLlmTranscriber(config(), http).transcribe(WavEncoder.encode(shortArrayOf(5)))
        assertEquals("你好世界", text)
        assertEquals(1, http.calls.size)
        // 尾部斜杠应被规范化，不出现双斜杠
        assertEquals("http://127.0.0.1:8888/v1/chat/completions", http.calls[0].url)
        assertEquals("application/json", http.calls[0].contentType)
    }

    @Test
    fun parsesArrayOfContentParts() {
        val content = JSONArray()
            .put(JSONObject().put("type", "text").put("text", "分段"))
            .put(JSONObject().put("type", "input_audio").put("input_audio", JSONObject()))
            .put(JSONObject().put("type", "text").put("text", "一"))
        val body = JSONObject().put("choices", JSONArray().put(
            JSONObject().put("message", JSONObject().put("content", content)))).toString()
        val transcriber = LocalLlmTranscriber(
            config(),
            FakeHttpPoster().apply { nextResult = HttpPoster.HttpResult(200, body.toByteArray()) })
        assertEquals("分段一", transcriber.transcribe(ByteArray(4)))
    }

    @Test
    fun blankModelProbesModelsListAndUsesFirst() {
        val http = FakeHttpPoster().apply {
            nextGetResult = HttpPoster.HttpResult(
                200, """{"data":[{"id":"gemma-3n-e4b"},{"id":"smol"}]}""".toByteArray())
            nextResult = HttpPoster.HttpResult(200, chatResponse("ok").toByteArray())
        }
        val transcriber = LocalLlmTranscriber(config(model = ""), http)
        assertEquals("ok", transcriber.transcribe(ByteArray(4)))
        assertEquals(1, http.getCalls.size)
        assertEquals("http://127.0.0.1:8888/v1/models", http.getCalls[0].url)
        // chat 请求体里应填探测到的首个模型
        assertEquals("gemma-3n-e4b",
            JSONObject(String(http.calls[0].body, Charsets.UTF_8)).getString("model"))
    }

    @Test
    fun blankModelWithEmptyModelListFails() {
        val http = FakeHttpPoster()   // nextGetResult 默认 {"data":[]}
        val ex = assertFailsWith<TranscribeException> {
            LocalLlmTranscriber(config(model = ""), http).transcribe(ByteArray(4))
        }
        assertTrue(ex.message!!.contains("模型"), "应提示无可用模型：${ex.message}")
    }

    @Test
    fun httpErrorAndServiceErrorSurface() {
        val httpError = LocalLlmTranscriber(
            config(),
            FakeHttpPoster().apply { nextResult = HttpPoster.HttpResult(500, "boom".toByteArray()) })
        assertTrue(assertFailsWith<TranscribeException> { httpError.transcribe(ByteArray(4)) }
            .message!!.contains("HTTP 500"))

        val body = JSONObject().put("error", JSONObject().put("message", "模型未加载")).toString()
        val svcError = LocalLlmTranscriber(
            config(),
            FakeHttpPoster().apply { nextResult = HttpPoster.HttpResult(200, body.toByteArray()) })
        assertTrue(assertFailsWith<TranscribeException> { svcError.transcribe(ByteArray(4)) }
            .message!!.contains("模型未加载"))
    }

    @Test
    fun listModelsAcceptsDataObjectAndBareArray() {
        val obj = LocalLlmTranscriber.parseModelsResponse(
            """{"data":[{"id":"a"},{"id":"b"},{"other":1}]}""".toByteArray())
        assertEquals(listOf("a", "b"), obj)

        val bare = LocalLlmTranscriber.parseModelsResponse("""["x","y"]""".toByteArray())
        assertEquals(listOf("x", "y"), bare)

        // 项缺 id / 空白 id 被跳过
        val sparse = LocalLlmTranscriber.parseModelsResponse(
            """{"data":[{"n":"c"},{"id":"  "}]}""".toByteArray())
        assertTrue(sparse.isEmpty())
    }

    @Test
    fun listModelsReportsProbeFailure() {
        val http = FakeHttpPoster().apply { nextGetResult = HttpPoster.HttpResult(404, ByteArray(0)) }
        val ex = assertFailsWith<TranscribeException> {
            LocalLlmTranscriber.listModels(http, "http://127.0.0.1:9999")
        }
        assertTrue(ex.message!!.contains("404"))
        assertEquals("http://127.0.0.1:9999/v1/models", http.getCalls[0].url)
    }

    @Test
    fun defaultGetIsUnsupported() {
        // 未覆写 get 的 HttpPoster：探测返回 501，报错可见
        val stub = object : HttpPoster {
            override fun post(url: String, headers: Map<String, String>, contentType: String,
                              body: ByteArray): HttpPoster.HttpResult = TODO("不用")
        }
        val ex = assertFailsWith<TranscribeException> {
            LocalLlmTranscriber.listModels(stub, "http://127.0.0.1:8888")
        }
        assertTrue(ex.message!!.contains("501"))
    }

    @Test
    fun urlNormalization() {
        assertEquals("http://h:1", LocalLlmTranscriber.normalizeBase(" http://h:1/ "))
        assertEquals("http://h:1/v1/chat/completions", LocalLlmTranscriber.chatUrl("http://h:1///"))
        assertEquals("http://h:1/v1/models", LocalLlmTranscriber.modelsUrl("http://h:1"))
    }

    /** T62：转写错误带结构化码与参数，手机端据此出本地化提示（message 仅日志用）。 */
    @Test
    fun errorsCarryCodesForLocalization() {
        val transcriber = LocalLlmTranscriber(config(), FakeHttpPoster())

        fun codeOf(block: () -> Unit): Pair<TranscribeException.Code, Any?> {
            // 首参是 message，lambda 必须具名传入
            val ex = assertFailsWith<TranscribeException>(block = block)
            return ex.code to ex.args.firstOrNull()
        }

        assertEquals(TranscribeException.Code.EMPTY_RESPONSE to null,
            codeOf { transcriber.parseChatResponse(ByteArray(0)) })
        assertEquals(TranscribeException.Code.BAD_RESPONSE to "choices",
            codeOf { transcriber.parseChatResponse("{}".toByteArray()) })
        assertEquals(TranscribeException.Code.BAD_RESPONSE to "choices[0].message",
            codeOf { transcriber.parseChatResponse("""{"choices":[]}""".toByteArray()) })
        assertEquals(TranscribeException.Code.SERVICE_ERROR to "模型未加载",
            codeOf { transcriber.parseChatResponse("""{"error":{"message":"模型未加载"}}""".toByteArray()) })
        assertEquals(TranscribeException.Code.BAD_RESPONSE to "data",
            codeOf { LocalLlmTranscriber.parseModelsResponse("{}".toByteArray()) })
        assertEquals(TranscribeException.Code.NO_MODEL to null,
            codeOf { LocalLlmTranscriber(config(model = ""), FakeHttpPoster()).transcribe(ByteArray(4)) })
        assertEquals(TranscribeException.Code.HTTP_STATUS to 404,
            codeOf {
                LocalLlmTranscriber.listModels(
                    FakeHttpPoster().apply { nextGetResult = HttpPoster.HttpResult(404, ByteArray(0)) },
                    "http://127.0.0.1:9999")
            })
        // 云端转写器：同一异常类型
        val cloud = CloudTranscriber(
            CloudTranscriberConfig(url = "http://x", apiKey = "", model = "m"),
            FakeHttpPoster())
        assertEquals(TranscribeException.Code.MISSING_FIELD to "text",
            codeOf { cloud.parseResponse("{}".toByteArray()) })
    }
}

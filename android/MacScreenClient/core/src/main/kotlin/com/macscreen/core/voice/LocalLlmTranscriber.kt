package com.macscreen.core.voice

import org.json.JSONArray
import org.json.JSONObject

/**
 * 本地大模型转写配置（T59）：指向本机（或局域网内）OpenAI 兼容端点，
 * 如 Google AI Edge Gallery Edge Server（社区 fork，默认 http://127.0.0.1:8888）、
 * Ollama、llama.cpp server 等——只约定协议不绑定厂商，避免硬编码。
 */
data class LocalLlmTranscriberConfig(
    /** 服务根地址，如 http://127.0.0.1:8888（自动补 /v1/chat/completions、/v1/models）。 */
    val baseUrl: String,
    /** 模型名；空 = 启动时经 /v1/models 探测取首个（单模型本地服务常见形态）。 */
    val model: String = "",
    /** 转写指令（随音频发给模型）。默认值为中文日志/单测用；App 侧按界面语言传入本地化文案（T62）。 */
    val prompt: String = "请把这段语音原样转写成文字，只输出转写文本，不要解释、不要标点修饰。",
)

/**
 * 本地大模型语音转文字（T59）：把 WAV 以 OpenAI chat/completions 的 input_audio
 * 内容段（base64）发给可配置的本地 OpenAI 兼容端点，取回复文本作为转写结果。
 * 请求构造、响应解析与模型探测均为纯逻辑，可单测（FakeHttpPoster）。
 */
class LocalLlmTranscriber(
    private val config: LocalLlmTranscriberConfig,
    private val http: HttpPoster,
) {

    /** 转写失败抛 TranscribeException（与 CloudTranscriber 同一异常类型）。 */
    fun transcribe(wavBytes: ByteArray): String {
        val model = config.model.ifBlank {
            listModels(http, config.baseUrl).firstOrNull()
                ?: throw TranscribeException(TranscribeException.Code.NO_MODEL, "服务未提供可用模型（/v1/models 为空）")
        }
        val result = http.post(chatUrl(config.baseUrl), emptyMap(), "application/json",
            buildChatRequest(wavBytes, model))
        if (result.statusCode !in 200..299) {
            val detail = result.errorMessage ?: String(result.body, Charsets.UTF_8).take(300)
            throw TranscribeException(TranscribeException.Code.HTTP_STATUS, "HTTP ${result.statusCode}: $detail",
                result.statusCode)
        }
        return parseChatResponse(result.body)
    }

    /** OpenAI 兼容 chat/completions 请求体（确定性字段序不保证，断言按 JSON 内容比对）。 */
    fun buildChatRequest(wavBytes: ByteArray, model: String): ByteArray {
        val audio = JSONArray()
            .put(JSONObject().put("type", "text").put("text", config.prompt))
            .put(JSONObject().put("type", "input_audio").put(
                "input_audio",
                JSONObject().put("data", java.util.Base64.getEncoder().encodeToString(wavBytes))
                    .put("format", "wav")))
        return JSONObject()
            .put("model", model)
            .put("stream", false)
            .put("messages", JSONArray().put(
                JSONObject().put("role", "user").put("content", audio)))
            .toString()
            .toByteArray(Charsets.UTF_8)
    }

    /** 解析 chat/completions 响应：choices[0].message.content（字符串或文本段数组）。 */
    fun parseChatResponse(body: ByteArray): String {
        val text = String(body, Charsets.UTF_8).trim()
        if (text.isEmpty()) throw TranscribeException(TranscribeException.Code.EMPTY_RESPONSE, "空响应")
        val obj = JSONObject(text)
        val err = obj.optJSONObject("error")
        if (err != null) {
            val detail = err.optString("message", text.take(200))
            throw TranscribeException(TranscribeException.Code.SERVICE_ERROR, "服务报错：$detail", detail)
        }
        val choices = obj.optJSONArray("choices")
            ?: throw TranscribeException(TranscribeException.Code.BAD_RESPONSE,
                "响应缺少 choices（非 OpenAI 兼容格式）", "choices")
        val message = choices.optJSONObject(0)?.optJSONObject("message")
            ?: throw TranscribeException(TranscribeException.Code.BAD_RESPONSE,
                "响应缺少 choices[0].message", "choices[0].message")
        val content = message.opt("content") ?: return ""
        if (content is String) return content.trim()
        if (content is JSONArray) {
            // 多模态分段内容：拼接全部 text 段
            val sb = StringBuilder()
            for (i in 0 until content.length()) {
                val part = content.optJSONObject(i) ?: continue
                if (part.optString("type") == "text") sb.append(part.optString("text"))
            }
            return sb.toString().trim()
        }
        return content.toString().trim()
    }

    companion object {
        /** 服务根地址规范化：去尾部斜杠。 */
        fun normalizeBase(baseUrl: String): String = baseUrl.trim().trimEnd('/')

        /** chat/completions 端点地址。 */
        fun chatUrl(baseUrl: String): String = "${normalizeBase(baseUrl)}/v1/chat/completions"

        /** 模型列表端点地址。 */
        fun modelsUrl(baseUrl: String): String = "${normalizeBase(baseUrl)}/v1/models"

        /**
         * 探测 /v1/models 列出可用模型（设置页「检测」按钮与模型名为空时的兜底共用）。
         * 任何失败（连接不上/非 JSON/无 id 字段）都抛 TranscribeException，由调用方决定展示。
         */
        fun listModels(http: HttpPoster, baseUrl: String): List<String> {
            val result = http.get(modelsUrl(baseUrl), emptyMap())
            if (result.statusCode !in 200..299) {
                val detail = result.errorMessage ?: String(result.body, Charsets.UTF_8).take(200)
                throw TranscribeException(TranscribeException.Code.HTTP_STATUS, "HTTP ${result.statusCode}: $detail",
                    result.statusCode)
            }
            return parseModelsResponse(result.body)
        }

        /** 解析 /v1/models 响应：{"data":[{"id":...}]}，也兼容裸数组 [...]。 */
        fun parseModelsResponse(body: ByteArray): List<String> {
            val text = String(body, Charsets.UTF_8).trim()
            if (text.isEmpty()) throw TranscribeException(TranscribeException.Code.EMPTY_RESPONSE, "空响应")
            val arr = when {
                text.startsWith("[") -> JSONArray(text)
                else -> JSONObject(text).optJSONArray("data")
                    ?: throw TranscribeException(TranscribeException.Code.BAD_RESPONSE,
                        "响应缺少 data（非 OpenAI 兼容 /v1/models 格式）", "data")
            }
            val models = mutableListOf<String>()
            for (i in 0 until arr.length()) {
                val id = when (val item = arr.opt(i)) {
                    is JSONObject -> item.optString("id")
                    is String -> item
                    else -> null
                } ?: continue
                if (id.isNotBlank()) models.add(id)
            }
            return models
        }
    }
}

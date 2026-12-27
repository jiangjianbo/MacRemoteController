package com.macscreen.core.voice

/**
 * 语音模式（T53，T59 扩为四选一）：
 *  - BUILTIN     内置语音识别：系统 SpeechRecognizer 路径（T52 适配器），可指定引擎；
 *  - LOCAL_MODEL 本地识别模型：同一引擎但强制离线优先 + 可指定本地模型语言；
 *  - CLOUD       云端转写（录音 → WAV → OpenAI 兼容接口）；
 *  - LOCAL_LLM   本地大模型 API 转写（T59：录音 → WAV → 本机 OpenAI 兼容端点
 *                chat/completions input_audio，如 Google AI Edge Gallery Edge Server
 *                / Ollama 等，地址与模型可配置并支持探测，不硬编码厂商）。
 */
enum class VoiceMode(val storageValue: String) {
    BUILTIN("builtin"),
    LOCAL_MODEL("localmodel"),
    CLOUD("cloud"),
    LOCAL_LLM("localllm");

    companion object {
        /**
         * 由存储值解析；无法识别的值回退 BUILTIN。
         * 历史遗留 "local"（T52 及之前的「本地识别」）与本模式同为系统 SpeechRecognizer
         * 路径，统一映射到 BUILTIN，保证老用户升级后行为不变。
         */
        fun fromStored(value: String?): VoiceMode = when (value) {
            CLOUD.storageValue -> CLOUD
            LOCAL_MODEL.storageValue -> LOCAL_MODEL
            LOCAL_LLM.storageValue -> LOCAL_LLM
            else -> BUILTIN // "builtin"、遗留 "local"、空值/异常值
        }
    }
}

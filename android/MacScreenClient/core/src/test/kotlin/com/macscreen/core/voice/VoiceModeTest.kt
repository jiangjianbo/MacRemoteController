package com.macscreen.core.voice

import kotlin.test.*

class VoiceModeTest {

    @Test
    fun storedValuesRoundTrip() {
        for (mode in VoiceMode.entries) {
            assertEquals(mode, VoiceMode.fromStored(mode.storageValue))
        }
    }

    @Test
    fun legacyLocalMapsToBuiltin() {
        // T52 及之前存储的「本地识别」值：升级后必须保持同一识别路径
        assertEquals(VoiceMode.BUILTIN, VoiceMode.fromStored("local"))
    }

    @Test
    fun unknownOrNullFallsBackToBuiltin() {
        assertEquals(VoiceMode.BUILTIN, VoiceMode.fromStored(null))
        assertEquals(VoiceMode.BUILTIN, VoiceMode.fromStored(""))
        assertEquals(VoiceMode.BUILTIN, VoiceMode.fromStored("whatever"))
    }

    @Test
    fun explicitValuesParse() {
        assertEquals(VoiceMode.CLOUD, VoiceMode.fromStored("cloud"))
        assertEquals(VoiceMode.LOCAL_MODEL, VoiceMode.fromStored("localmodel"))
        // T59：本地大模型 API 模式
        assertEquals(VoiceMode.LOCAL_LLM, VoiceMode.fromStored("localllm"))
    }
}

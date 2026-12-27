package com.macscreen.client

import android.app.Activity
import com.macscreen.core.voice.VoiceAdapterKind
import com.macscreen.core.voice.VoiceRecognizer

/**
 * 本地语音适配器工厂（T52）：按启动时选定的适配器种类实例化对应实现。
 * 种类选择（ROM 画像 → 种类）在 core 的 VoiceAdapterSelector，纯逻辑可单测；
 * 这里只负责把 Android 依赖的实现类接到种类上，并透传 T53 的运行配置
 * （语音模式/引擎/本地模型）。
 */
object VoiceRecognizerFactory {
    fun create(
        activity: Activity,
        kind: VoiceAdapterKind,
        config: SpeechRecognitionConfig = SpeechRecognitionConfig(),
    ): VoiceRecognizer = when (kind) {
        VoiceAdapterKind.XIAOMI -> XiaomiVoiceRecognizer(activity, config)
        VoiceAdapterKind.GENERIC -> SystemVoiceRecognizer(activity, config)
    }
}

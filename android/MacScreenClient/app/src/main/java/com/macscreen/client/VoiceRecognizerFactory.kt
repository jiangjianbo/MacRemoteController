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
    /**
     * XIAOMI：T60 起优先走界面式识别（引擎 Activity 在前台才能过 HyperOS 的麦克风检查），
     * 引擎没有界面入口时回退服务式；GENERIC：标准 SpeechRecognizer 路径。
     */
    ): VoiceRecognizer = when (kind) {
        VoiceAdapterKind.XIAOMI ->
            ActivityVoiceRecognizer.tryCreate(activity, config) ?: XiaomiVoiceRecognizer(activity, config)
        VoiceAdapterKind.GENERIC -> SystemVoiceRecognizer(activity, config)
    }
}

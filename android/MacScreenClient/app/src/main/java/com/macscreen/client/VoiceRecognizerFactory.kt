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
        /** false = 跳过流式（T65 配置页语音测试保持引擎弹窗链路，短测试体验不变） */
        allowStreaming: Boolean = true,
    /**
     * XIAOMI：T65 起优先走流式（应用喂音、无引擎弹窗、无 5 秒硬限，长语音），
     * 引擎不支持喂音/拒绝会话时适配器内部自动回退界面式；引擎没有界面入口再回
     * 服务式。GENERIC：标准 SpeechRecognizer 路径。
     */
    ): VoiceRecognizer = when (kind) {
        VoiceAdapterKind.XIAOMI -> {
            if (allowStreaming) {
                StreamingVoiceRecognizer.tryCreate(activity, config)?.also { streaming ->
                    streaming.fallbackFactory = {
                        ActivityVoiceRecognizer.tryCreate(activity, config)
                            ?: XiaomiVoiceRecognizer(activity, config)
                    }
                } ?: (ActivityVoiceRecognizer.tryCreate(activity, config)
                    ?: XiaomiVoiceRecognizer(activity, config))
            } else {
                ActivityVoiceRecognizer.tryCreate(activity, config)
                    ?: XiaomiVoiceRecognizer(activity, config)
            }
        }
        VoiceAdapterKind.GENERIC -> SystemVoiceRecognizer(activity, config)
    }
}

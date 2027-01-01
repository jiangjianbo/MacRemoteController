package com.macscreen.client

import android.app.Activity
import com.macscreen.core.voice.VoiceAdapterKind
import com.macscreen.core.voice.VoiceRecognizer

/**
 * 本地语音适配器工厂（T52）：按启动时选定的适配器种类实例化对应实现。
 * 种类选择（ROM 画像 → 种类）在 core 的 VoiceAdapterSelector，纯逻辑可单测；
 * 这里只负责把 Android 依赖的实现类接到种类上，并透传 T53 的运行配置
 * （语音模式/引擎/本地模型）。
 *
 * T88 引擎不串线：XIAOMI 适配器按「设置指定引擎 > 小米系引擎（MiBrain）」确定
 * 本次会话的唯一引擎 pkg，流式 → 界面式 → 服务式整条回退链都只在该引擎内回退
 * （各适配器均按 config.enginePkg / pkg 解析），显式选 Google 引擎就不会落回
 * MiBrain 弹窗，反之亦然。
 */
object VoiceRecognizerFactory {
    fun create(
        activity: Activity,
        kind: VoiceAdapterKind,
        config: SpeechRecognitionConfig = SpeechRecognitionConfig(),
        /** false = 跳过流式（T65 配置页语音测试保持引擎弹窗链路，短测试体验不变） */
        allowStreaming: Boolean = true,
    ): VoiceRecognizer = when (kind) {
        VoiceAdapterKind.XIAOMI -> {
            // 本次会话唯一引擎：显式指定 > 小米系引擎（MiBrain）
            val pkg = config.enginePkg.ifBlank { XiaomiVoiceRecognizer.preferredEnginePkg(activity) }
            engineScopedChain(activity, config, allowStreaming, pkg)
                // 一个引擎都解析不出来（识别服务全被禁用等）：保持 T52 的默认创建兜底
                ?: XiaomiVoiceRecognizer(activity, config)
        }
        VoiceAdapterKind.GENERIC -> SystemVoiceRecognizer(activity, config)
    }

    /**
     * T88：按引擎 pkg 构建不跨引擎的回退链。
     *  - 首选流式（T65：应用喂音，无弹窗；MiBrain 拒喂音时自动回退，Google 引擎
     *    装有离线包时经 EXTRA_PREFER_OFFLINE 走本机连续识别，无 5 秒限制）；
     *  - 回退界面式（引擎自带识别界面，MiBrain 5 秒硬限 / Google 为云端语音搜索）；
     *  - 链尾服务式引擎锁定绑定（[EngineBoundRecognizer]），失败即提示不换引擎。
     */
    private fun engineScopedChain(
        activity: Activity,
        config: SpeechRecognitionConfig,
        allowStreaming: Boolean,
        pkg: String?,
    ): VoiceRecognizer? {
        if (pkg.isNullOrBlank()) return null
        // 与 Streaming/Activity 适配器内部解析保持一致：显式指定优先，否则用 pkg
        val scopedConfig = if (config.enginePkg.isBlank()) config.copy(enginePkg = pkg) else config
        val tail = EngineBoundRecognizer.tryCreate(activity, scopedConfig, pkg)
        return if (allowStreaming) {
            StreamingVoiceRecognizer.tryCreate(activity, scopedConfig)?.also { streaming ->
                streaming.fallbackFactory = {
                    ActivityVoiceRecognizer.tryCreate(activity, scopedConfig) ?: tail
                }
            } ?: (ActivityVoiceRecognizer.tryCreate(activity, scopedConfig) ?: tail)
        } else {
            ActivityVoiceRecognizer.tryCreate(activity, scopedConfig) ?: tail
        }
    }
}

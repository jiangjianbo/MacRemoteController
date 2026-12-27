package com.macscreen.client

import com.macscreen.core.voice.SpeechLanguage
import com.macscreen.core.voice.VoiceMode
import java.util.Locale

/**
 * 本地语音识别运行配置（T53）：由设置页的「语音模式 + 引擎 + 模型」选择生成，
 * 传给适配器覆盖其默认行为；各字段空/缺省时走适配器默认（保持 T52 行为）。
 */
data class SpeechRecognitionConfig(
    /** 指定识别引擎（RecognitionService 提供者包名）；"" = 系统默认引擎。 */
    val enginePkg: String = "",
    /** 识别语言（BCP47）；"" = 适配器默认（小米 zh-CN / 通用跟随系统）。 */
    val languageTag: String = "",
    /** 离线优先（本地识别模型模式固定 true）；null = 适配器默认。 */
    val preferOffline: Boolean? = null,
) {
    companion object {
        /**
         * 按语音模式生成配置（云端模式不经过此路径）。
         * T62：内置识别的识别语言跟随当前界面语言（[uiLocale]，跟随系统时即系统语言）；
         * [unifyChineseToZhCn]=小米适配器时中文变体统一为 zh-CN（MiBrain 对 zh-CN 支持最好）。
         * 本地识别模型模式仍按模型选择的语言（含「跟随系统语言」项），不随界面语言强制覆盖。
         */
        fun forMode(mode: VoiceMode, enginePkg: String, localModelTag: String,
                    uiLocale: Locale = Locale.getDefault(),
                    unifyChineseToZhCn: Boolean = false): SpeechRecognitionConfig =
            if (mode == VoiceMode.LOCAL_MODEL) {
                SpeechRecognitionConfig(enginePkg = enginePkg,
                    languageTag = localModelTag, preferOffline = true)
            } else {
                SpeechRecognitionConfig(enginePkg = enginePkg,
                    languageTag = SpeechLanguage.tagFor(uiLocale,
                        chineseVariant = if (unifyChineseToZhCn) "zh-CN" else null))
            }
    }
}

package com.macscreen.core

import java.util.Locale

/**
 * 应用支持的界面语言（T62）：选项清单与 BCP47 归一化，纯逻辑、JVM 可测。
 * 这里列出的 tag 必须与 app 模块的 res/values 与 values-zh 下的 strings.xml、res/xml/locales_config.xml 一致。
 */
object AppLanguage {

    /** 跟随系统语言（不做覆盖）。 */
    const val FOLLOW_SYSTEM = ""

    /** 支持的语言 tag（不含「跟随系统」）；顺序即设置页下拉顺序。 */
    val SUPPORTED = listOf("zh-CN", "en")

    /**
     * 把任意 BCP47 tag 归一到支持项：中文各变体（zh / zh-Hans / zh-TW…）→ zh-CN
     * （目前只有简体资源），各英语变体 → en；不支持的语言返回 [FOLLOW_SYSTEM]
     * （下拉框显示为「跟随系统」）。
     */
    fun normalize(tag: String?): String {
        val trimmed = tag?.trim().orEmpty()
        if (trimmed.isEmpty()) return FOLLOW_SYSTEM
        return when (Locale.forLanguageTag(trimmed).language) {
            "zh" -> "zh-CN"
            "en" -> "en"
            else -> FOLLOW_SYSTEM
        }
    }
}

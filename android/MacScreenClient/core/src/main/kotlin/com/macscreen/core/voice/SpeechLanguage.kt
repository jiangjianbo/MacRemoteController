package com.macscreen.core.voice

import java.util.Locale

/**
 * 语音识别语言（T62）：由界面当前语言推出识别用的 BCP47 tag。界面「跟随系统」时就是系统语言；
 * 用户在设置里手动指定界面语言时，识别语言随界面一起切换（看到的界面语言 = 识别的语言）。
 * 纯函数，JVM 可测。
 */
object SpeechLanguage {

    /** 无地区码的语言补的默认地区（识别引擎普遍要求「语言-地区」形式）。 */
    private val DEFAULT_REGIONS = mapOf(
        "zh" to "CN", "en" to "US", "ja" to "JP", "ko" to "KR", "de" to "DE", "fr" to "FR",
        "es" to "ES", "it" to "IT", "pt" to "BR", "ru" to "RU", "th" to "TH", "vi" to "VN",
        "id" to "ID", "ms" to "MY", "ar" to "SA", "tr" to "TR", "nl" to "NL", "pl" to "PL",
        "hi" to "IN", "sv" to "SE",
    )

    /** 云端转写的 ISO 639-1 语言码（如 zh / en）；空语言回退 zh（沿用历史行为）。 */
    fun iso(locale: Locale): String = locale.language.ifBlank { "zh" }

    /**
     * 识别语言 tag：带地区的原样返回（丢掉文字系统等修饰）；不带的补默认地区；表里没有的只返回语言码。
     *
     * @param chineseVariant 非空时把所有中文变体（zh-TW / zh-HK…）统一成该 tag——
     *        小米 MiBrain 对 zh-CN 支持最好（沿用历史行为）；其余引擎传 null 保留原地区。
     */
    fun tagFor(locale: Locale, chineseVariant: String? = null): String {
        val lang = locale.language
        if (lang.isBlank()) return chineseVariant ?: "en-US"
        if (lang == "zh" && chineseVariant != null) return chineseVariant
        return when {
            locale.country.isNotBlank() -> "$lang-${locale.country}"
            else -> DEFAULT_REGIONS[lang]?.let { "$lang-$it" } ?: lang
        }
    }
}

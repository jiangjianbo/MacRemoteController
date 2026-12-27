package com.macscreen.core.voice

import java.util.Locale
import kotlin.test.*

/** T62：界面语言 → 识别语言的推导（纯函数）。 */
class SpeechLanguageTest {

    @Test
    fun keepsRegionWhenPresent() {
        assertEquals("zh-CN", SpeechLanguage.tagFor(Locale.forLanguageTag("zh-CN")))
        assertEquals("en-GB", SpeechLanguage.tagFor(Locale.forLanguageTag("en-GB")))
        assertEquals("ja-JP", SpeechLanguage.tagFor(Locale.forLanguageTag("ja-JP")))
    }

    @Test
    fun fillsDefaultRegionWhenMissing() {
        assertEquals("en-US", SpeechLanguage.tagFor(Locale.forLanguageTag("en")))
        assertEquals("zh-CN", SpeechLanguage.tagFor(Locale.forLanguageTag("zh")))
        assertEquals("de-DE", SpeechLanguage.tagFor(Locale.forLanguageTag("de")))
    }

    @Test
    fun unknownLanguageWithoutRegionStaysBare() {
        assertEquals("kn", SpeechLanguage.tagFor(Locale.forLanguageTag("kn")))
    }

    @Test
    fun dropsScriptAndUnifiesChineseVariantForXiaomi() {
        assertEquals("zh-TW", SpeechLanguage.tagFor(Locale.forLanguageTag("zh-Hant-TW")))
        // 小米 MiBrain：所有中文变体统一 zh-CN；非中文不受影响
        assertEquals("zh-CN", SpeechLanguage.tagFor(Locale.forLanguageTag("zh-TW"), chineseVariant = "zh-CN"))
        assertEquals("en-US", SpeechLanguage.tagFor(Locale.forLanguageTag("en"), chineseVariant = "zh-CN"))
    }

    @Test
    fun blankLanguageFallsBack() {
        assertEquals("en-US", SpeechLanguage.tagFor(Locale.forLanguageTag("")))
        assertEquals("zh-CN", SpeechLanguage.tagFor(Locale.forLanguageTag(""), chineseVariant = "zh-CN"))
    }

    @Test
    fun isoIsLanguageOnlyWithChineseFallback() {
        assertEquals("zh", SpeechLanguage.iso(Locale.forLanguageTag("zh-CN")))
        assertEquals("en", SpeechLanguage.iso(Locale.forLanguageTag("en-GB")))
        assertEquals("zh", SpeechLanguage.iso(Locale.forLanguageTag("")))
    }
}

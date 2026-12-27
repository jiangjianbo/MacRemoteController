package com.macscreen.core

import kotlin.test.*

/** T62：界面语言选项与 BCP47 归一化（纯逻辑）。 */
class AppLanguageTest {

    @Test
    fun supportedListMatchesResources() {
        // 与 res/xml/locales_config.xml、values*/strings.xml 的语言项一一对应
        assertEquals(listOf("zh-CN", "en"), AppLanguage.SUPPORTED)
        assertEquals("", AppLanguage.FOLLOW_SYSTEM)
    }

    @Test
    fun normalizesChineseVariantsToSimplified() {
        assertEquals("zh-CN", AppLanguage.normalize("zh"))
        assertEquals("zh-CN", AppLanguage.normalize("zh-CN"))
        assertEquals("zh-CN", AppLanguage.normalize("zh-Hans-CN"))
        assertEquals("zh-CN", AppLanguage.normalize("zh-TW"))
        assertEquals("zh-CN", AppLanguage.normalize(" zh-HK "))
    }

    @Test
    fun normalizesEnglishVariants() {
        assertEquals("en", AppLanguage.normalize("en"))
        assertEquals("en", AppLanguage.normalize("en-US"))
        assertEquals("en", AppLanguage.normalize("en-GB"))
    }

    @Test
    fun unsupportedOrEmptyMeansFollowSystem() {
        assertEquals("", AppLanguage.normalize(null))
        assertEquals("", AppLanguage.normalize(""))
        assertEquals("", AppLanguage.normalize("ja-JP"))
        assertEquals("", AppLanguage.normalize("fr"))
    }
}

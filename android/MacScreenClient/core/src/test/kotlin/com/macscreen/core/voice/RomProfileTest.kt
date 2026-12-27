package com.macscreen.core.voice

import kotlin.test.*

class RomProfileTest {

    @Test
    fun hyperOsXiaomiDetected() {
        val p = RomDetector.detect("Xiaomi", "Xiaomi", "23127PN0CC", "15", 35,
            mapOf("ro.mi.os.version.name" to "2.0.1.0.WCOCNXM"))
        assertEquals("HyperOS", p.romName)
        assertEquals("2.0.1.0.WCOCNXM", p.romVersion)
        assertTrue(p.isXiaomi)
        assertEquals(VoiceAdapterKind.XIAOMI, VoiceAdapterSelector.select(p))
        assertEquals("Android 15 · HyperOS 2.0.1.0.WCOCNXM", p.osDisplay())
    }

    @Test
    fun miuiRedmiDetected() {
        val p = RomDetector.detect("Xiaomi", "redmi", "23013RK75C", "13", 33,
            mapOf("ro.miui.ui.version.name" to "V14.0.4"))
        assertEquals("MIUI", p.romName)
        assertEquals("V14.0.4", p.romVersion)
        assertTrue(p.isXiaomi)
        assertEquals(VoiceAdapterKind.XIAOMI, VoiceAdapterSelector.select(p))
        assertEquals("Android 13 · MIUI V14.0.4", p.osDisplay())
    }

    @Test
    fun pocoBrandIsXiaomiEvenWithoutProps() {
        val p = RomDetector.detect("Xiaomi", "POCO", "2304DPN6CG", "14", 34, emptyMap())
        assertNull(p.romName)
        assertTrue(p.isXiaomi)
        assertEquals(VoiceAdapterKind.XIAOMI, VoiceAdapterSelector.select(p))
    }

    @Test
    fun romPropsAloneMakeXiaomi() {
        // 厂商字段异常（空/第三方刷机改写）时，检出小米 ROM 属性仍应判定为小米
        val p = RomDetector.detect("", "unknown", "misc", "13", 33,
            mapOf("ro.miui.ui.version.name" to "V13.0.9"))
        assertTrue(p.isXiaomi)
        assertEquals(VoiceAdapterKind.XIAOMI, VoiceAdapterSelector.select(p))
    }

    @Test
    fun hyperOsWinsWhenMiuiPropLeftover() {
        // HyperOS 机型常残留 MIUI 属性：并存时 ro.mi.os.* 优先
        val p = RomDetector.detect("Xiaomi", "Xiaomi", "14", "15", 35, mapOf(
            "ro.mi.os.version.name" to "2.0.1.0",
            "ro.miui.ui.version.name" to "V14.0.4"))
        assertEquals("HyperOS", p.romName)
        assertEquals("2.0.1.0", p.romVersion)
    }

    @Test
    fun blankPropValuesIgnored() {
        val p = RomDetector.detect("Xiaomi", "Xiaomi", "14", "15", 35, mapOf(
            "ro.mi.os.version.name" to "  ",
            "ro.miui.ui.version.name" to ""))
        assertNull(p.romName)
        assertTrue(p.isXiaomi) // 仅凭品牌
    }

    @Test
    fun nonXiaomiGoesGeneric() {
        val p = RomDetector.detect("samsung", "samsung", "SM-S9210", "14", 34, emptyMap())
        assertFalse(p.isXiaomi)
        assertNull(p.romName)
        assertEquals(VoiceAdapterKind.GENERIC, VoiceAdapterSelector.select(p))
        assertEquals("标准通用", VoiceAdapterKind.GENERIC.label())
        assertEquals("小米专用", VoiceAdapterKind.XIAOMI.label())
    }

    @Test
    fun brandMatchIsCaseInsensitive() {
        for (brand in listOf("xiaomi", "REDMI", "Poco")) {
            val p = RomDetector.detect("other", brand, "m", "13", 33, emptyMap())
            assertTrue(p.isXiaomi, "brand=$brand 应判为小米系")
        }
    }

    @Test
    fun nullInputsAreTolerated() {
        val p = RomDetector.detect(null, null, null, null, 0, emptyMap())
        assertEquals("", p.manufacturer)
        assertFalse(p.isXiaomi)
        assertEquals(VoiceAdapterKind.GENERIC, VoiceAdapterSelector.select(p))
        assertEquals("Android ", p.osDisplay()) // 异常环境兜底：不崩溃即可
    }

    @Test
    fun osDisplayWithoutRomIsPlainAndroid() {
        val p = RomDetector.detect("Google", "google", "Pixel 8", "14", 34, emptyMap())
        assertEquals("Android 14", p.osDisplay())
    }

    @Test
    fun summaryCarriesModelAndApi() {
        val p = RomDetector.detect("Xiaomi", "Xiaomi", "23127PN0CC", "15", 35,
            mapOf("ro.mi.os.version.name" to "2.0.1.0"))
        assertEquals("Xiaomi 23127PN0CC · Android 15 · HyperOS 2.0.1.0 (API 35)", p.summary())
    }

    @Test
    fun marketNamePreferredOverInternalModel() {
        // T54：红米 K80 场景——Build.MODEL 是内部代号，营销名经 marketname 属性注入；
        // 厂商名即 "Redmi"，summary 与营销名去重（不出现「Redmi Redmi K80」）
        val p = RomDetector.detect("Redmi", "Redmi", "24129RK7CC", "15", 35, mapOf(
            "ro.mi.os.version.name" to "2.0.2.0",
            "ro.product.marketname" to "Redmi K80"))
        assertEquals("Redmi K80", p.displayModel)
        assertEquals("Redmi K80 · Android 15 · HyperOS 2.0.2.0 (API 35)", p.summary())
        assertTrue(p.isXiaomi)
    }

    @Test
    fun marketNameFallbackToModel() {
        val p = RomDetector.detect("Google", "google", "Pixel 8", "14", 34, mapOf(
            "ro.product.marketname" to "  "))
        assertEquals("Pixel 8", p.displayModel)
    }
}

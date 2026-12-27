package com.macscreen.core.voice

/**
 * 手机 ROM 画像（T52）：App 启动时采集的厂商/机型/系统信息，用于选择本地语音适配器，
 * 并作为握手上报 osVersion 的来源。纯数据 + 纯判定，JVM 可测；真实取数在 app 模块的
 * DeviceProfileProbe（Build 公开字段 + SystemProperties 反射）。
 */
data class RomProfile(
    val manufacturer: String,   // Build.MANUFACTURER，如 "Xiaomi"
    val brand: String,          // Build.BRAND，如 "Xiaomi"/"redmi"/"POCO"
    val model: String,          // Build.MODEL，如 "24129RK7CC"（内部代号）
    val androidRelease: String, // Build.VERSION.RELEASE，如 "15"
    val sdkInt: Int,            // Build.VERSION.SDK_INT，如 35
    val romName: String?,       // 定制 ROM 名："HyperOS"/"MIUI"，未识别出为 null
    val romVersion: String?,    // ROM 版本号，如 "2.0.1.0.WCOCNXM"/"V14.0.4"
    val marketName: String? = null, // 厂商营销名（ro.product.marketname，如 "K80"）；T54
) {
    /** 是否小米系：小米/红米/POCO 品牌（不分大小写）或检出小米 ROM 属性。 */
    val isXiaomi: Boolean =
        manufacturer.lowercase() in XIAOMI_BRANDS ||
            brand.lowercase() in XIAOMI_BRANDS ||
            romName != null

    /** 展示用机型名：营销名优先（红米 K80），无则退回内部代号（24129RK7CC）。 */
    val displayModel: String
        get() = marketName?.takeIf { it.isNotBlank() } ?: model

    /** 系统一行描述（握手 osVersion 来源）：定制 ROM 优先展示，无则只报 Android 版本。 */
    fun osDisplay(): String =
        if (romName != null) {
            val rom = if (romVersion.isNullOrBlank()) romName!! else "$romName $romVersion"
            "Android $androidRelease · $rom"
        } else {
            "Android $androidRelease"
        }

    /** 诊断/日志用完整画像：机型 · 系统 (API 级别)；机型已含厂商名时不重复前缀。 */
    fun summary(): String {
        val model = if (displayModel.startsWith(manufacturer, ignoreCase = true)) {
            displayModel
        } else {
            "$manufacturer $displayModel"
        }
        return "$model · ${osDisplay()} (API $sdkInt)"
    }

    companion object {
        /** 小米系品牌集合（含子品牌红米/POCO，判定统一转小写比较）。 */
        val XIAOMI_BRANDS = setOf("xiaomi", "redmi", "poco")
    }
}

/**
 * ROM 检测（纯函数）：厂商/品牌/机型/系统版本 + 注入的系统属性表 → RomProfile。
 * 系统属性表由 app 端读取后传入，core 保持无 Android 依赖。
 *
 * 已知属性键（HyperOS 与 MIUI 机型实测均可能存在，HyperOS 优先——HyperOS 机型上
 * MIUI 键常有残留值，二者并存时以 ro.mi.os.* 为准）：
 *  - ro.mi.os.version.name     HyperOS 版本，如 "2.0.1.0.WCOCNXM"
 *  - ro.miui.ui.version.name   MIUI 版本，如 "V14.0.4"
 *  - ro.product.marketname     厂商营销机型名（T54），如 "Redmi K80"/"K80"
 */
object RomDetector {
    const val PROP_HYPEROS_VERSION = "ro.mi.os.version.name"
    const val PROP_MIUI_VERSION = "ro.miui.ui.version.name"
    const val PROP_MARKET_NAME = "ro.product.marketname"

    fun detect(
        manufacturer: String?, brand: String?, model: String?,
        androidRelease: String?, sdkInt: Int,
        systemProps: Map<String, String>,
    ): RomProfile {
        val hyperOs = systemProps[PROP_HYPEROS_VERSION]?.trim()?.takeIf { it.isNotEmpty() }
        val miui = systemProps[PROP_MIUI_VERSION]?.trim()?.takeIf { it.isNotEmpty() }
        val (romName, romVersion) = when {
            hyperOs != null -> "HyperOS" to hyperOs
            miui != null -> "MIUI" to miui
            else -> null to null
        }
        return RomProfile(
            manufacturer = manufacturer?.trim().orEmpty(),
            brand = brand?.trim().orEmpty(),
            model = model?.trim().orEmpty(),
            androidRelease = androidRelease?.trim().orEmpty(),
            sdkInt = sdkInt,
            romName = romName,
            romVersion = romVersion,
            marketName = systemProps[PROP_MARKET_NAME]?.trim()?.takeIf { it.isNotEmpty() },
        )
    }
}

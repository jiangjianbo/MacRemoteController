package com.macscreen.client

import android.os.Build
import com.macscreen.core.voice.RomDetector
import com.macscreen.core.voice.RomProfile

/**
 * ROM 画像采集（T52）：Build 公开字段 + SystemProperties 反射读 ROM 版本属性。
 * SystemProperties 为隐藏 API，反射受限/ROM 裁剪时按无属性处理，仅损失 ROM 名精度，
 * 不影响适配器选择的品牌判定路径。
 */
object DeviceProfileProbe {

    /** 采集当前设备的完整 ROM 画像（App 启动时调用一次）。 */
    fun profile(): RomProfile = RomDetector.detect(
        manufacturer = Build.MANUFACTURER,
        brand = Build.BRAND,
        model = Build.MODEL,
        androidRelease = Build.VERSION.RELEASE,
        sdkInt = Build.VERSION.SDK_INT,
        systemProps = systemProps(
            RomDetector.PROP_HYPEROS_VERSION,
            RomDetector.PROP_MIUI_VERSION,
            RomDetector.PROP_MARKET_NAME,
        ),
    )

    /** 反射读取若干系统属性；读不到的键不出现在结果表里。 */
    fun systemProps(vararg keys: String): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        val get = runCatching {
            Class.forName("android.os.SystemProperties").getMethod("get", String::class.java)
        }.getOrNull() ?: return result
        for (key in keys) {
            runCatching { get.invoke(null, key) as? String }
                .getOrNull()?.trim()?.takeIf { it.isNotEmpty() }?.let { result[key] = it }
        }
        return result
    }
}

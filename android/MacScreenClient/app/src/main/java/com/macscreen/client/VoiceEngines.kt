package com.macscreen.client

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.speech.RecognitionService
import android.speech.RecognizerIntent

/**
 * 语音识别服务发现（T53）：本机 RecognitionService 提供者清单、组件解析与权限跳转。
 * 依赖 Manifest 的 <queries> 声明（T52 已加），否则 API 30+ 发现不了提供者。
 */
object VoiceEngines {

    /** 一个可选的识别引擎（系统内注册的 RecognitionService 提供者）。 */
    data class Engine(
        val label: String,      // 厂商本地化名（如「小爱语音」「Google 语音识别」）
        val pkg: String,
        val enabled: Boolean,   // 是否未被冻结/停用
        val isDefault: Boolean, // 是否系统默认（voice_recognition_service 登记者）
    )

    /** 系统登记的默认识别服务包名（voice_recognition_service）；未设置返回 null。 */
    fun defaultPkg(context: Context): String? =
        runCatching {
            Settings.Secure.getString(context.contentResolver, "voice_recognition_service")
        }.getOrNull()?.substringBefore('/')?.takeIf { it.isNotBlank() }

    /** 本机全部识别引擎（去重，按发现顺序）。 */
    fun list(context: Context): List<Engine> {
        val pm = context.packageManager
        val def = defaultPkg(context)
        val providers = runCatching {
            pm.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
        }.getOrNull().orEmpty()
        val seen = LinkedHashMap<String, Engine>()
        for (ri in providers) {
            val pkg = ri.serviceInfo?.packageName ?: continue
            if (seen.containsKey(pkg)) continue
            val label = runCatching { ri.loadLabel(pm).toString() }.getOrDefault(pkg)
            val enabled = runCatching { pm.getApplicationInfo(pkg, 0).enabled }.getOrDefault(false)
            seen[pkg] = Engine(label, pkg, enabled, isDefault = pkg == def)
        }
        val engines = seen.values.toList()
        AppLog.i("VoiceEngines", "扫描识别服务：${engines.size} 个｜" +
            engines.joinToString("；") { "${it.pkg}(${it.label}${if (it.isDefault) ",系统默认" else ""}${if (!it.enabled) ",禁用" else ""})" })
        return engines
    }

    /** 解析指定包名的识别服务组件（设置里选定引擎后按组件绑定，不经系统默认判定）。 */
    fun resolve(context: Context, pkg: String): ComponentName? {
        if (pkg.isBlank()) return null
        val ri = runCatching {
            context.packageManager.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
        }.getOrNull().orEmpty().firstOrNull { it.serviceInfo?.packageName == pkg } ?: return null
        val name = ri.serviceInfo?.name ?: return null
        return ComponentName(pkg, name)
    }

    /**
     * 解析指定包名下处理 RECOGNIZE_SPEECH 的界面组件（T60 界面式识别入口，
     * 如 MiBrain 的 .asr.AsrActivity）；包名为空 / 未注册 / 组件不可用返回 null。
     * 依赖 Manifest <queries> 声明 android.speech.action.RECOGNIZE_SPEECH。
     */
    fun resolveActivity(context: Context, pkg: String): ComponentName? {
        if (pkg.isBlank()) return null
        val list = runCatching {
            context.packageManager.queryIntentActivities(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH), 0)
        }.getOrNull().orEmpty()
        val ri = list.firstOrNull {
            val info = it.activityInfo
            info != null && info.packageName == pkg && info.enabled && info.exported
        } ?: return null
        val name = ri.activityInfo?.name ?: return null
        return ComponentName(pkg, name)
    }

    /** 当前生效引擎的显示名：设置指定 > 系统默认 > 第一个可用引擎；都无返回 null。 */
    fun effectiveLabel(context: Context, chosenPkg: String): String? {
        val engines = list(context)
        val pkg = chosenPkg.takeIf { it.isNotBlank() }
            ?: defaultPkg(context)
            ?: engines.firstOrNull { it.enabled }?.pkg
            ?: return null
        return engines.firstOrNull { it.pkg == pkg }?.label
            ?: runCatching {
                val pm = context.packageManager
                pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
            }.getOrNull()
            ?: pkg
    }

    /** 跳转本应用的系统应用详情页（麦克风等运行时权限的开关所在）。 */
    fun appPermissionSettings(context: Context, pkg: String = context.packageName): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", pkg, null))
}

package com.macscreen.client

import android.app.LocaleManager
import android.app.UiModeManager
import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import com.macscreen.core.AppLanguage
import java.util.Locale

/**
 * 界面语言与深色模式的「跟随系统 / 手动指定」（T62）。
 *
 * 语言：默认跟随系统语言——系统切语言时 Activity 自动重建，界面同步切换。用户手动指定后：
 *  - API 33+：交给系统 [LocaleManager.setApplicationLocales]（系统持久化、自动重建页面、
 *    与「系统设置 → 应用语言」互通），本类只读不存；
 *  - API 26~32：存 SharedPreferences，在 attachBaseContext 用 createConfigurationContext 覆盖
 *    locale；栈里未重建的页面回到前台时按 [signature] 的变化自行重建（见 [BaseActivity]）。
 * 深色模式：默认跟随系统；手动指定后全版本经 attachBaseContext 覆盖 uiMode（走
 * values/values-night 主题资源限定符），API 31+ 同时同步系统 per-app 状态清除残留
 * （部分厂商 ROM 不响应系统设置，渲染统一由本应用控制）；跟随系统时系统亮暗切换由
 * Activity 重建自然生效。
 *
 * 语音识别语言随界面语言走，取 [effective]（见 SpeechLanguage）。
 */
object AppLocale {

    /** 与 UiModeManager.MODE_NIGHT_* 取值一致：跟随系统 / 浅色 / 深色。 */
    const val NIGHT_AUTO = 0
    const val NIGHT_NO = 1
    const val NIGHT_YES = 2

    /** 仅 API<33 使用的语言偏好键（API 33+ 真值在系统 LocaleManager）。 */
    private const val KEY_LANGUAGE = "uiLanguage"
    private const val KEY_NIGHT = "nightMode"

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences("macscreen", Context.MODE_PRIVATE)

    /** 当前界面语言：[AppLanguage.FOLLOW_SYSTEM] = 跟随系统；否则为支持项之一（zh-CN / en）。 */
    fun currentLanguage(context: Context): String {
        if (Build.VERSION.SDK_INT < 33) {
            return AppLanguage.normalize(prefs(context).getString(KEY_LANGUAGE, null))
        }
        val manager = context.getSystemService(LocaleManager::class.java) ?: return AppLanguage.FOLLOW_SYSTEM
        val fromSystem = AppLanguage.normalize(manager.applicationLocales.get(0)?.toLanguageTag())
        if (fromSystem.isNotEmpty()) return fromSystem
        // 从低版本系统升级上来：手动语言还留在 SharedPreferences 里 → 移交给系统保管
        val legacy = AppLanguage.normalize(prefs(context).getString(KEY_LANGUAGE, null))
        if (legacy.isNotEmpty()) {
            manager.applicationLocales = LocaleList.forLanguageTags(legacy)
            prefs(context).edit().remove(KEY_LANGUAGE).apply()
        }
        return legacy
    }

    /** 设置项下拉用：(语言 tag, 显示名)，第一项固定是「跟随系统」。 */
    fun languageOptions(context: Context): List<Pair<String, String>> =
        listOf(AppLanguage.FOLLOW_SYSTEM to context.getString(R.string.follow_system),
               "zh-CN" to context.getString(R.string.lang_zh_cn),
               "en" to context.getString(R.string.lang_en))

    /**
     * 切换界面语言；[AppLanguage.FOLLOW_SYSTEM] = 恢复跟随系统。
     * API 33+ 由系统应用并重建页面；更低版本调用方需 recreate 当前页，其余页面回到前台时自动重建。
     */
    fun setLanguage(context: Context, tag: String) {
        val normalized = AppLanguage.normalize(tag)
        if (Build.VERSION.SDK_INT >= 33) {
            context.getSystemService(LocaleManager::class.java)?.applicationLocales =
                if (normalized.isEmpty()) LocaleList.getEmptyLocaleList()
                else LocaleList.forLanguageTags(normalized)
            return
        }
        prefs(context).edit().putString(KEY_LANGUAGE, normalized).apply()
    }

    /** 当前深色模式：[NIGHT_AUTO] 跟随系统 / [NIGHT_NO] 浅色 / [NIGHT_YES] 深色。 */
    fun currentNight(context: Context): Int =
        prefs(context).getInt(KEY_NIGHT, NIGHT_AUTO).coerceIn(NIGHT_AUTO, NIGHT_YES)

    /** 设置项下拉用：(模式, 显示名)，第一项固定是「跟随系统」。 */
    fun nightOptions(context: Context): List<Pair<Int, String>> =
        listOf(NIGHT_AUTO to context.getString(R.string.follow_system),
               NIGHT_NO to context.getString(R.string.night_light),
               NIGHT_YES to context.getString(R.string.night_dark))

    /**
     * 切换深色模式。实际渲染由 [wrap] 按 prefs 覆盖（见其注释），调用方需 recreate 当前页，
     * 其余页面回到前台时自动重建；API 31+ 仍同步系统 per-app 状态——清除之前经
     * setApplicationNightMode 留下的系统侧残留（部分 ROM 侧不生效，但值会持久化）。
     */
    fun setNight(context: Context, mode: Int) {
        val normalized = mode.coerceIn(NIGHT_AUTO, NIGHT_YES)
        prefs(context).edit().putInt(KEY_NIGHT, normalized).apply()
        if (Build.VERSION.SDK_INT >= 31) {
            context.getSystemService(UiModeManager::class.java)?.setApplicationNightMode(normalized)
        }
    }

    /**
     * attachBaseContext 用：按手动偏好覆盖 base 的语言 / 深色模式，返回可直接使用的 Context。
     * 语言：API 33+ 由系统接管，此处只处理更低版本；深色模式：全版本都由本应用覆盖——
     * UiModeManager.setApplicationNightMode 在部分厂商 ROM（HyperOS 等）上不生效也不重建页面，
     * 统一以 prefs + uiMode 资源限定符（values/values-night 主题）控制，行为跨 ROM 一致；
     * 「跟随系统」时不覆盖，系统亮暗切换由 Activity 重建自然生效。
     */
    fun wrap(base: Context): Context {
        val language = if (Build.VERSION.SDK_INT < 33) languageOverride(base) else null
        val night = currentNight(base).takeIf { it != NIGHT_AUTO }
        if (language == null && night == null) return base
        val config = Configuration(base.resources.configuration)
        if (language != null) config.setLocale(language)
        if (night != null) {
            // UiModeManager 的值制(0/1/2)与 Configuration 的夜间位(0x10/0x20)不同，需映射
            val mask = if (night == NIGHT_YES) Configuration.UI_MODE_NIGHT_YES
                       else Configuration.UI_MODE_NIGHT_NO
            config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or mask
        }
        return base.createConfigurationContext(config)
    }

    /** 与当前系统配置不同的语言覆盖；跟随系统或已与系统一致时返回 null。 */
    private fun languageOverride(base: Context): Locale? {
        val tag = currentLanguage(base)
        if (tag.isEmpty()) return null
        val locale = Locale.forLanguageTag(tag)
        // 系统语言本就命中该语言（如系统 zh-CN、手动 zh-CN）时无需覆盖
        val system = Resources.getSystem().configuration.locales
        return if (system.get(0)?.let { AppLanguage.normalize(it.toLanguageTag()) } == tag) null else locale
    }

    /**
     * 界面当前「应该」呈现的语言与深色模式签名（含跟随系统时的系统值）。
     * 页面在 onCreate 记录、onResume 比对：手动切换后栈里未重建的页面据此发现变化并重建。
     */
    fun signature(context: Context): String {
        val system = Resources.getSystem().configuration
        val systemLocale = system.locales.get(0)?.toLanguageTag() ?: ""
        val systemNight = system.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return "${currentLanguage(context)}|${currentNight(context)}|$systemLocale|$systemNight"
    }

    /** 界面实际生效的语言（跟随系统时即系统语言；手动指定时为指定语言）。 */
    fun effective(context: Context): Locale =
        context.resources.configuration.locales.get(0) ?: Locale.getDefault()
}

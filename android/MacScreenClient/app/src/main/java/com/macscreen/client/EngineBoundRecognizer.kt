package com.macscreen.client

import android.app.Activity
import android.speech.SpeechRecognizer

/**
 * 引擎锁定的服务式识别器（T88）：只绑定指定包名的 RecognitionService 组件，绑定失败
 * 即失败（toast 提示），绝不回退到系统默认或其它引擎——保证「显式选定的引擎」在整条
 * 回退链（流式 → 界面式 → 服务式）内自洽，小米 MiBrain 与 Google 引擎互不串线。
 *
 * 场景：用户在设置里显式选定引擎（如 com.google.android.tts）后，工厂链的每一环都
 * 只用该引擎；本类是链尾（界面入口不存在时的服务式兜底），替代 XiaomiVoiceRecognizer
 * / SystemVoiceRecognizer 的「指定失败 → 换别的引擎」行为。
 */
class EngineBoundRecognizer private constructor(
    activity: Activity,
    config: SpeechRecognitionConfig,
    private val enginePkg: String,
) : SpeechRecognizerAdapter(activity, config) {

    override fun preflight(): Boolean = true   // 绑定失败走 onError 提示，不预检拦人

    override fun createRecognizer(): SpeechRecognizer? {
        val cn = VoiceEngines.resolve(activity, enginePkg)
        if (cn == null) {
            AppLog.w(TAG, "引擎 $enginePkg 未注册识别服务，无法绑定")
            toast(R.string.recognizer_create_fail_fmt, enginePkg)
            return null
        }
        return try {
            AppLog.i(TAG, "引擎锁定绑定：$cn")
            boundEnginePkg = cn.packageName
            SpeechRecognizer.createSpeechRecognizer(activity, cn)
        } catch (e: Exception) {
            AppLog.w(TAG, "引擎 $enginePkg 绑定失败：${e.message}")
            toast(R.string.recognizer_create_fail_fmt, e.message)
            null
        }
    }

    /** 识别语言跟随系统语言（配置未指定时的引擎无关默认）。 */
    override fun languageTag(): String =
        java.util.Locale.getDefault().toLanguageTag()

    /** 离线包可用时优先离线（如 Google 引擎装了 Soda 离线包即免云端网络）。 */
    override fun preferOffline(): Boolean = true

    companion object {
        private const val TAG = "EngineBound"

        /** 指定引擎包可解析出识别服务组件时创建；否则 null（调用方走原引擎兜底）。 */
        fun tryCreate(activity: Activity, config: SpeechRecognitionConfig, enginePkg: String?): EngineBoundRecognizer? {
            if (enginePkg.isNullOrBlank()) return null
            return EngineBoundRecognizer(activity, config, enginePkg)
        }
    }
}

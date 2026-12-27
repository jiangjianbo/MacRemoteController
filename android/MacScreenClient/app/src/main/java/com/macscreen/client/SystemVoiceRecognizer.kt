package com.macscreen.client

import android.app.Activity
import android.speech.SpeechRecognizer
import java.util.Locale

/**
 * 通用语音适配器：标准 SpeechRecognizer 路径，适合有 Google 语音组件或已正确设置
 * 默认识别服务的设备。沿用原 LocalVoiceRecognizer 行为：严格可用性判定 + 跟随系统
 * 语言 + 优先离线（可用离线语言包时免流量）。
 */
class SystemVoiceRecognizer(
    activity: Activity,
    config: SpeechRecognitionConfig = SpeechRecognitionConfig(),
) : SpeechRecognizerAdapter(activity, config) {

    override fun preflight(): Boolean {
        if (!SpeechRecognizer.isRecognitionAvailable(activity)) {
            // 无语音服务的 ROM 上直接给指引，不能静默无反应
            toast(R.string.local_no_service)
            return false
        }
        return true
    }

    override fun createRecognizer(): SpeechRecognizer? {
        // T53：设置里指定了引擎则按组件绑定（绑定失败回退默认创建）
        resolveExplicitComponent()?.let { cn ->
            try {
                boundEnginePkg = cn.packageName
                return SpeechRecognizer.createSpeechRecognizer(activity, cn)
            } catch (e: Exception) {
                android.util.Log.w(TAG, "按指定引擎绑定失败（$cn）：${e.message}")
            }
        }
        return try {
            SpeechRecognizer.createSpeechRecognizer(activity)
        } catch (e: Exception) {
            // 诊断通过但创建仍失败（个别 ROM 异常）：兜底提示，不静默无反应
            toast(R.string.recognizer_create_fail_fmt, e.message)
            null
        }
    }

    /** 识别语言跟随系统语言（BCP47）。 */
    override fun languageTag(): String = Locale.getDefault().toLanguageTag()

    override fun preferOffline(): Boolean = true
}

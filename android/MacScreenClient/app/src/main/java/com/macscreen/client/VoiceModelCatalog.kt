package com.macscreen.client

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer

/** 本机可选的离线识别模型（T53）：引擎侧一个已装/待下载的本地识别模型语言。 */
data class LocalModel(
    val languageTag: String,  // BCP47；"" = 跟随系统语言（固定兜底项）
    val label: String,        // 下拉框显示文案
    val installed: Boolean,   // true=已安装（离线可用）；false=可下载
)

/**
 * 本地识别模型枚举（T53）：平台标准途径是 API 33+ 的
 * SpeechRecognizer.checkRecognitionSupport → RecognitionSupport（已装/待下载的
 * 离线模型语言清单）。低版本、引擎不支持或回调超时 → 只回退「跟随系统」一项；
 * 该兜底不影响「本地识别模型」模式本身——运行时仍以 EXTRA_PREFER_OFFLINE 请求
 * 引擎的离线识别。
 */
object VoiceModelCatalog {
    /** 「跟随系统语言」的特殊语言 tag。 */
    const val FOLLOW_SYSTEM = ""

    private const val QUERY_TIMEOUT_MS = 4000L

    /** 异步枚举本机离线识别模型（主线程回调）。 */
    fun list(activity: Activity, callback: (models: List<LocalModel>, note: String?) -> Unit) {
        val fallback = listOf(
            LocalModel(FOLLOW_SYSTEM, activity.getString(R.string.model_follow_system), true))
        if (Build.VERSION.SDK_INT < 33) {
            callback(fallback, null)
            return
        }
        val handler = Handler(Looper.getMainLooper())
        var done = false
        var recognizer: SpeechRecognizer? = null
        fun finish(models: List<LocalModel>, note: String?) {
            if (done) return
            done = true
            handler.removeCallbacksAndMessages(null)
            runCatching { recognizer?.destroy() }
            callback(models, note)
        }
        val sr = try {
            SpeechRecognizer.createSpeechRecognizer(activity)
        } catch (e: Exception) {
            callback(fallback, null)
            return
        }
        recognizer = sr
        sr.setRecognitionListener(object : RecognitionListener {
            // 查询过程中的识别错误经此回调（checkRecognitionSupport 无独立错误通道）
            override fun onError(error: Int) = finish(fallback, "code=$error")
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onResults(results: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        // 个别引擎对支持性查询不回调：超时按兜底项收尾，避免设置页空等
        handler.postDelayed({ finish(fallback, "timeout") }, QUERY_TIMEOUT_MS)
        try {
            sr.checkRecognitionSupport(
                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                        RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                },
                activity.mainExecutor,
                object : RecognitionSupportCallback {
                    override fun onSupportResult(support: RecognitionSupport) {
                        // 清单是 BCP47 tag（List<String>），显示名经 Locale 还原为本地化语言名
                        fun model(tags: List<String>, installed: Boolean) = tags.map { tag ->
                            val name = runCatching {
                                java.util.Locale.forLanguageTag(tag).displayLanguage
                            }.getOrDefault(tag)
                            LocalModel(tag, activity.getString(R.string.model_state_fmt, name,
                                activity.getString(
                                    if (installed) R.string.model_state_installed
                                    else R.string.model_state_pending)), installed)
                        }
                        val models = (model(support.installedOnDeviceLanguages, true) +
                            model(support.pendingOnDeviceLanguages, false))
                            .sortedByDescending { it.installed }
                        // T88：离线模型清单落日志——「长语音无 5 秒限」依赖 Google 引擎的
                        // 已装离线包，诊断时可直接从 AppLog 判断可用性
                        AppLog.i("VoiceModel", "离线识别模型：installed=[" +
                            support.installedOnDeviceLanguages.joinToString() + "] pending=[" +
                            support.pendingOnDeviceLanguages.joinToString() + "]")
                        finish(fallback + models, null)
                    }

                    override fun onError(error: Int) = finish(fallback, "code=$error")
                })
        } catch (e: Exception) {
            finish(fallback, e.message)
        }
    }
}

package com.macscreen.client

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.widget.Toast
import com.macscreen.core.voice.VoiceRecognizer

/**
 * 本地语音适配器基类（T52 适配器模式）：封装 SpeechRecognizer 的创建/监听/回调样板，
 * 子类只定制四个差异点——可用性预检、创建方式、识别语言、是否优先离线。
 * T53：start 可携带运行配置（指定引擎/语言/离线优先），缺省时保持 T52 默认行为。
 */
abstract class SpeechRecognizerAdapter(
    protected val activity: Activity,
    private val config: SpeechRecognitionConfig = SpeechRecognitionConfig(),
    private val handler: Handler = Handler(Looper.getMainLooper()),
) : VoiceRecognizer, RecognitionListener {

    private var recognizer: SpeechRecognizer? = null
    private var callback: ((String) -> Unit)? = null

    /** 本适配器实际绑定的识别引擎包名（null = 系统默认创建）；T56 引擎侧权限引导跳转用。 */
    var boundEnginePkg: String? = null
        protected set

    /** 权限不足（ERROR_INSUFFICIENT_PERMISSIONS）回调；宿主注入后弹跳转引导替代裸 toast。 */
    var onPermissionError: (() -> Unit)? = null

    /** 可用性预检：返回 false = 直接中止（实现内需已给出提示）。 */
    protected abstract fun preflight(): Boolean

    /** 创建底层 recognizer；返回 null = 创建失败（实现内需已给出提示）。 */
    protected abstract fun createRecognizer(): SpeechRecognizer?

    /** 识别语言（BCP47，如 zh-CN / en-US）——配置未指定时的默认值。 */
    protected abstract fun languageTag(): String

    /** 是否携带 EXTRA_PREFER_OFFLINE（离线语言包优先）——配置未指定时的默认值。 */
    protected abstract fun preferOffline(): Boolean

    final override fun start(onResult: (String) -> Unit) {
        callback = onResult
        handler.post {
            if (!preflight()) {
                onResult("")
                return@post
            }
            val sr = createRecognizer()
            if (sr == null) {
                onResult("")
                return@post
            }
            recognizer = sr
            sr.setRecognitionListener(this)
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE,
                    config.languageTag.ifBlank { languageTag() })
                if (config.preferOffline ?: preferOffline()) {
                    putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                }
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }
            sr.startListening(intent)
        }
    }

    final override fun stop() {
        handler.post { recognizer?.stopListening() }
    }

    final override fun destroy() {
        handler.post {
            recognizer?.destroy()
            recognizer = null
        }
    }

    // ---- RecognitionListener：结果/错误统一处理，子类不重复样板 ----

    final override fun onResults(results: Bundle) {
        val text = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            ?.firstOrNull().orEmpty()
        handler.post { callback?.invoke(text) }
    }

    final override fun onError(error: Int) {
        // 错误码留痕（排查看 logcat）：ERROR_AUDIO=权限/占用、ERROR_NO_MATCH=没听清、
        // ERROR_CLIENT=组件没绑对/未同意厂商语音协议
        AppLog.w(TAG, "语音识别错误 code=$error")
        // T56：权限不足交给宿主弹跳转引导（本应用缺权限 → 权限设置；引擎缺权限 → 引擎应用设置）
        if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS && onPermissionError != null) {
            onPermissionError?.invoke()
        } else {
            Toast.makeText(activity, errorMessage(error), Toast.LENGTH_LONG).show()
        }
        handler.post { callback?.invoke("") }
    }

    // partial 中间结果各 ROM 行为不一（小米 MiBrain 往往不回调），统一不依赖
    override fun onReadyForSpeech(params: Bundle?) {}
    override fun onBeginningOfSpeech() {}
    override fun onRmsChanged(rmsdB: Float) {}
    override fun onBufferReceived(buffer: ByteArray?) {}
    override fun onEndOfSpeech() {}
    override fun onPartialResults(partialResults: Bundle?) {}
    override fun onEvent(eventType: Int, params: Bundle?) {}

    // ---- 子类可用的小工具 ----

    protected fun toast(resId: Int, arg: Any? = null) {
        val msg = if (arg != null) activity.getString(resId, arg) else activity.getString(resId)
        Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
    }

    /** 设置里指定引擎（builtinEnginePkg）时的绑定组件；未指定/找不到返回 null。 */
    protected fun resolveExplicitComponent(): ComponentName? =
        VoiceEngines.resolve(activity, config.enginePkg)

    /** 本地化错误文案（与原 LocalVoiceRecognizer 映射一致）。 */
    protected fun errorMessage(error: Int): String = when (error) {
        SpeechRecognizer.ERROR_NO_MATCH -> activity.getString(R.string.err_no_match)
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> activity.getString(R.string.err_speech_timeout)
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> activity.getString(R.string.err_mic_permission)
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> activity.getString(R.string.err_network_timeout)
        // 小米等机型：服务在但不可用（常因首次使用需在小爱同学里同意语音服务协议）
        SpeechRecognizer.ERROR_CLIENT -> activity.getString(R.string.err_client)
        SpeechRecognizer.ERROR_SERVER -> activity.getString(R.string.err_server)
        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> activity.getString(R.string.err_lang_unsupported)
        else -> activity.getString(R.string.err_generic_fmt, error)
    }

    companion object {
        protected const val TAG = "VoiceRecognizer"
    }
}

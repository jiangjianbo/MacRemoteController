package com.macscreen.client

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognizerIntent
import com.macscreen.core.voice.VoiceRecognizer

/** 一次界面式识别的结束方式（供调用方给针对性提示，见 [ActivityVoiceRecognizer.classify]） */
enum class ActivityVoiceOutcome { RESULT, NO_SPEECH, TIMEOUT, CANCELED }

/**
 * 界面式识别适配器（T60）：不用 SpeechRecognizer 绑定服务，而是拉起引擎自带的
 * RECOGNIZE_SPEECH Activity（小米 MiBrain 的 .asr.AsrActivity）代收结果。
 *
 * 根因（小米 HyperOS / Android 16 真机实测，详见 docs/voice-adapter-design.md）：
 * SpeechRecognizer 路径由 system_server 代为绑定引擎，引擎进程自身不在前台，
 * 而 MiBrain 的 RECORD_AUDIO 运行模式为 foreground → 框架基类直接回
 * 「#startListening received from a caller without permission」→ ERROR_INSUFFICIENT_PERMISSIONS，
 * 本应用与引擎的权限都正常也过不去；同一引擎以 Activity 形式在前台运行时
 * AudioRecord 能正常打开（日志可见 start mSessionID 与 VAD 循环）。
 * 因此小米设备上优先走本适配器；找不到引擎 Activity 时回退服务式 [XiaomiVoiceRecognizer]。
 *
 * 与服务式的差异：引擎弹窗自己负责「没听到」等提示，本适配器不额外 toast；
 * 用户取消 / 没说话统一回调空串。
 */
class ActivityVoiceRecognizer private constructor(
    private val activity: Activity,
    private val config: SpeechRecognitionConfig,
    private val component: ComponentName,
) : VoiceRecognizer {

    /** 本适配器实际使用的引擎包名（与 SpeechRecognizerAdapter.boundEnginePkg 语义一致）。 */
    var boundEnginePkg: String = component.packageName
        private set

    private var callback: ((String) -> Unit)? = null
    private val handler = Handler(Looper.getMainLooper())
    private var startedAt = 0L

    /** 最近一次会话的结束方式：start 时清空，结果回调前更新（回调里可读）。 */
    var lastOutcome: ActivityVoiceOutcome? = null
        private set

    override fun start(onResult: (String) -> Unit) {
        callback = onResult
        lastOutcome = null
        startedAt = SystemClock.elapsedRealtime()
        val lang = config.languageTag.ifBlank { DEFAULT_LANGUAGE }
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            component = this@ActivityVoiceRecognizer.component
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
            if (config.preferOffline == true) putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        AppLog.i(TAG, "界面式识别：$component lang=$lang preferOffline=${config.preferOffline == true}")
        SpeechActivityProxy.launch(activity, intent) { text, code, data ->
            val results = if (code == Activity.RESULT_OK) {
                @Suppress("DEPRECATION")
                data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            } else null
            val elapsedMs = SystemClock.elapsedRealtime() - startedAt
            lastOutcome = classify(text, code, elapsedMs)
            AppLog.i(TAG, "界面式识别返回：code=$code results=${results?.size ?: 0} " +
                "text=${if (text.isBlank()) "-" else "\"$text\""} elapsed=${elapsedMs}ms outcome=$lastOutcome")
            handler.post { callback?.invoke(text) }
        }
    }

    /** 再点一次 = 结束：关掉引擎弹窗并回传空串。 */
    override fun stop() = SpeechActivityProxy.cancel()

    override fun destroy() = SpeechActivityProxy.cancel()

    companion object {
        private const val TAG = "ActivityVoice"
        private const val DEFAULT_LANGUAGE = "zh-CN"

        /**
         * 判定空结果的性质（T60 真机逆向 MiBrain 5.x 得出，详见 docs/voice-adapter-design.md §12）：
         * 小米 MiBrain 云识别把单次会话硬限在 5 秒（AivsConfig asr.recv_timeout=5，引擎内写死，
         * Intent extra / 系统设置都改不了），且服务端只在检测到「说完停顿」后才回结果：
         * - 短句 + 停顿 → 结果在 5 秒内到达 → 成功；
         * - 一直没说话 / 连续说话不停顿 → 服务端不回结果，5.0s 引擎定时器先到 → 约 5~7s 返回空；
         * - 服务端判定无有效语音而提前回空（如只有环境噪声）→ 更早返回空。
         * 引擎报错后弹窗还会多停约 1.5s 才关，所以本应用侧耗时典型为 5~7s。
         */
        private const val TIMEOUT_THRESHOLD_MS = 4_700L

        fun classify(text: String, resultCode: Int, elapsedMs: Long): ActivityVoiceOutcome = when {
            text.isNotBlank() -> ActivityVoiceOutcome.RESULT
            // 本适配器 cancel()/拉起失败走 RESULT_CANCELED；用户在引擎弹窗里取消也归此类
            resultCode == Activity.RESULT_CANCELED -> ActivityVoiceOutcome.CANCELED
            elapsedMs >= TIMEOUT_THRESHOLD_MS -> ActivityVoiceOutcome.TIMEOUT
            else -> ActivityVoiceOutcome.NO_SPEECH
        }

        /**
         * 能否走界面式识别：按「设置指定引擎 > 小米系引擎 > 系统默认」取引擎包，
         * 再找该包下的 RECOGNIZE_SPEECH Activity；没有返回 null（调用方回退服务式）。
         */
        fun tryCreate(activity: Activity, config: SpeechRecognitionConfig): ActivityVoiceRecognizer? {
            val pkg = config.enginePkg.ifBlank { XiaomiVoiceRecognizer.preferredEnginePkg(activity) }
            if (pkg.isNullOrBlank()) {
                AppLog.i(TAG, "未找到识别引擎，回退服务式")
                return null
            }
            val cn = VoiceEngines.resolveActivity(activity, pkg)
            if (cn == null) {
                AppLog.i(TAG, "引擎 $pkg 无界面式识别入口，回退服务式")
                return null
            }
            return ActivityVoiceRecognizer(activity, config, cn)
        }
    }
}

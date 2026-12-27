package com.macscreen.client

import android.app.Activity
import android.content.ComponentName
import android.provider.Settings
import android.speech.SpeechRecognizer
import android.util.Log

/**
 * 小米语音适配器（T52）：MIUI/HyperOS 默认识别服务是自研 MiBrain
 * （com.xiaomi.mibrain.speech），不是 Google，标准路径在其上不可靠。与通用适配器的
 * 差异（小米真机实测，详见 docs/voice-adapter-design.md）：
 *  1. isRecognitionAvailable 依赖 Google 语音组件判定，MiBrain 可用时也常误报
 *     false——预检恒放行，不据此放弃；
 *  2. 兜底：读系统设置 voice_recognition_service 拿到默认识别服务组件名，按组件
 *     直接绑定创建，绕开可用性误判直连 MiBrain；
 *  3. 语言固定 zh-CN（目标场景中文为主，MiBrain 对 zh-CN 支持最好）；
 *  4. 不带 EXTRA_PREFER_OFFLINE——MiBrain 离线包支持不完整，无网可能直接报网络错误；
 *  5. onPartialResults 往往不回调，不依赖中间结果（UI「聆听中…」占位即可）。
 * T53：用户在设置里显式指定引擎时，优先按指定组件绑定。
 */
class XiaomiVoiceRecognizer(
    activity: Activity,
    config: SpeechRecognitionConfig = SpeechRecognitionConfig(),
) : SpeechRecognizerAdapter(activity, config) {

    /** 小米上可用性判定不可信：恒放行，失败由 onError/创建兜底提示，不会静默无反应。 */
    override fun preflight(): Boolean = true

    override fun createRecognizer(): SpeechRecognizer? {
        // ① 设置里指定了引擎 → 按组件绑定（不经系统默认判定）
        resolveExplicitComponent()?.let { cn ->
            try {
                AppLog.i(TAG, "绑定指定引擎：$cn")
                boundEnginePkg = cn.packageName
                return SpeechRecognizer.createSpeechRecognizer(activity, cn)
            } catch (e: Exception) {
                AppLog.w(TAG, "按指定引擎绑定失败（$cn）：${e.message}")
            }
        }
        // ② 优先绑小米系引擎（MiBrain）：装了谷歌框架后系统默认识别服务可能被切成
        //    Google（无中文离线包 → 报「不支持中文」），小米设备上 MiBrain 才是对的选择
        findXiaomiEngine()?.let { pkg ->
            VoiceEngines.resolve(activity, pkg)?.let { cn ->
                try {
                    AppLog.i(TAG, "优先绑定小米系引擎：$cn")
                boundEnginePkg = cn.packageName
                    return SpeechRecognizer.createSpeechRecognizer(activity, cn)
                } catch (e: Exception) {
                    AppLog.w(TAG, "按小米系引擎绑定失败（$cn）：${e.message}")
                }
            }
        }
        // ③ 系统登记的默认识别服务按组件名直接绑定（绕开 isRecognitionAvailable 误判）
        val flat = runCatching {
            Settings.Secure.getString(activity.contentResolver, VOICE_RECOGNITION_SERVICE_KEY)
        }.getOrNull()
        if (!flat.isNullOrBlank()) {
            val cn = ComponentName.unflattenFromString(flat)
            if (cn != null) {
                try {
                    AppLog.i(TAG, "绑定系统默认识别服务：$flat")
                boundEnginePkg = cn.packageName
                    return SpeechRecognizer.createSpeechRecognizer(activity, cn)
                } catch (e: Exception) {
                    AppLog.w(TAG, "按组件绑定识别服务失败（$flat）：${e.message}，回退默认创建")
                }
            }
        }
        // ④ 兜底创建（可能收到 ERROR_CLIENT）
        return try {
            AppLog.i(TAG, "回退默认创建（无可用组件）")
            SpeechRecognizer.createSpeechRecognizer(activity)
        } catch (e: Exception) {
            // 仍失败：提示不静默无反应
            AppLog.e(TAG, "创建识别器失败：${e.message}")
            toast(R.string.recognizer_create_fail_fmt, e.message)
            null
        }
    }

    /** 本机已注册的小米系识别引擎包名（com.xiaomi.mibrain.speech 等）；默认引擎优先。 */
    private fun findXiaomiEngine(): String? {
        val engines = VoiceEngines.list(activity).filter {
            it.enabled && (it.pkg.contains("xiaomi") || it.pkg.contains("miui"))
        }
        val chosen = (engines.firstOrNull { it.isDefault } ?: engines.firstOrNull())?.pkg
        AppLog.i(TAG, "小米系引擎${if (chosen != null) "选中：$chosen" else "未检出"}（候选 ${engines.size} 个）")
        return chosen
    }

    override fun languageTag(): String = "zh-CN"

    override fun preferOffline(): Boolean = false

    companion object {
        /** Settings.Secure 键（framework 隐藏常量，按字面量传递）。 */
        private const val VOICE_RECOGNITION_SERVICE_KEY = "voice_recognition_service"
    }
}

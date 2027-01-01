package com.macscreen.client

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent

/**
 * 界面式识别跳板 Activity（T60）：透明无 UI，替 [ActivityVoiceRecognizer] 把引擎的
 * RECOGNIZE_SPEECH Activity 拉起来并代收结果。
 *
 * 为什么需要它：识别器（适配器）不是 Activity，不能直接 startActivityForResult；
 * 用一个本应用内的透明 Activity 中转，宿主页面无需改动，任何页面都能用。
 * 结果经 [pending]（进程内静态、仅主线程访问）回传给发起方，回传后立即 finish，
 * 用户视觉上只是引擎自己的识别弹窗盖在原页面上。
 */
class SpeechActivityProxy : BaseActivity() {

    /** 本实例发起的会话（onCreate 时从 pending 认领） */
    private var mine: Session? = null

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        // T75/T84：本类 T62 起继承 AppCompatActivity（BaseActivity）——AppCompat 在
        // onPostCreate 建 subDecor 时强校验「主题必须为 AppCompat 系」，平台透明主题直接抛
        // IllegalStateException（真机点语音必闪退；模拟器无引擎界面入口走不到跳板，故未暴露）。
        // T84 起清单直接指定 ProxyTranslucentCompat，这里保留 setTheme 作为双保险：
        // 校验发生在 onPostCreate，setTheme 先行即生效，透明视觉不变。
        // 契约：docs/system/subsystems/android-client/details/voice-adapter.md §16。
        setTheme(R.style.ProxyTranslucentCompat)
        super.onCreate(savedInstanceState)
        val session = pending
        if (session == null) {
            // 进程被杀后重建 / 没有发起方：直接关掉
            finish()
            return
        }
        instance = this
        mine = session
        if (savedInstanceState != null) {
            // 配置变更后重建：引擎弹窗仍在上面，结果到达时由 onActivityResult 接住，不要重复拉起
            return
        }
        try {
            AppLog.i(TAG, "拉起引擎界面：${session.intent.component}")
            // 宿主都是裸 Activity（非 ComponentActivity），这里用经典 startActivityForResult
            startActivityForResult(session.intent, REQUEST_CODE)
        } catch (e: Exception) {
            AppLog.w(TAG, "引擎界面拉起失败：${e.message}")
            deliver(RESULT_CANCELED, null)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_CODE) deliver(resultCode, data)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        // 没拿到结果就被销毁（系统回收 / 用户从最近任务划掉）：给发起方一个空结果，避免悬挂。
        // 只处理本实例自己发起的会话：旧实例 finish 晚于新会话 launch 时不能误杀新会话
        if (isFinishing && pending != null && pending === mine) deliver(RESULT_CANCELED, null)
        super.onDestroy()
    }

    /** 把结果交给发起方并关闭自己；pending 先清空，保证只回调一次。 */
    private fun deliver(resultCode: Int, data: Intent?) {
        val session = pending ?: return
        pending = null
        finish()
        val text = if (resultCode == RESULT_OK) {
            @Suppress("DEPRECATION")
            data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull { it.isNotBlank() }
        } else null
        session.onDone(text.orEmpty(), resultCode, data)
    }

    companion object {
        private const val TAG = "SpeechActivityProxy"
        private const val REQUEST_CODE = 0x5250   // 'SP'

        /** 一次待回传的会话：要拉起的引擎 Intent 与结果回调。 */
        private class Session(val intent: Intent, val onDone: (String, Int, Intent?) -> Unit)

        private var pending: Session? = null
        private var instance: SpeechActivityProxy? = null

        /**
         * 发起界面式识别：记录回调并拉起跳板。
         * @param launchIntent 已填好 extras 的 RECOGNIZE_SPEECH Intent（含组件名）
         * @param onDone (识别文本或空串, resultCode, data)；任何路径（成功/取消/拉起失败）都会回调一次
         */
        fun launch(context: Activity, launchIntent: Intent, onDone: (String, Int, Intent?) -> Unit) {
            // 上一会话若还挂着（理论上不会），先给它空结果
            pending?.let { stale -> pending = null; stale.onDone("", Activity.RESULT_CANCELED, null) }
            pending = Session(launchIntent, onDone)
            context.startActivity(Intent(context, SpeechActivityProxy::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NO_ANIMATION))
        }

        /** 发起方主动停止：关闭引擎弹窗并回传空结果。 */
        fun cancel() {
            pending?.let { stale -> pending = null; stale.onDone("", Activity.RESULT_CANCELED, null) }
            instance?.finish()
        }
    }
}

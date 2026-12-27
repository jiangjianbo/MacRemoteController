package com.macscreen.client

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView

/**
 * 说话倒计时引导（T61）：界面式识别（[ActivityVoiceRecognizer]）由引擎控制收音窗口——
 * 小米 MiBrain 单次硬限 5 秒，且只在检测到「说完停顿」后才回结果
 * （见 docs/voice-adapter-design.md §12）。连续说不限或一直不说话都会在 5 秒处超时。
 * 用户实测「说三遍」（约 3 秒）识别率最高，因此在引擎弹窗弹出后，在本应用页面顶部叠加
 * 倒计时：数字跳动期间说话，数到 0 就停，给服务端留出检测停顿并回传结果的时间
 * （约 3 秒说话 + 约 1 秒停顿判定 < 5 秒上限）。
 *
 * 视图挂在 activity 的 android.R.id.content 顶部（引擎弹窗居中悬浮，顶部区域不被遮挡），
 * [stop] 时移除。
 */
class SpeakCountdown(private val activity: Activity) {
    private val handler = Handler(Looper.getMainLooper())
    private var view: TextView? = null
    private var tick: Runnable? = null

    /** 开始倒计时：先显示「请说话 3」，每秒递减，数到 0 显示「停，等待结果…」并停留在页面上直到 [stop]。 */
    fun start() {
        stop()
        if (activity.isFinishing || activity.isDestroyed) return
        val parent = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        val tv = TextView(activity).apply {
            textSize = 30f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(32), dp(14), dp(32), dp(14))
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(0xCC1E1E1E.toInt())
            }
            elevation = 12f
        }
        view = tv
        parent.addView(tv, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            topMargin = dp(48)
        })
        var remaining = SPEAK_SECONDS
        tv.text = activity.getString(R.string.voice_countdown_speak_fmt, remaining)
        tick = object : Runnable {
            override fun run() {
                remaining--
                if (remaining > 0) {
                    tv.text = activity.getString(R.string.voice_countdown_speak_fmt, remaining)
                    handler.postDelayed(this, 1_000)
                } else {
                    tv.text = activity.getString(R.string.voice_countdown_stop)
                    tick = null
                }
            }
        }.also { handler.postDelayed(it, 1_000 + START_DELAY_MS) }
    }

    /** 结束：移除倒计时视图（结果回调 / 用户取消 / 页面销毁时调用）。 */
    fun stop() {
        tick?.let(handler::removeCallbacks)
        tick = null
        view?.let { (it.parent as? ViewGroup)?.removeView(it) }
        view = null
    }

    private fun dp(v: Int): Int = (v * activity.resources.displayMetrics.density).toInt()

    companion object {
        /** 倒计时秒数（用户实测 3 秒内的短句识别率最高） */
        const val SPEAK_SECONDS = 3
        /** 引擎从拉起到真正开始收音约 120~300ms，首秒稍延长，让「数到 0」贴近 3 秒收音窗口末尾 */
        const val START_DELAY_MS = 200L
    }
}

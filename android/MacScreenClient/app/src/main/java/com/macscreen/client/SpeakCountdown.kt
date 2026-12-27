package com.macscreen.client

import android.animation.ObjectAnimator
import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView

/**
 * 说话倒计时引导（T61）：界面式识别（[ActivityVoiceRecognizer]）由引擎控制收音窗口——
 * 小米 MiBrain 单次硬限 5 秒，且只在检测到「说完停顿」后才回结果
 * （见 docs/voice-adapter-design.md §12）。连续说不限或一直不说话都会在 5 秒处超时。
 * 用户实测「说三遍」（约 3 秒）识别率最高，因此在引擎弹窗弹出后，在本应用页面顶部叠加
 * 倒计时卡片：数字跳动期间说话，数到 0 就停，给服务端留出检测停顿并回传结果的时间
 * （约 3 秒说话 + 约 1 秒停顿判定 < 5 秒上限）。
 *
 * 视图挂在 activity 的 android.R.id.content 顶部（引擎弹窗居中悬浮，顶部区域不被遮挡），
 * [stop] 时移除。为了让用户一眼看到：深色大卡片 + 88sp 白色大数字 + 橙色进度条每秒流空，
 * 每跳一格数字弹一下；数到 0 整张卡片变绿显示「停」。
 */
class SpeakCountdown(private val activity: Activity) {
    private val handler = Handler(Looper.getMainLooper())
    private var card: LinearLayout? = null
    private var number: TextView? = null
    private var label: TextView? = null
    private var bar: ProgressBar? = null
    private var tick: Runnable? = null
    private var drainAnim: ObjectAnimator? = null

    /** 开始倒计时：显示「请说话 3」，每秒递减并让进度条流空，数到 0 变绿显示「停 / 等待结果…」。 */
    fun start() {
        stop()
        if (activity.isFinishing || activity.isDestroyed) return
        val parent = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        // 投屏页可能横屏（高度只有约 390dp），横屏缩小卡片避免压到居中的引擎弹窗
        val landscape = activity.resources.configuration.orientation ==
            android.content.res.Configuration.ORIENTATION_LANDSCAPE
        val labelText = TextView(activity).apply {
            text = activity.getString(R.string.voice_countdown_label)
            textSize = if (landscape) 15f else 22f
            setTextColor(0xFFFFE0B2.toInt())
            gravity = Gravity.CENTER
        }
        val numberText = TextView(activity).apply {
            textSize = if (landscape) 44f else 88f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            includeFontPadding = false
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
        val progress = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 100
            progressTintList = ColorStateList.valueOf(0xFFFF9800.toInt())
            progressBackgroundTintList = ColorStateList.valueOf(0x33FFFFFF)
        }
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(if (landscape) 20 else 36), dp(if (landscape) 8 else 18),
                dp(if (landscape) 20 else 36), dp(if (landscape) 10 else 20))
            background = roundedBg(0xF21B1B1B.toInt())
            elevation = 16f
            addView(labelText)
            addView(numberText, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(progress, LinearLayout.LayoutParams(dp(if (landscape) 110 else 200), dp(10)).apply {
                topMargin = dp(if (landscape) 8 else 14)
            })
        }
        card = container
        number = numberText
        label = labelText
        bar = progress
        parent.addView(container, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            topMargin = dp(16)
        })

        var remaining = SPEAK_SECONDS
        showNumber(remaining, first = true)
        tick = object : Runnable {
            override fun run() {
                remaining--
                if (remaining > 0) {
                    showNumber(remaining, first = false)
                    handler.postDelayed(this, 1_000)
                } else {
                    showStop()
                    tick = null
                }
            }
        }.also { handler.postDelayed(it, 1_000 + START_DELAY_MS) }
    }

    /** 结束：移除倒计时视图（结果回调 / 用户取消 / 页面销毁时调用）。 */
    fun stop() {
        tick?.let(handler::removeCallbacks)
        tick = null
        drainAnim?.cancel()
        drainAnim = null
        card?.let { (it.parent as? ViewGroup)?.removeView(it) }
        card = null
        number = null
        label = null
        bar = null
    }

    /** 显示倒计时数字：进度条同步流空（首秒多等 START_DELAY_MS 对齐引擎起收音），数字弹一下。 */
    private fun showNumber(n: Int, first: Boolean) {
        val num = number ?: return
        val pb = bar ?: return
        num.text = n.toString()
        pb.visibility = View.VISIBLE
        pb.progress = 100
        drainAnim?.cancel()
        drainAnim = ObjectAnimator.ofInt(pb, "progress", 100, 0).apply {
            duration = 1_000 + if (first) START_DELAY_MS else 0L
            start()
        }
        num.scaleX = 1.35f
        num.scaleY = 1.35f
        ObjectAnimator.ofFloat(num, View.SCALE_X, 1.35f, 1f).setDuration(260).start()
        ObjectAnimator.ofFloat(num, View.SCALE_Y, 1.35f, 1f).setDuration(260).start()
    }

    /** 数到 0：整张卡片变绿，「停」大字 + 「等待结果…」。 */
    private fun showStop() {
        val c = card ?: return
        val num = number ?: return
        val lab = label ?: return
        bar?.visibility = View.GONE
        c.background = roundedBg(0xF22E7D32.toInt())
        lab.text = activity.getString(R.string.voice_countdown_stop_hint)
        num.text = activity.getString(R.string.voice_countdown_stop)
        num.textSize = if (activity.resources.configuration.orientation ==
            android.content.res.Configuration.ORIENTATION_LANDSCAPE) 40f else 64f
        num.scaleX = 1.35f
        num.scaleY = 1.35f
        ObjectAnimator.ofFloat(num, View.SCALE_X, 1.35f, 1f).setDuration(260).start()
        ObjectAnimator.ofFloat(num, View.SCALE_Y, 1.35f, 1f).setDuration(260).start()
    }

    private fun roundedBg(color: Int): GradientDrawable = GradientDrawable().apply {
        cornerRadius = dp(28).toFloat()
        setColor(color)
        setStroke(dp(3), 0xFFFF9800.toInt())
    }

    private fun dp(v: Int): Int = (v * activity.resources.displayMetrics.density).toInt()

    companion object {
        /** 倒计时秒数（用户实测 3 秒内的短句识别率最高） */
        const val SPEAK_SECONDS = 3
        /** 引擎从拉起到真正开始收音约 120~300ms，首秒稍延长，让「数到 0」贴近 3 秒收音窗口末尾 */
        const val START_DELAY_MS = 200L
    }
}

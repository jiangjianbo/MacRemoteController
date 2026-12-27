package com.macscreen.client

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.widget.TextView

/**
 * 主题取色（T62）：界面颜色一律取自系统主题属性，不写死色值。主题继承 Theme.DeviceDefault
 * （见 res 下的 themes.xml），因此文字、背景、强调色、控件图标随系统亮/暗、厂商主题
 * （MIUI/HyperOS 的配色与字体）和 Android 12+ 的动态取色一起变。
 */
internal object UiTheme {

    /** 主文字色（?attr/textColorPrimary）。 */
    fun text(context: Context): Int = attrColor(context, android.R.attr.textColorPrimary, Color.BLACK)

    /** 次要文字 / 说明 / 提示色（?attr/textColorSecondary）。 */
    fun textSecondary(context: Context): Int =
        attrColor(context, android.R.attr.textColorSecondary, 0xFF888888.toInt())

    /** 页面背景（?attr/colorBackground）。 */
    fun background(context: Context): Int =
        attrColor(context, android.R.attr.colorBackground, Color.WHITE)

    /** 强调色（?attr/colorPrimary）：开关点亮、主操作按钮底色。 */
    fun accent(context: Context): Int =
        attrColor(context, android.R.attr.colorPrimary, 0xFF1E88E5.toInt())

    /** 压在强调色上的前景色（?attr/textColorPrimaryInverse：亮色主题为白、深色主题为黑）。 */
    fun onAccent(context: Context): Int =
        attrColor(context, android.R.attr.textColorPrimaryInverse, Color.WHITE)

    /** 图标 tint 用的单色列表。 */
    fun tint(color: Int): ColorStateList = ColorStateList.valueOf(color)

    private fun attrColor(context: Context, attr: Int, fallback: Int): Int {
        val ta = context.obtainStyledAttributes(intArrayOf(attr))
        return try {
            ta.getColor(0, fallback)
        } finally {
            ta.recycle()
        }
    }
}

/** 代码构建界面的文字控件：标题 / 正文 / 次要说明，颜色全部来自主题。 */
internal object UiText {

    fun label(activity: Activity, text: CharSequence, size: Float = 15f, bold: Boolean = false,
              secondary: Boolean = false): TextView =
        TextView(activity).apply {
            this.text = text
            textSize = size
            setTextColor(if (secondary) UiTheme.textSecondary(activity) else UiTheme.text(activity))
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }
}

/**
 * 页面基类（T62）：attachBaseContext 应用手动指定的界面语言 / 深色模式；页面回到前台时若签名
 * 已变（在设置页切了语言或深色模式，而本页在栈里没被重建）则自行重建，保证整栈界面一致。
 */
open class BaseActivity : Activity() {

    private var builtSignature: String? = null

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocale.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        builtSignature = AppLocale.signature(this)
    }

    override fun onResume() {
        super.onResume()
        val built = builtSignature ?: return
        val now = AppLocale.signature(this)
        if (built != now && !isFinishing) {
            AppLog.i("Locale", "界面语言/深色模式已变（$built → $now），重建 ${javaClass.simpleName}")
            builtSignature = now
            recreate()
        }
    }
}

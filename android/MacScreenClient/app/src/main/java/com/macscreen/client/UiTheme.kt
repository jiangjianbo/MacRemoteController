package com.macscreen.client

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import androidx.appcompat.app.AppCompatActivity
import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.core.view.WindowInsetsCompat

/**
 * 主题取色（T66）：界面颜色一律取 Material 3 语义色（color roles），不写死色值。
 * 主题为 Theme.Material3（见 res 下 themes.xml），文字、背景、强调色、控件图标随系统
 * 亮/暗、厂商主题（MIUI/HyperOS 的配色与字体）和 Android 12+ 的动态取色一起变。
 * 例外：浮在视频/相机画面上的「内容层」按 interaction.md §8.3 恒定白字+半透明黑衬底。
 */
internal object UiTheme {

    /** 主文字色（?attr/colorOnSurface）。 */
    fun text(context: Context): Int =
        attrColor(context, com.google.android.material.R.attr.colorOnSurface, Color.BLACK)

    /** 次要文字 / 说明 / 提示色（?attr/colorOnSurfaceVariant）。 */
    fun textSecondary(context: Context): Int =
        attrColor(context, com.google.android.material.R.attr.colorOnSurfaceVariant, 0xFF888888.toInt())

    /** 页面背景（?attr/colorSurface）。 */
    fun background(context: Context): Int =
        attrColor(context, com.google.android.material.R.attr.colorSurface, Color.WHITE)

    /** 强调色（?attr/colorPrimary）：开关点亮、主操作按钮底色。
     *  colorPrimary/colorError 由 appcompat 定义（nonTransitiveRClass 下 material 的 R 不含），从 appcompat 的 R 取。 */
    fun accent(context: Context): Int =
        attrColor(context, androidx.appcompat.R.attr.colorPrimary, 0xFF1E88E5.toInt())

    /** 压在强调色上的前景色（?attr/colorOnPrimary）。 */
    fun onAccent(context: Context): Int =
        attrColor(context, com.google.android.material.R.attr.colorOnPrimary, Color.WHITE)

    /** 错误/危险色（?attr/colorError）：权限警告、破坏性操作。 */
    fun error(context: Context): Int =
        attrColor(context, androidx.appcompat.R.attr.colorError, 0xFFB00020.toInt())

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

    fun label(activity: AppCompatActivity, text: CharSequence, size: Float = 15f, bold: Boolean = false,
              secondary: Boolean = false): TextView =
        TextView(activity).apply {
            this.text = text
            textSize = size
            setTextColor(if (secondary) UiTheme.textSecondary(activity) else UiTheme.text(activity))
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
}

/**
 * 页面基类（T62 语言/深色 + T66 edge-to-edge）：attachBaseContext 应用手动指定的界面语言
 * （深色模式 T69 起由 AppCompatDelegate 全局应用，见 AppLocale）；页面回到前台时若签名已变
 * （在设置页切了语言或深色模式，而本页在栈里没被重建）则自行重建，保证整栈界面一致。
 * AppCompatActivity 是 Material 3 组件的前置条件。
 */
open class BaseActivity : AppCompatActivity() {

    private var builtSignature: String? = null

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocale.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        builtSignature = AppLocale.signature(this)
    }

    /**
     * 系统栏避让（T66，targetSdk 35 强制 edge-to-edge）：root 顶部垫状态栏高度、
     * 底部垫导航栏高度；root 用 MATCH_PARENT 时内容自然滚到系统栏之下。
     */
    protected fun installSystemBarInsets(root: View) {
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(v.paddingLeft, bars.top, v.paddingRight, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }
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

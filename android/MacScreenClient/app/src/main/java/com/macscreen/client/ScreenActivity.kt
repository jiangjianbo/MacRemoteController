package com.macscreen.client

import android.animation.ObjectAnimator
import android.app.Activity
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Color
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.macscreen.core.ApkUpdateUrl
import com.macscreen.core.CloseReason
import com.macscreen.core.GestureClassifier
import com.macscreen.core.InputCoalescer
import com.macscreen.core.InputOp
import com.macscreen.core.MacConnection
import com.macscreen.core.MacConnectionListener
import com.macscreen.core.MouseMapper
import com.macscreen.core.Requests
import com.macscreen.core.SavedMac
import com.macscreen.core.ScreenInfo
import com.macscreen.core.ServerResponse
import com.macscreen.core.SocketTransport
import com.macscreen.core.TwoFingerTracker
import com.macscreen.core.encode
import com.macscreen.core.voice.CloudTranscriber
import com.macscreen.core.voice.LocalLlmTranscriber
import com.macscreen.core.voice.LocalLlmTranscriberConfig
import com.macscreen.core.voice.SpeechLanguage
import com.macscreen.core.voice.VoiceAdapterKind
import com.macscreen.core.voice.VoiceMode
import com.macscreen.core.voice.VoiceRecognizer
import com.macscreen.core.voice.WavEncoder

/**
 * 投屏与控制界面。
 * 布局（查看模式）：画面（底部透明浮动工具栏：回车开关/多行/语音/窗口/横竖屏/断开 + 动态还原）
 * + 底部单行输入区（>3 行自动转多行模式；长按进语音）。
 * 多行模式：全屏编辑框 + 顶部工具栏（回车开关/返回查看/语音/发送[高亮]）；语音永远插入光标处。
 * 页面级颜色（输入条/状态行/多行编辑页）取主题属性，随系统亮暗与厂商主题（T62）；
 * 浮在视频画面上的内容层（浮动工具栏/语音覆盖层）保持白字+半透明黑衬底不变；
 * T81 更新横幅为页面级组件（顶部全宽、主色填充 MaterialButton）。
 */
/** 语音结果超过该字数时自动切换到多行编辑界面（T65 长语音：可校对再发送）。 */
private const val VOICE_LONG_TEXT_CHARS = 40

class ScreenActivity : BaseActivity() {

    private lateinit var app: ClientApp
    private lateinit var videoPane: VideoPane
    private lateinit var statusText: TextView
    private lateinit var screenPane: LinearLayout
    private lateinit var editPane: LinearLayout
    // Snackbar 锚点（根 Frame）：连接失败重试/发送失败等瞬时反馈（T66 替代 Toast 弹错）
    private lateinit var rootFrame: View
    // openViewer 回填长文本时置位，抑制 TextWatcher 立即弹回多行模式
    private var paneSyncing = false
    private lateinit var inputEdit: EditText
    private lateinit var multilineEdit: EditText
    private lateinit var sendBtn: ImageButton
    private lateinit var sendBtn2: ImageButton
    private lateinit var submitBtn: ImageButton
    private lateinit var submitBtn2: ImageButton
    private lateinit var voiceBtn: ImageButton
    private lateinit var voiceBtn2: ImageButton
    private lateinit var resetBtn: ImageButton
    private lateinit var handler: Handler
    private lateinit var gesture: GestureClassifier
    private var screenInfo: ScreenInfo? = null
    private var connected = false
    @Volatile private var connecting = false
    private var resumed = false
    @Volatile private var lastFrameAt = 0L

    // T46/T81 APK 自动更新：hello-ack 带回可更新版本，比较后顶部全宽高亮横幅提示下载安装
    private lateinit var updateBanner: MaterialButton
    private var apkUpdate: ServerResponse.HelloAck? = null
    private var updatePromptShown = false
    private var updateDownloading = false
    private var pendingInstallUri: android.net.Uri? = null
    private var awaitingInstallRetry = false

    // T49 全屏模式：隐藏输入区/状态条/浮动工具栏，右上角浮动退出按钮
    private lateinit var inputBar: LinearLayout
    private lateinit var exitFullscreenBtn: ImageButton
    private var fullscreenMode = false

    // 连接状态基础文案（仅电脑名，不含分辨率）：screen-info 会多次下发（重订阅/参数变化），
    // 状态行按 base 重建以免分辨率反复拼接（T50）；null = 未连接
    private var connectedBaseText: String? = null

    // 语音录音（云端模式）
    private var recorder: AudioRecord? = null
    @Volatile private var recording = false
    private var recordThread: Thread? = null
    private var voiceRecognizer: VoiceRecognizer? = null
    private var pendingVoiceStart = false
    private var voiceStartedAt = 0L

    // 录音中央指示层（大话筒呼吸动画）
    private lateinit var voiceOverlay: LinearLayout
    private lateinit var voiceMicIcon: ImageView
    private lateinit var voiceOverlayHint: TextView
    /** T61：界面式识别时的说话倒计时（引擎弹窗弹出后顶部数 3→1，数到 0 就停） */
    private lateinit var speakCountdown: SpeakCountdown
    private var voicePulse: ObjectAnimator? = null
    // 兜底定时器：部分厂商 ROM（小米等）本地识别 stop 后可能既不回调结果也不回调错误
    private var voiceTimeoutTask: Runnable? = null

    // Android 禁止主线程做网络写（NetworkOnMainThreadException 直接杀进程）：
    // 手势/文本/语音等控制指令统一派发到这个后台单线程，单线程同时保证帧序
    private val sendExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()
    // T87：尚未写出的连续 drag/move/scroll 先合并（只保留最新拖动坐标/合并滚动增量，
    // 不跨离散事件边界），到发送线程后经 MacConnection.sendBatch 一次写出。
    private val inputCoalescer = InputCoalescer()
    private val inputScheduleLock = Any()
    private var inputFlushScheduled = false

    // 保活：定时 ping 既是 Mac 端空闲看门狗的活跃信号，也保持 Wi-Fi NAT 映射不老化
    private val pingTask = object : Runnable {
        override fun run() {
            if (!connected) return
            send(Requests.ping())
            handler.postDelayed(this, 15_000)
        }
    }

    // T55 调试日志上报：连接期间周期把 AppLog 环形缓冲批量发往电脑端落盘（设置可关）。
    // send() 内部走 sendExecutor，主线程调度无网络写。
    private val logFlushTask = object : Runnable {
        override fun run() {
            if (!connected) return
            if (app.settings.debugLogUpload) {
                AppLog.takePending()?.let { send(Requests.uploadLog(it)) }
            }
            handler.postDelayed(this, 10_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = application as ClientApp
        handler = Handler(Looper.getMainLooper())
        gesture = GestureClassifier()
        buildUi()
        connect()
    }

    // 沉浸式全屏：隐藏系统状态栏/导航栏。否则手机顶栏会盖住画面顶部——
    // 缩放平移后 Mac 菜单栏落在画面最上沿时，被系统顶栏遮挡的区域点不到。
    // T66：改用 WindowInsetsController（systemUiVisibility 已废弃，targetSdk 35 下部分标记失效）
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    // 熄屏深睡时 Handler 定时 ping 会被系统推迟，超过 Mac 端 45s 空闲看门狗 → 连接被掐断；
    // 解锁后若无此恢复逻辑，画面永远停在「等待画面…」。
    override fun onResume() {
        super.onResume()
        resumed = true
        if (isFinishing) return
        if (!connected) {
            if (!connecting) {
                statusText.text = getString(R.string.reconnecting)
                connect()
            }
        } else {
            // 回前台恢复前台活跃 + 全帧率 + 视口缩放（onPause 已置 active=false，
            // 幂等重发无害；顺带覆盖旧「8 秒无帧重订阅」的半掐场景）
            send(Requests.subscribe(true, active = true, viewportW = viewportW()))
        }
        // T56：从权限设置页授权返回后自动续启语音（跳设置路径没有授权回调，
        // pendingVoiceStart 不会被清，在这里补判）
        if (pendingVoiceStart && checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
            == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            pendingVoiceStart = false
            startVoice()
        }
        // 「安装未知应用」授权返回后自动继续安装（仅重试一次，避免用户取消安装器后被反复拉起）
        if (awaitingInstallRetry) {
            awaitingInstallRetry = false
            tryInstall()
        }
    }

    override fun onPause() {
        super.onPause()
        resumed = false
        // 退后台不退订（T42 追加）：active=false 让 Mac 降到 1fps 心跳帧保活，
        // 回前台 onResume 直接恢复，无需重连；深睡时 ping 被推迟也不怕——帧流
        // 会持续喂 Mac 端空闲看门狗，连接不会被担。
        send(Requests.subscribe(true, active = false, viewportW = viewportW()))
    }

    /** 手机短边像素（竖屏宽度）：Mac 端按 min(设置, 视口) 缩放画面，省带宽与解码内存 */
    private fun viewportW(): Int =
        minOf(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    /**
     * 实际回绕行数：EditText.layout 受 maxLines 截断不可靠（点击路径曾据此漏判），
     * 用同款 paint + 当前可用宽度构建 StaticLayout 精确计算，与控件布局状态无关。
     */
    private fun wrappedLineCount(edit: EditText): Int {
        val w = edit.width - edit.paddingLeft - edit.paddingRight
        if (w <= 0 || edit.text.isEmpty()) return 1
        return android.text.StaticLayout.Builder
            .obtain(edit.text, 0, edit.text.length, edit.paint, w)
            .build().lineCount
    }

    /** 浮动工具栏/图标按钮：矢量图标（白 tint 可动态改色），附 contentDescription（无障碍 + 多语言）。
     *  T66：最小 48dp 触控目标（M3 规范，此前 0 偏小）；视觉仍为透明底小图标。 */
    private fun iconButton(iconRes: Int, cdRes: Int, padX: Int = 8, padY: Int = 6): ImageButton =
        ImageButton(this).apply {
            setImageResource(iconRes)
            setImageTintList(android.content.res.ColorStateList.valueOf(Color.WHITE))
            contentDescription = getString(cdRes)
            setBackgroundColor(Color.TRANSPARENT)
            setPadding(dp(padX), dp(padY), dp(padX), dp(padY))
            minimumWidth = dp(48)
            minimumHeight = dp(48)
        }

    private fun buildUi() {
        val frame = FrameLayout(this)
        rootFrame = frame
        frame.addView(buildScreenPane(), FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        frame.addView(buildEditPane(), FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        buildVoiceOverlay()
        frame.addView(voiceOverlay, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(frame)
        speakCountdown = SpeakCountdown(this)
    }

    /** 查看模式：画面（含浮动工具栏）+ 单行输入区。 */
    private fun buildScreenPane(): LinearLayout {
        screenPane = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        // T81 顶部全宽主色高亮更新横幅：检测到新版时显示在画面顶部（压缩画面高度），
        // 主色填充 + ≥56dp 触控目标，点击直接下载；下载中/已下载文案随状态切换。
        updateBanner = MaterialButton(this).apply {
            isAllCaps = false
            textSize = 16f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            minHeight = dp(56)
            minimumHeight = dp(56)
            gravity = Gravity.CENTER
            visibility = View.GONE
            contentDescription = getString(R.string.cd_update)
            setOnClickListener { startApkUpdate() }
        }
        screenPane.addView(updateBanner, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(dp(8), dp(8), dp(8), 0)
        })

        val videoArea = FrameLayout(this)
        videoPane = VideoPane(this)
        videoArea.addView(videoPane, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        videoArea.addView(buildFloatingToolbar(), FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM))

        // 右上角退出全屏按钮（T49）：仅全屏模式可见，半透明衬底保证浅色画面上可读
        exitFullscreenBtn = iconButton(R.drawable.ic_fullscreen_exit, R.string.cd_exit_fullscreen).apply {
            setBackgroundColor(0x40000000)
            visibility = View.GONE
            setOnClickListener { setFullscreenMode(false) }
        }
        videoArea.addView(exitFullscreenBtn, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.END).apply { topMargin = dp(10); rightMargin = dp(10) })

        screenPane.addView(videoArea, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // 底部单行输入区（T66 M3）：圆角胶囊输入条悬浮于页面（外边距+圆角描边），
        // 输入框透明无下划线，发送为圆形主色按钮（≥48dp 触控目标）
        inputBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.bg_input_bar)
            setPadding(dp(6), dp(4), dp(6), dp(4))
        }
        inputEdit = EditText(this).apply {
            hint = getString(R.string.hint_input)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                        android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
            maxLines = 3
            setBackgroundColor(Color.TRANSPARENT)
            setPadding(dp(12), dp(10), dp(4), dp(10))
            setTextColor(UiTheme.text(this@ScreenActivity))
            setHintTextColor(UiTheme.textSecondary(this@ScreenActivity))
            addTextChangedListener(object : android.text.TextWatcher {
                override fun afterTextChanged(s: android.text.Editable?) {
                    // 含自动回绕超过 3 行 → 自动切到多行编辑模式
                    // paneSyncing：openViewer 程序化回填长文本时抑制弹回（用户点 ⇲ 回查看后应停留）
                    handler.post {
                        if (paneSyncing) { paneSyncing = false; return@post }
                        if (wrappedLineCount(inputEdit) > 3 && editPane.visibility != View.VISIBLE) openMultiline()
                    }
                }
                override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
                override fun onTextChanged(s: CharSequence?, st: Int, b: Int, e: Int) {}
            })
            // 点击时内容已超 3 行 → 直接进多行模式。
            // 不用 OnClickListener：EditText 的触摸事件被光标放置逻辑吞掉，onClick 不可靠；
            // OnTouchListener 不消费事件（保留系统选择行为），UP 后置检查行数
            setOnTouchListener { _, e ->
                if (e.actionMasked == MotionEvent.ACTION_UP) handler.post {
                    if (editPane.visibility != View.VISIBLE && wrappedLineCount(inputEdit) > 3) openMultiline()
                }
                false
            }
            // 长按文本框 → 进入语音输入
            setOnLongClickListener {
                if (!recording) startVoice()
                true
            }
        }
        inputBar.addView(inputEdit, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        // 圆形主色发送按钮（bg_send_circle）：白图标 on onAccent 主色（M3 filled 层级）
        sendBtn = iconButton(R.drawable.ic_send, R.string.cd_send).apply {
            setBackgroundResource(R.drawable.bg_send_circle)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setImageTintList(android.content.res.ColorStateList.valueOf(UiTheme.onAccent(this@ScreenActivity)))
        }
        sendBtn.setOnClickListener { sendText() }
        inputBar.addView(sendBtn)
        screenPane.addView(inputBar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(dp(12), dp(8), dp(12), dp(4))
        })

        statusText = TextView(this).apply {
            text = getString(R.string.connecting)
            textSize = 12f
            gravity = Gravity.CENTER
            // T62：状态行随主题（亮色主题深字浅底、深色主题浅字深底）
            setTextColor(UiTheme.textSecondary(this@ScreenActivity))
            setBackgroundColor(UiTheme.background(this@ScreenActivity))
            // T66：高度随内容（单行/两行提示都不裁切）
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }
        screenPane.addView(statusText, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return screenPane
    }

    private lateinit var toolbarRow: LinearLayout
    // T66：48dp 触控目标下窄屏（含缩放态还原按钮）可能超宽——外包横向滚动兜底
    private lateinit var toolbarScroll: HorizontalScrollView

    /** 画面底部透明浮动工具栏：靠左 [回车开关 多行 语音 窗口 横竖屏 断开]，靠右 [还原(动态)]。 */
    private fun buildFloatingToolbar(): HorizontalScrollView {
        toolbarRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(0x40000000)  // 半透明衬底，白图标在浅色画面上也可读
            setPadding(dp(4), dp(2), dp(4), dp(2))
        }

        submitBtn = iconButton(R.drawable.ic_enter, R.string.cd_submit).apply {
            setOnClickListener { app.settings.voiceSubmit = !app.settings.voiceSubmit; syncSubmitButtons() }
        }
        toolbarRow.addView(submitBtn)

        val multilineBtn = iconButton(R.drawable.ic_note, R.string.cd_multiline)
        multilineBtn.setOnClickListener { openMultiline() }
        toolbarRow.addView(multilineBtn)

        voiceBtn = iconButton(R.drawable.ic_mic, R.string.cd_voice)
        voiceBtn.setOnClickListener { toggleVoice() }
        toolbarRow.addView(voiceBtn)

        val windowsBtn = iconButton(R.drawable.ic_win_tile, R.string.cd_windows)
        windowsBtn.setOnClickListener { send(Requests.listWindows()) }  // 结果经 onEvent → showWindowsDialog
        toolbarRow.addView(windowsBtn)

        val rotateBtn = iconButton(R.drawable.ic_rotate, R.string.cd_rotate)
        rotateBtn.setOnClickListener {
            val toLandscape = resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE
            requestedOrientation = if (toLandscape) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                                   else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        toolbarRow.addView(rotateBtn)

        // 进入全屏（T49）：隐藏输入区/工具栏，右上角浮动退出按钮
        val fullscreenBtn = iconButton(R.drawable.ic_fullscreen, R.string.cd_fullscreen)
        fullscreenBtn.setOnClickListener { setFullscreenMode(!fullscreenMode) }
        toolbarRow.addView(fullscreenBtn)

        val disconnectBtn = iconButton(R.drawable.ic_link_off, R.string.cd_disconnect)
        disconnectBtn.setOnClickListener { finish() }
        toolbarRow.addView(disconnectBtn)

        val spacer = View(this)
        toolbarRow.addView(spacer, LinearLayout.LayoutParams(0, 1, 1f))

        // 还原缩放按钮：仅缩放态出现（syncResetButton 控制可见性），靠工具栏右端
        resetBtn = iconButton(R.drawable.ic_reset_zoom, R.string.cd_reset_zoom).apply {
            visibility = View.GONE
            setOnClickListener {
                videoPane.resetView()
                syncResetButton()
            }
        }
        toolbarRow.addView(resetBtn)
        toolbarScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setBackgroundColor(Color.TRANSPARENT)
            addView(toolbarRow, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        return toolbarScroll
    }

    /** 多行编辑模式：顶部工具栏（回车开关/返回查看/语音/发送[高亮]）+ 全屏编辑框。 */
    private fun buildEditPane(): LinearLayout {
        // T62：编辑页是页面级界面，背景/文字取主题属性随亮暗走
        editPane = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(UiTheme.background(this@ScreenActivity))
            visibility = View.GONE
        }

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
            gravity = Gravity.CENTER_VERTICAL
        }
        submitBtn2 = iconButton(R.drawable.ic_enter, R.string.cd_submit).apply {
            setImageTintList(UiTheme.tint(UiTheme.text(this@ScreenActivity)))
            setOnClickListener { app.settings.voiceSubmit = !app.settings.voiceSubmit; syncSubmitButtons() }
        }
        bar.addView(submitBtn2)

        val singleLineBtn = iconButton(R.drawable.ic_eye, R.string.cd_singleline).apply {
            setImageTintList(UiTheme.tint(UiTheme.text(this@ScreenActivity)))
        }
        singleLineBtn.setOnClickListener { openViewer() }
        bar.addView(singleLineBtn)

        voiceBtn2 = iconButton(R.drawable.ic_mic, R.string.cd_voice).apply {
            setImageTintList(UiTheme.tint(UiTheme.text(this@ScreenActivity)))
        }
        voiceBtn2.setOnClickListener { toggleVoice() }
        bar.addView(voiceBtn2)

        bar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))

        // 发送按钮高亮（主题强调色底 + 白图标）
        sendBtn2 = iconButton(R.drawable.ic_send, R.string.cd_send, padX = 20, padY = 8).apply {
            setBackgroundColor(UiTheme.accent(this@ScreenActivity))
        }
        sendBtn2.setOnClickListener { sendText() }
        bar.addView(sendBtn2)
        editPane.addView(bar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        multilineEdit = EditText(this).apply {
            hint = getString(R.string.hint_input)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                        android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 6
            gravity = Gravity.TOP
            setTextColor(UiTheme.text(this@ScreenActivity))
            setHintTextColor(UiTheme.textSecondary(this@ScreenActivity))
        }
        editPane.addView(multilineEdit, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        return editPane
    }

    private fun syncSubmitButtons() {
        // 开启态高亮：画面衬底上用恒定绿（内容层白字/衬底例外，interaction.md §8.3），
        // 编辑页（主题背景上）用主题主色（T66 语义色）
        submitBtn.setImageTintList(android.content.res.ColorStateList.valueOf(
            if (app.settings.voiceSubmit) 0xFF4CAF50.toInt() else Color.WHITE))
        submitBtn2.setImageTintList(UiTheme.tint(
            if (app.settings.voiceSubmit) UiTheme.accent(this) else UiTheme.text(this)))
    }

    /** 多行编辑模式 ↔ 查看模式切换（文本互通）。 */
    private fun openMultiline() {
        multilineEdit.setText(inputEdit.text)
        multilineEdit.setSelection(multilineEdit.text.length)
        editPane.visibility = View.VISIBLE
        screenPane.visibility = View.GONE
        syncSubmitButtons()
        multilineEdit.requestFocus()
    }

    private fun openViewer() {
        paneSyncing = true
        inputEdit.setText(multilineEdit.text)
        inputEdit.setSelection(inputEdit.text.length)
        screenPane.visibility = View.VISIBLE
        editPane.visibility = View.GONE
        // 回看模式是为了看 Mac 画面：必须收起键盘，否则输入法窗口遮住下半屏
        inputEdit.clearFocus()
        (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
            .hideSoftInputFromWindow(inputEdit.windowToken, 0)
        syncResetButton()
        syncSubmitButtons()
    }

    /** 当前活动编辑框（多行模式优先）。 */
    private fun activeEditor(): EditText =
        if (editPane.visibility == View.VISIBLE) multilineEdit else inputEdit

    /** 在编辑框光标处插入文本（语音输入的唯一入口）。 */
    private fun insertAtCursor(editor: EditText, text: String) {
        if (text.isEmpty()) return
        val pos = (editor.selectionStart.takeIf { it >= 0 } ?: editor.text.length)
            .coerceIn(0, editor.text.length)
        editor.text.insert(pos, text)
        editor.setSelection(pos + text.length)
    }

    /** 缩放态才显示「还原」按钮；每次缩放变化后调用。 */
    private fun syncResetButton() {
        resetBtn.visibility = if (videoPane.isZoomed) View.VISIBLE else View.GONE
    }

    // MARK: 全屏模式（T49）

    /** 全屏模式：隐藏输入区/状态条/浮动工具栏，右上角留退出按钮；手势与画面行为不变。 */
    private fun setFullscreenMode(on: Boolean) {
        fullscreenMode = on
        inputBar.visibility = if (on) View.GONE else View.VISIBLE
        toolbarScroll.visibility = if (on) View.GONE else View.VISIBLE
        exitFullscreenBtn.visibility = if (on) View.VISIBLE else View.GONE
        syncStatusVisibility()
    }

    // MARK: 状态行（T50）

    private fun isPortrait(): Boolean =
        resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE

    /** 状态行可见性：全屏一律隐藏；横屏隐藏「已连接+分辨率」信息行（省出画面空间）；
     *  连接中/断开/失败等提示（未连接态）横屏仍需可见。竖屏始终显示。 */
    private fun syncStatusVisibility() {
        statusText.visibility = when {
            fullscreenMode -> View.GONE
            !isPortrait() && connectedBaseText != null -> View.GONE
            else -> View.VISIBLE
        }
    }

    // 旋转由 configChanges 承接（Activity 不重建）：状态行按新方向重排可见性
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        syncStatusVisibility()
    }

    /** 录音指示层：大话筒（呼吸动画）+ 状态文字，录音期间显示；点击任意处结束。 */
    private fun buildVoiceOverlay() {
        val micIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_mic)
            setImageTintList(android.content.res.ColorStateList.valueOf(0xFFFFFFFF.toInt()))
        }
        voiceMicIcon = micIcon
        voiceOverlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(0xB3000000.toInt())
            addView(micIcon, LinearLayout.LayoutParams(dp(120), dp(120)))
            addView(TextView(this@ScreenActivity).apply {
                text = getString(R.string.voice_listening)
                textSize = 22f
                setTextColor(0xFFFFFFFF.toInt())
                gravity = Gravity.CENTER
                setPadding(0, dp(12), 0, 0)
            })
            addView(TextView(this@ScreenActivity).apply {
                text = getString(R.string.voice_overlay_hint)
                textSize = 14f
                setTextColor(0xFFBBBBBB.toInt())
                gravity = Gravity.CENTER
                setPadding(dp(24), dp(4), dp(24), 0)
            }.also { voiceOverlayHint = it })
            visibility = View.GONE
            setOnClickListener { if (recording) stopVoice() }
        }
    }

    private fun setVoiceOverlay(show: Boolean) {
        voiceOverlay.visibility = if (show) View.VISIBLE else View.GONE
        if (!show) speakCountdown.stop()
        if (this::voiceOverlayHint.isInitialized) {
            voiceOverlayHint.text = getString(R.string.voice_overlay_hint)
        }
        voicePulse?.cancel()
        voicePulse = null
        if (show) {
            voicePulse = ObjectAnimator.ofFloat(voiceMicIcon, View.ALPHA, 1f, 0.35f).apply {
                duration = 700
                repeatCount = ObjectAnimator.INFINITE
                repeatMode = ObjectAnimator.REVERSE
                start()
            }
        } else {
            voiceMicIcon.alpha = 1f
        }
    }

    private fun syncVoiceButtons() {
        // 录音中图标转红提示：查看模式恒定红（画面衬底上，内容层例外）/
        // 多行模式语义错误色（T66，主题背景上）
        if (recording) {
            voiceBtn.setImageTintList(android.content.res.ColorStateList.valueOf(0xFFE53935.toInt()))
            voiceBtn2.setImageTintList(UiTheme.tint(UiTheme.error(this)))
        } else {
            voiceBtn.setImageTintList(android.content.res.ColorStateList.valueOf(Color.WHITE))
            voiceBtn2.setImageTintList(UiTheme.tint(UiTheme.text(this)))
        }
    }

    // MARK: 连接

    private fun connect() {
        if (connecting || connected) return
        connecting = true
        AppLog.i("Screen", "开始连接 ${app.settings.host}:${app.settings.port}")
        Thread {
            val transport = SocketTransport()
            val connection = MacConnection(transport)
            try {
                app.connection = connection
                // T43：有专用令牌则免扫码直连，否则用扫码配对的全局令牌
                val saved = app.settings.savedMacs().firstOrNull {
                    it.host == app.settings.host && it.port == app.settings.port
                }
                val ack = connection.connect(
                    app.settings.host, app.settings.port, app.settings.token,
                    app.settings.deviceName, listener,
                    deviceId = app.settings.deviceId,
                    deviceToken = saved?.deviceToken,
                    model = android.os.Build.MODEL,
                    osVersion = app.romProfile.osDisplay(),
                    pairKey = app.settings.pairKey.ifEmpty { null })
                // 配对成功后持久化专用令牌与电脑记录（下次免扫码）。
                // 老 Mac 端 ack 无 deviceToken：保留已有记录的令牌，仅刷新时间。
                val newToken = ack.deviceToken
                if (newToken != null) {
                    app.settings.saveMac(SavedMac(
                        host = app.settings.host, port = app.settings.port,
                        name = ack.serverName, deviceToken = newToken,
                        macModel = ack.macModel ?: "",
                        lastSeenMs = System.currentTimeMillis()))
                } else if (saved != null) {
                    app.settings.saveMac(saved.copy(lastSeenMs = System.currentTimeMillis()))
                }
                // 订阅必须在连接线程发（Android 禁止主线程做网络写，否则直接崩溃）
                connection.send(Requests.subscribe(true, active = true, viewportW = viewportW()))
                handler.post {
                    connecting = false
                    connected = true
                    connectedBaseText = getString(R.string.connected_fmt, ack.serverName) +
                        if (ack.mock) getString(R.string.mock_suffix) else ""
                    statusText.text = connectedBaseText
                    syncStatusVisibility()
                    handler.removeCallbacks(pingTask)
                    handler.postDelayed(pingTask, 15_000)
                    AppLog.i("Screen", "已连接 ${ack.serverName}（mock=${ack.mock}）")
                    handler.removeCallbacks(logFlushTask)
                    handler.postDelayed(logFlushTask, 1_000)
                    if (ack.mock) {
                        // Mock 画面提示要醒目：重建 Agent 后 ad-hoc 签名变化会让屏幕录制授权失效，容易踩到
                        if (!isFinishing) Toast.makeText(this,
                            getString(R.string.mock_permission_toast), Toast.LENGTH_LONG).show()
                    }
                }
            } catch (e: Exception) {
                AppLog.e("Screen", "连接失败：${e.message}")
                try { connection.close() } catch (_: Exception) {}
                if (app.connection === connection) app.connection = null
                handler.post {
                    connecting = false
                    // T62：按结构化错误码本地化（core 异常只带码；套接字等原样展示 message）
                    val msg = getString(R.string.connect_failed_fmt,
                        ErrorTexts.connect(this@ScreenActivity, e))
                    statusText.text = msg
                    // T66：M3 错误反馈 = Snackbar + 重试动作（替代一次性 Toast）
                    if (!isFinishing) Snackbar.make(rootFrame, msg, Snackbar.LENGTH_LONG)
                        .setAction(getString(R.string.action_retry)) { connect() }
                        .show()
                }
            }
        }.start()
    }

    private val listener = object : MacConnectionListener {
        override fun onHelloAck(ack: ServerResponse.HelloAck) {
            handler.post { onApkInfo(ack) }
        }
        override fun onScreenInfo(info: ScreenInfo) {
            handler.post {
                screenInfo = info
                // H.264 流提示尺寸（Mac 实际编码尺寸），解码器 format-change 会再修正
                videoPane.setH264Size(info.pixelWidth, info.pixelHeight)
                // 从基础文案重建而非追加：screen-info 多次下发会让分辨率重复 N 次（T50）
                val base = connectedBaseText ?: return@post
                statusText.text = base + getString(R.string.screen_info_fmt,
                    info.widthPts.toString(), info.heightPts.toString())
            }
        }
        override fun onFrame(jpeg: ByteArray) {
            lastFrameAt = System.currentTimeMillis()
            videoPane.onJpegFrame(jpeg)
        }
        override fun onH264Frame(au: ByteArray) {
            lastFrameAt = System.currentTimeMillis()
            videoPane.onH264Frame(au)
        }
        override fun onEvent(response: ServerResponse) {
            when (response) {
                is ServerResponse.Windows -> showWindowsDialog(response.list)
                is ServerResponse.CaptureState -> if (!response.permission) handler.post {
                    if (!isFinishing) Toast.makeText(this@ScreenActivity,
                        getString(R.string.capture_denied_toast), Toast.LENGTH_LONG).show()
                }
                is ServerResponse.Error -> handler.post {
                    // T62：Mac 端错误按码本地化（未知码回退 Mac 原始 message）
                    Toast.makeText(this@ScreenActivity,
                        getString(R.string.connect_failed_fmt,
                            ErrorTexts.macError(this@ScreenActivity, response.code, response.message)),
                        Toast.LENGTH_SHORT).show()
                }
                else -> {}
            }
        }
        override fun onClosed(reason: CloseReason?) {
            handler.post {
                connected = false
                connectedBaseText = null
                handler.removeCallbacks(pingTask)
                handler.removeCallbacks(logFlushTask)
                AppLog.w("Screen", "连接断开：${reason?.code ?: "未知原因"}")
                videoPane.clear()
                statusText.text = getString(R.string.disconnected_fmt,
                    ErrorTexts.closed(this@ScreenActivity, reason)) + getString(R.string.auto_reconnecting)
                syncStatusVisibility()
                // 熄屏期间被 Mac 空闲看门狗掐断（ping 被深睡推迟超 45s）等场景：自动重连一次。
                // 只试一次避免 Mac 端真的下线时无限循环；失败后可手动返回重连或等下次 onResume。
                handler.postDelayed({
                    if (resumed && !connected && !connecting && !isFinishing) {
                        statusText.text = getString(R.string.reconnecting)
                        connect()
                    }
                }, 2_000)
            }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (editPane.visibility == View.VISIBLE) return super.onTouchEvent(event)
        // T77：DOWN 落在画面视图外（工具栏/输入条/状态行等空白区）= 手机本地 UI 触摸，
        // 不走 Mac 手势；抬起时文本框失焦并收起输入法，整段手势序列一并吞掉
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            blankGesture = !isInsideVideo(event.x, event.y)
        }
        if (blankGesture) {
            if (event.actionMasked == MotionEvent.ACTION_UP) {
                blankGesture = false
                currentFocus?.let { focused ->
                    focused.clearFocus()
                    (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                        .hideSoftInputFromWindow(focused.windowToken, 0)
                }
            } else if (event.actionMasked == MotionEvent.ACTION_CANCEL) {
                blankGesture = false
            }
            return true
        }
        val zoomed = videoPane.isZoomed
        val (imgW, imgH) = videoPane.imageSize()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                gesture.onDown(event.x, event.y, event.downTime)
                panTracking = true
                panLastX = event.x
                panLastY = event.y
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.pointerCount == 2) {
                    // 双指接管：若 Mac 鼠标已被按下（拖动中），先补一个 up，避免 Mac 按键卡住
                    if (gesture.dragging) sendMouseMapped("up", event.getX(0), event.getY(0),
                        zoomed = false, imgW = imgW, imgH = imgH, coerce = true)
                    gesture.cancel()
                    panTracking = false
                    twoFinger = true
                    twoBaseZoom = videoPane.zoomFactor
                    twoTracker.begin(event.getX(0), event.getY(0), event.getX(1), event.getY(1))
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (twoFinger) {
                    // 双指手势中：抬起一指后剩余触点一律吞掉直到全部抬起——否则剩余单指
                    // 会走下方单指拖动路径发出 mouse down，而收尾 up 被 cancel 吞掉 → Mac 卡键
                    if (event.pointerCount < 2) return true
                    twoTracker.update(event.getX(0), event.getY(0), event.getX(1), event.getY(1))
                    when (twoTracker.current) {
                        TwoFingerTracker.Mode.ZOOM -> {
                            // 手动锚定缩放：手势开始时的画面 zoom × 指距比例，锚点=双指中点
                            val midX = (event.getX(0) + event.getX(1)) / 2f
                            val midY = (event.getY(0) + event.getY(1)) / 2f
                            videoPane.applyZoom((twoBaseZoom * twoTracker.spanRatio()).toFloat(), midX, midY)
                            syncResetButton()
                        }
                        TwoFingerTracker.Mode.SCROLL -> {
                            // 双指同向平移 → 滚动 Mac 当前窗口内容（内容跟手）
                            val (mdx, mdy) = twoTracker.midDelta()
                            val (dx, dy) = MouseMapper.scrollDelta(width(), height(), imgW, imgH,
                                mdx.toDouble(), mdy.toDouble())
                            enqueueInput(InputOp.Scroll(dx, dy, noAck = true))
                        }
                        TwoFingerTracker.Mode.UNDECIDED -> {}
                    }
                    return true
                }
                if (event.pointerCount > 1) return true
                if (zoomed) {
                    // 缩放态拖动 = 平移画面（本地），不发 Mac；手势序列照常推进（保留长按右键判定）
                    gesture.onMove(event.x, event.y, event.eventTime)
                    if (panTracking) videoPane.panBy(event.x - panLastX, event.y - panLastY)
                    panLastX = event.x
                    panLastY = event.y
                    return true
                }
                if (gesture.onMove(event.x, event.y, event.eventTime)) {
                    // 首次进入拖动：发 mouse down
                    sendMouseMapped("down", event.x, event.y, false, imgW, imgH)
                } else if (gesture.dragging) {
                    sendMouseMapped("drag", event.x, event.y, false, imgW, imgH)
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (twoFinger) {
                    twoFinger = false
                    twoTracker.end()
                    return true
                }
                panTracking = false
                when (gesture.onUp(event.x, event.y, event.eventTime)) {
                    GestureClassifier.Result.Click ->
                        sendMouseMapped("click", event.x, event.y, zoomed, imgW, imgH)
                    GestureClassifier.Result.DoubleClick ->
                        sendMouseMapped("double", event.x, event.y, zoomed, imgW, imgH)
                    GestureClassifier.Result.RightClick ->
                        sendMouseMapped("right", event.x, event.y, zoomed, imgW, imgH)
                    GestureClassifier.Result.DragEnd ->
                        // 拖动结束必须补发 up（钳制到图像边缘，防止黑边收尾时 Mac 按键卡住）；
                        // 缩放态的"拖动"是本地平移、从未发过 down，无需发
                        if (!zoomed) sendMouseMapped("up", event.x, event.y, false, imgW, imgH, coerce = true)
                    else -> {}
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                twoFinger = false
                twoTracker.end()
                panTracking = false
                gesture.cancel()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    // MARK: 手势 → 鼠标/滚动
    // 单指：单击/双击/长按右键/拖动 → 直接映射 Mac 鼠标指令；
    // 双指：捏合（指距变化为主）=缩放画面（本地）、同向平移（中点位移为主）=滚动 Mac 内容，
    //       一次手势内模式锁互斥（TwoFingerTracker）；
    // 缩放态单指拖动 = 平移画面（本地视口变换，不发给 Mac），点击仍发给 Mac，
    // 坐标经缩放逆变换映射。

    // 双指手势状态：twoTracker 判定模式；twoBaseZoom 记录手势开始时的画面缩放
    private val twoTracker = TwoFingerTracker()
    private var twoFinger = false
    private var twoBaseZoom = 1f
    private var panTracking = false
    private var panLastX = 0f
    private var panLastY = 0f
    // T77：DOWN 落在画面视图外（空白区）的整段手势吞掉，只做本地收键盘/清焦点
    private var blankGesture = false

    private fun width(): Int = videoPane.width
    private fun height(): Int = videoPane.height

    /** 触点是否落在画面视图矩形内（窗口坐标系；视频区外即工具栏/输入条/状态行等空白区）。 */
    private fun isInsideVideo(x: Float, y: Float): Boolean {
        val loc = IntArray(2).also { videoPane.getLocationInWindow(it) }
        return MouseMapper.insideRect(x, y, loc[0], loc[1], videoPane.width, videoPane.height)
    }

    /** 按（是否缩放态）映射坐标并发送鼠标指令；coerce=true 时图外触点钳到图像边缘。 */
    private fun sendMouseMapped(action: String, x: Float, y: Float,
                                zoomed: Boolean, imgW: Int, imgH: Int, coerce: Boolean = false) {
        val mapped = if (zoomed) {
            val (panX, panY) = videoPane.panOffset
            MouseMapper.normalizedZoomed(width(), height(), imgW, imgH,
                videoPane.zoomFactor.toDouble(), panX.toDouble(), panY.toDouble(),
                x, y, coerce)
        } else {
            MouseMapper.normalized(width(), height(), imgW, imgH, x, y, coerce)
        }
        val (nx, ny) = mapped ?: return
        // 连续拖动/移动无回执（省回执流量），离散 down/up/click/double/right 保留 ok 回执
        val continuous = action == "drag" || action == "move"
        enqueueInput(InputOp.Mouse(action, nx, ny, noAck = continuous))
    }

    // MARK: APK 自动更新（T46）

    /** hello-ack 携带可更新版本 → 与本机比较，显示顶部高亮横幅并弹一次确认框。 */
    private fun onApkInfo(ack: ServerResponse.HelloAck) {
        val installedCode = ApkUpdater.installedVersionCode(this)
        val code = ack.apkCode
        // T83：更新链路可观测——每次握手都记录下发内容与判定结果（随 AppLog 上报落盘 Mac）
        AppLog.i("Update", "收到更新信息：apkVersion=${ack.apkVersion ?: "-"} " +
            "apkCode=${code ?: "-"} apkPort=${ack.apkPort ?: "-"} apkUrl=${ack.apkUrl ?: "-"} " +
            "（已安装 code=$installedCode name=${ApkUpdater.installedVersionName(this)}）")
        if (code == null) {
            AppLog.i("Update", "Mac 未下发 APK 版本信息，跳过更新检查")
            return
        }
        if (code <= installedCode) {
            AppLog.i("Update", "无需更新：下发 code=$code <= 已安装 code=$installedCode")
            return
        }
        val resolvedUrl = ApkUpdateUrl.resolve(ack.apkUrl, ack.apkPort, app.settings.host)
        if (resolvedUrl == null) {
            AppLog.w("Update", "更新下载地址不可用（apkUrl=${ack.apkUrl ?: "-"} " +
                "apkPort=${ack.apkPort ?: "-"} host=${app.settings.host}）")
            return
        }
        AppLog.i("Update", "发现新版本 ${ack.apkVersion ?: "-"}（code=$code > $installedCode），" +
            "下载地址=$resolvedUrl")
        apkUpdate = ack
        updateBanner.text = getString(R.string.update_available, ack.apkVersion ?: "")
        updateBanner.visibility = View.VISIBLE
        // 每次连接只弹一次确认框；按钮常驻可点
        if (updatePromptShown || isFinishing) return
        updatePromptShown = true
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.update_found_title))
            .setMessage(getString(R.string.update_found_msg,
                ack.apkVersion ?: "", ApkUpdater.installedVersionName(this)))
            .setPositiveButton(getString(R.string.update_btn_now)) { _, _ -> startApkUpdate() }
            .setNegativeButton(getString(R.string.update_btn_later), null)
            .show()
    }

    /** 更新入口：解析下载地址（apkUrl 优先，否则本地分享 apkPort）；API<29 需先取存储权限。 */
    private fun startApkUpdate() {
        val ack = apkUpdate ?: return
        val url = ApkUpdateUrl.resolve(ack.apkUrl, ack.apkPort, app.settings.host) ?: return
        if (updateDownloading) return
        if (android.os.Build.VERSION.SDK_INT < 29 &&
            checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.WRITE_EXTERNAL_STORAGE), 300)
            return
        }
        updateDownloading = true
        updateBanner.isEnabled = false
        updateBanner.text = getString(R.string.update_downloading)
        AppLog.i("Update", "开始下载更新：version=${ack.apkVersion ?: "-"} url=$url")
        ApkUpdater.download(this, url, object : ApkUpdater.Callbacks {
            override fun onProgress(percent: Int) {
                updateBanner.text = getString(R.string.update_downloading_pct, percent)
            }
            override fun onDone(uri: android.net.Uri) {
                updateDownloading = false
                updateBanner.isEnabled = true
                updateBanner.text = getString(R.string.update_install_ready)
                pendingInstallUri = uri
                AppLog.i("Update", "新版本 APK 下载完成：uri=$uri，准备安装")
                toastMsg(getString(R.string.update_download_done))
                tryInstall()
            }
            override fun onError(message: String) {
                updateDownloading = false
                updateBanner.isEnabled = true
                updateBanner.text = getString(R.string.update_available, ack.apkVersion ?: "")
                AppLog.e("Update", "新版本 APK 下载失败：$message")
                toastMsg(getString(R.string.update_download_failed_fmt, message))
            }
        })
    }

    /** 拉起安装器；缺「安装未知应用」授权时先跳设置页，授权返回后在 onResume 重试一次。 */
    private fun tryInstall() {
        val uri = pendingInstallUri ?: return
        if (ApkUpdater.install(this, uri)) {
            pendingInstallUri = null
            updateBanner.visibility = View.GONE
        } else {
            awaitingInstallRetry = true
            toastMsg(getString(R.string.install_unknown_denied))
        }
    }

    // MARK: 文本发送

    private fun sendText() {
        val editor = activeEditor()
        val text = editor.text.toString()
        if (text.isEmpty()) return
        send(Requests.typeText(text, app.settings.voiceSubmit))
        editor.setText("")
        Toast.makeText(this, getString(R.string.sent_toast), Toast.LENGTH_SHORT).show()
    }

    /** 任意控制请求按不可合并边界入队（保持与手势流的先后顺序）。 */
    private fun send(bytes: ByteArray) = enqueueInput(InputOp.Raw(bytes))

    /** 入队并确保发送线程上有一次待执行的批量写出（同一时刻只排一个 flush，保持 FIFO）。 */
    private fun enqueueInput(op: InputOp) {
        var schedule = false
        synchronized(inputScheduleLock) {
            inputCoalescer.add(op)
            if (!inputFlushScheduled) {
                inputFlushScheduled = true
                schedule = true
            }
        }
        if (schedule) {
            try {
                sendExecutor.execute { flushInputs() }
            } catch (_: java.util.concurrent.RejectedExecutionException) {
                synchronized(inputScheduleLock) { inputFlushScheduled = false }
            }
        }
    }

    /** 发送线程：取走合并后的整批请求，一次写出；失败仍按原样弹 Snackbar。 */
    private fun flushInputs() {
        val ops = synchronized(inputScheduleLock) {
            val drained = inputCoalescer.drain()
            inputFlushScheduled = false
            drained
        }
        if (ops.isEmpty()) return
        try {
            val connection = app.connection ?: return
            val requests = ops.map { it.encode() }
            if (requests.size == 1) {
                connection.send(requests[0])
            } else {
                connection.sendBatch(requests)
            }
        } catch (e: Exception) {
            // T66：发送失败 Snackbar（可滑动关闭，样式随 M3 主题）
            handler.post { if (!isFinishing) Snackbar.make(rootFrame,
                getString(R.string.send_failed_fmt, e.message), Snackbar.LENGTH_LONG).show() }
        }
    }

    // MARK: 窗口列表

    private fun showWindowsDialog(list: List<com.macscreen.core.WindowInfo>) {
        handler.post {
            if (isFinishing) return@post
            if (list.isEmpty()) {
                Toast.makeText(this, getString(R.string.no_windows), Toast.LENGTH_SHORT).show()
                return@post
            }
            // T66 M3：BottomSheet 列表（此前 AlertDialog）——48dp 行高、语义色文字、下滑关闭
            val sheet = BottomSheetDialog(this)
            val container = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(8), dp(8), dp(8), dp(16))
            }
            container.addView(TextView(this).apply {
                text = getString(R.string.win_dialog_title)
                textSize = 16f
                setTextColor(UiTheme.text(this@ScreenActivity))
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setPadding(dp(12), dp(12), dp(12), dp(8))
            })
            val ripple = TypedValue().also {
                theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true)
            }
            list.forEach { w ->
                // 只显示窗口标题（无标题回退应用名）；标题可能是长命令行，限 2 行省略
                val title = (if (w.title.isNotBlank()) w.title else w.appName)
                    .ifBlank { getString(R.string.untitled) }
                container.addView(TextView(this).apply {
                    text = title
                    textSize = 15f
                    maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setTextColor(UiTheme.text(this@ScreenActivity))
                    gravity = Gravity.CENTER_VERTICAL
                    minHeight = dp(48)                       // M3 列表行触控目标
                    setBackgroundResource(ripple.resourceId)
                    setPadding(dp(16), dp(10), dp(16), dp(10))
                    setOnClickListener {
                        send(Requests.activateWindow(w.id))
                        sheet.dismiss()
                    }
                })
            }
            sheet.setContentView(container)
            sheet.show()
        }
    }

    // MARK: 语音

    /** 语音输入开关（工具栏话筒/长按文本框/录音层点击结束）。 */
    private fun toggleVoice() {
        if (recording) stopVoice() else startVoice()
    }

    /** 开始语音识别。返回是否真正开始；失败路径均已给出提示且不显示覆盖层。 */
    private fun startVoice(): Boolean {
        if (recording) {
            toastMsg(getString(R.string.prev_recording))
            return false
        }
        cancelVoiceFailsafe()
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            pendingVoiceStart = true
            // 曾被拒绝（含「不再询问」，系统不再弹授权窗）：给提示 + 跳权限设置按钮
            if (shouldShowRequestPermissionRationale(android.Manifest.permission.RECORD_AUDIO)) {
                showMicPermissionDialog()
            } else {
                requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), 200)
            }
            return false
        }
        val mode = app.settings.voiceMode
        if (mode == VoiceMode.BUILTIN || mode == VoiceMode.LOCAL_MODEL) {
            // T53：诊断门禁仅拦「未指定引擎的通用适配器」——小米适配器与显式指定引擎
            // 都自带按组件绑定的兜底，严格诊断（与 isRecognitionAvailable 同源）会误拦
            if (app.voiceAdapterKind != VoiceAdapterKind.XIAOMI &&
                app.settings.builtinEnginePkg.isBlank()) {
                // 环境诊断：无识别服务/未设默认/组件被禁用都会在此拦截并给出针对性指导
                val env = VoiceDiagnoser.diagnose(this)
                if (!env.usable) {
                    showVoiceGuideDialog(env)
                    return false
                }
            }
            syncVoiceButtons()
            voiceRecognizer?.destroy()
            // T62：识别语言跟随当前界面语言；小米适配器中文变体统一 zh-CN（MiBrain 支持最好）
            val config = SpeechRecognitionConfig.forMode(mode,
                app.settings.builtinEnginePkg, app.settings.localModelTag,
                uiLocale = AppLocale.effective(this),
                unifyChineseToZhCn = app.voiceAdapterKind == VoiceAdapterKind.XIAOMI)
            AppLog.i("Voice", "启动语音：mode=${mode.storageValue} " +
                "adapter=${app.voiceAdapterKind.label()} engine=${config.enginePkg.ifBlank { "-" }} " +
                "lang=${config.languageTag.ifBlank { "-" }}")
            val recognizer = VoiceRecognizerFactory.create(this, app.voiceAdapterKind, config)
            // T56：识别器报权限不足时弹跳转引导（不只 toast）——本应用缺麦克风权限走
            // 现有「去权限设置」；本应用权限正常则是引擎应用被 ROM 撤了权限，跳引擎设置
            (recognizer as? SpeechRecognizerAdapter)?.let { adapter ->
                adapter.onPermissionError = {
                    runOnUiThread {
                        AppLog.w("Voice", "识别器权限不足（bound=${adapter.boundEnginePkg ?: "-"}）")
                        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                            == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                            showEngineMicPermissionDialog(adapter.boundEnginePkg)
                        } else {
                            showMicPermissionDialog()
                        }
                    }
                }
            }
            voiceRecognizer = recognizer
            // T76：流式被引擎拒绝自动回退重跑时，覆盖层提示不能还停留在「可长段连续说话」
            // （T65 文案）——实际会话已落进引擎弹窗的 5 秒收音硬限；切回界面式倒计时引导，
            // 回退到服务式（无弹窗）则保持「点按结束」文案。
            (recognizer as? StreamingVoiceRecognizer)?.onFallback = { popup ->
                runOnUiThread {
                    voiceOverlayHint.text = getString(
                        if (popup) R.string.voice_overlay_hint_activity
                        else R.string.voice_overlay_hint)
                    if (popup) speakCountdown.start()
                }
            }
            recognizer.start { text -> onVoiceResult(text) }
            recording = true
            voiceStartedAt = SystemClock.elapsedRealtime()
            setVoiceOverlay(true)
            // T61：界面式识别的收音窗口由引擎控制（5 秒硬限、检测到停顿才回结果），
            // 用倒计时引导「数到 0 就停」，确保在超时前拿到结果；
            // T65：流式识别无弹窗无硬限，提示可长段连续说话；服务式仍是用户点按结束
            when (recognizer) {
                is ActivityVoiceRecognizer -> {
                    voiceOverlayHint.text = getString(R.string.voice_overlay_hint_activity)
                    speakCountdown.start()
                }
                is StreamingVoiceRecognizer ->
                    voiceOverlayHint.text = getString(R.string.voice_overlay_hint_streaming)
            }
            return true
        }
        // 云端 / 本地大模型（T59）：转写端点配置不完整时提前拦截（否则录完才报错，用户以为没反应）
        if (mode == VoiceMode.CLOUD) {
            if (app.settings.cloudUrl.isBlank()) {
                toastMsg(getString(R.string.cloud_not_configured))
                return false
            }
        } else if (app.settings.localLlmUrl.isBlank()) {
            toastMsg(getString(R.string.llm_not_configured))
            return false
        }
        val minBuf = AudioRecord.getMinBufferSize(WavEncoder.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) {
            toastMsg(getString(R.string.record_fail))
            return false
        }
        val audio = AudioRecord(MediaRecorder.AudioSource.MIC, WavEncoder.SAMPLE_RATE,
                                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                                maxOf(minBuf, 16384))
        if (audio.state != AudioRecord.STATE_INITIALIZED) {
            toastMsg(getString(R.string.record_init_fail))
            audio.release()
            return false
        }
        syncVoiceButtons()
        recorder = audio
        recording = true
        voiceStartedAt = SystemClock.elapsedRealtime()
        setVoiceOverlay(true)
        recordThread = Thread {
            val buffer = ShortArray(3200)   // 100ms
            val collected = mutableListOf<ShortArray>()
            audio.startRecording()
            while (recording) {
                val n = audio.read(buffer, 0, buffer.size)
                if (n > 0) collected.add(buffer.copyOf(n))
                // 上限 180 秒（T65 长语音：与流式识别会话上限一致）
                if (collected.sumOf { it.size } > WavEncoder.SAMPLE_RATE * 180) break
            }
            audio.stop()
            audio.release()
            recorder = null
            val pcm = ShortArray(collected.sumOf { it.size })
            var offset = 0
            for (chunk in collected) {
                chunk.copyInto(pcm, offset)
                offset += chunk.size
            }
            val wav = WavEncoder.encode(pcm)
            try {
                // 云端走 OpenAI 兼容转写接口（T62：识别语言跟随界面语言）；本地大模型（T59）走
                // 本机 OpenAI 兼容 chat/completions（模型名空则自动探测，指令按界面语言传入）
                val text = if (mode == VoiceMode.CLOUD) {
                    CloudTranscriber(app.settings.cloudTranscriberConfig(
                        SpeechLanguage.iso(AppLocale.effective(this))),
                        com.macscreen.client.HttpPosterImpl()).transcribe(wav)
                } else {
                    LocalLlmTranscriber(
                        LocalLlmTranscriberConfig(app.settings.localLlmUrl,
                            app.settings.localLlmModel, prompt = getString(R.string.llm_prompt)),
                        com.macscreen.client.HttpPosterImpl()).transcribe(wav)
                }
                handler.post { onVoiceResult(text) }
            } catch (e: Exception) {
                AppLog.w("Voice", "转写失败：mode=${mode.storageValue} ${e.message}")
                handler.post {
                    // T62：按结构化错误码本地化
                    toastMsg(getString(R.string.cloud_fail_fmt, ErrorTexts.transcribe(this@ScreenActivity, e)))
                    syncVoiceButtons()
                }
            }
        }.also { it.start() }
        return true
    }

    private fun stopVoice() {
        val heldMs = SystemClock.elapsedRealtime() - voiceStartedAt
        recording = false
        setVoiceOverlay(false)
        syncVoiceButtons()
        // 误触保护：开始后极快结束录不到有效内容
        if (heldMs < 400) toastMsg(getString(R.string.voice_too_short))
        val stopMode = app.settings.voiceMode
        if (stopMode == VoiceMode.BUILTIN || stopMode == VoiceMode.LOCAL_MODEL) {
            // 云端/本地大模型是录音线程模式，不走识别器停止路径
            voiceRecognizer?.stop()
            // 厂商 ROM 兜底：8 秒内没有结果/错误回调就销毁 recognizer 并提示，
            // 避免状态卡死导致话筒"按了没反应"
            cancelVoiceFailsafe()
            voiceTimeoutTask = Runnable {
                voiceRecognizer?.destroy()
                voiceRecognizer = null
                toastMsg(getString(R.string.voice_no_result_fallback))
            }.also { handler.postDelayed(it, 8000) }
        }
        // 云端录音线程在 recording=false 后自行收尾并回调结果，不在主线程 join
    }

    private fun cancelVoiceFailsafe() {
        voiceTimeoutTask?.let { handler.removeCallbacks(it) }
        voiceTimeoutTask = null
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 200 && pendingVoiceStart) {
            pendingVoiceStart = false
            if (grantResults.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                startVoice()
            } else {
                // 拒绝授权：弹提示 + 「去权限设置」按钮（「不再询问」时这是唯一入口）
                showMicPermissionDialog()
                syncVoiceButtons()
            }
        }
        // T46：存储权限（API<29 写公共下载目录）
        if (requestCode == 300) {
            if (grantResults.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                startApkUpdate()
            } else {
                toastMsg(getString(R.string.storage_permission_needed))
            }
        }
    }

    /** 麦克风权限引导对话框（T53）：提示 + 「去权限设置」跳本应用系统设置页。 */
    private fun showMicPermissionDialog() {
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.mic_perm_title))
            .setMessage(getString(R.string.mic_perm_msg))
            .setPositiveButton(getString(R.string.btn_open_app_settings)) { _, _ ->
                runCatching { startActivity(VoiceEngines.appPermissionSettings(this)) }
                    .onFailure { toastMsg(getString(R.string.open_settings_fail)) }
            }
            .setNegativeButton(getString(R.string.action_ok), null)
            .create()
        if (!isFinishing) dialog.show()
    }

    /** 语音引擎侧缺麦克风权限（T56）：引擎应用没有 RECORD_AUDIO 时识别必败，
     *  跳该引擎包名的系统应用详情页开启麦克风。 */
    private fun showEngineMicPermissionDialog(enginePkg: String?) {
        val engineName = enginePkg ?: getString(R.string.engine_label_default)
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.voice_engine_mic_title))
            .setMessage(getString(R.string.voice_engine_mic_msg, engineName))
            .setPositiveButton(getString(R.string.btn_open_engine_settings)) { _, _ ->
                runCatching { startActivity(VoiceEngines.appPermissionSettings(this, enginePkg ?: packageName)) }
                    .onFailure { toastMsg(getString(R.string.open_settings_fail)) }
            }
            .setNegativeButton(getString(R.string.action_ok), null)
            .create()
        if (!isFinishing) dialog.show()
    }

    /** 本地识别环境不可用时的诊断对话框：诊断详情 + 指导 + 「去处理」/「改用云端」。 */
    private fun showVoiceGuideDialog(env: VoiceEnv) {
        val body = "${env.detail}\n\n${env.guidance}"
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.local_unavailable_title))
            .setMessage(body)
            .setPositiveButton(getString(R.string.action_ok), null)
        if (env.fixIntent != null && env.fixLabel != null) {
            dialog.setNeutralButton(env.fixLabel) { _, _ ->
                runCatching { startActivity(env.fixIntent) }
                    .onFailure { toastMsg(getString(R.string.open_settings_fail)) }
            }
        }
        dialog.setNegativeButton(getString(R.string.action_use_cloud)) { _, _ ->
            runCatching { startActivity(android.content.Intent(this, SettingsActivity::class.java)) }
                .onFailure { toastMsg(getString(R.string.open_voice_settings_fail)) }
        }
        if (!isFinishing) dialog.show()
    }

    /** 语音识别完成 → 插入当前活动编辑框光标处（多行模式插到多行框），用户可编辑后手动发送。 */
    fun onVoiceResult(text: String) {
        recording = false
        syncVoiceButtons()
        setVoiceOverlay(false)
        cancelVoiceFailsafe()
        // 空结果时区分「没说话」与「说太久被引擎截断」（界面式/流式回退到界面式能判定），
        // 要在 destroy 前读
        val outcome = when (val r = voiceRecognizer) {
            is ActivityVoiceRecognizer -> r.lastOutcome
            is StreamingVoiceRecognizer -> r.lastOutcome
            else -> null
        }
        val truncated = outcome == ActivityVoiceOutcome.TIMEOUT
        voiceRecognizer?.destroy()
        voiceRecognizer = null
        if (text.isBlank()) {
            toastMsg(getString(if (truncated) R.string.voice_timeout_hint else R.string.no_voice_result))
            return
        }
        // T65：长语音结果超过阈值 → 先进多行编辑界面再插入（可校对/续写后发送）；
        // 短结果维持插入光标处（单行框 >3 行自动弹多行的 TextWatcher 仍兜底）
        val editor = activeEditor()
        if (editor === inputEdit && editPane.visibility != View.VISIBLE &&
            text.length >= VOICE_LONG_TEXT_CHARS
        ) {
            openMultiline()
            insertAtCursor(multilineEdit, text)
        } else {
            insertAtCursor(editor, text)
        }
    }

    private fun toastMsg(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacks(logFlushTask)
        recording = false
        handler.removeCallbacks(pingTask)
        if (this::speakCountdown.isInitialized) speakCountdown.stop()
        voiceRecognizer?.destroy()
        voiceRecognizer = null
        synchronized(inputScheduleLock) { inputCoalescer.clear() }
        sendExecutor.shutdownNow()
        try { app.connection?.close() } catch (_: Exception) {}
        app.connection = null
    }
}

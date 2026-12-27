package com.macscreen.client

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextWatcher
import android.view.Gravity
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.radiobutton.MaterialRadioButton
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.macscreen.core.voice.CloudTranscriber
import com.macscreen.core.voice.CloudTranscriberConfig
import com.macscreen.core.voice.LocalLlmTranscriber
import com.macscreen.core.voice.LocalLlmTranscriberConfig
import com.macscreen.core.voice.SpeechLanguage
import com.macscreen.core.voice.VoiceAdapterKind
import com.macscreen.core.voice.VoiceMode
import com.macscreen.core.voice.WavEncoder

/**
 * 设置页（T66 Material 3）：语音模式（内置语音识别/本地识别模型/云端转写/本地大模型 API）、
 * 输入行为、语言与外观三张分组卡片；**全部选项即改即生效**（无「保存」按钮，对齐 iOS 与
 * interaction.md §8.6）：字段改动直接写入 ClientAppSettings，投屏页/语音测试读到的即是最新值。
 */
class SettingsActivity : BaseActivity() {

    private lateinit var app: ClientApp
    private lateinit var engineGroup: RadioGroup
    private lateinit var builtinRadio: MaterialRadioButton
    private lateinit var localModelRadio: MaterialRadioButton
    private lateinit var cloudRadio: MaterialRadioButton
    private lateinit var localLlmRadio: MaterialRadioButton
    private var builtinForm: LinearLayout? = null   // 引擎下拉（检测到多引擎时才有）
    private var engineMenu: MaterialAutoCompleteTextView? = null
    private lateinit var localModelForm: LinearLayout
    private lateinit var modelMenu: MaterialAutoCompleteTextView
    private lateinit var modelHint: TextView
    private lateinit var cloudForm: LinearLayout
    private lateinit var urlEdit: EditText
    private lateinit var keyEdit: EditText
    private lateinit var modelEdit: EditText
    private lateinit var styleGroup: RadioGroup
    private lateinit var openaiRadio: MaterialRadioButton
    private lateinit var rawRadio: MaterialRadioButton
    // T59 本地大模型 API（OpenAI 兼容本地端点）
    private lateinit var localLlmForm: LinearLayout
    private lateinit var llmUrlEdit: EditText
    private lateinit var llmModelMenu: MaterialAutoCompleteTextView
    private lateinit var llmProbeBtn: MaterialButton
    private lateinit var llmHint: TextView
    private var llmModels: List<String> = emptyList()
    private var selectedLlmModel = ""
    private var llmProbeThread: Thread? = null
    private lateinit var voiceSubmitSwitch: MaterialSwitch
    private lateinit var debugLogSwitch: MaterialSwitch

    private var engines: List<VoiceEngines.Engine> = emptyList()
    private var models: List<LocalModel> = emptyList()
    private var selectedEnginePkg = ""
    private var selectedModelTag = ""

    // T57 语音测试：按当前配置实测一次识别（T66 起表单即存储，二者恒等）
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var testBtn: MaterialButton
    private var testRecognizer: com.macscreen.core.voice.VoiceRecognizer? = null
    private var testRecording = false          // 云端模式：录音线程循环开关
    private var testActive = false             // 测试进行中（防 failsafe 与迟到回调双触发）
    private var testThread: Thread? = null
    private var testFailsafe: Runnable? = null // 无结果/错误回调兜底
    /** T61：界面式识别测试时的说话倒计时（引擎弹窗弹出后顶部数 3→1，数到 0 就停） */
    private lateinit var speakCountdown: SpeakCountdown

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = application as ClientApp
        buildUi()
        load()
        loadLocalModels()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun label(text: String, size: Float = 15f, bold: Boolean = false, secondary: Boolean = false): TextView =
        TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(if (secondary) UiTheme.textSecondary(this@SettingsActivity)
                         else UiTheme.text(this@SettingsActivity))
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        }

    /** OutlinedBox 文本框（M3 规范外观）：返回 (容器, 输入框)。 */
    private fun textField(hintRes: Int): Pair<TextInputLayout, TextInputEditText> {
        val layout = TextInputLayout(this)
        layout.boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
        layout.hint = getString(hintRes)
        val edit = TextInputEditText(this)
        layout.addView(edit, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return layout to edit
    }

    /** ExposedDropdownMenu 下拉（M3 规范）：返回 (容器, 菜单控件)。 */
    private fun dropdown(): Pair<TextInputLayout, MaterialAutoCompleteTextView> {
        // material 无 exposedDropdownMenuStyle attr，用 M3 主题映射到
        // OutlinedBox.ExposedDropdownMenu 的 textInputOutlinedExposedDropdownMenuStyle。
        val layout = TextInputLayout(this, null,
            com.google.android.material.R.attr.textInputOutlinedExposedDropdownMenuStyle)
        val menu = MaterialAutoCompleteTextView(this)
        menu.inputType = 0   // 只允许从列表选择，不弹键盘
        layout.addView(menu, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return layout to menu
    }

    /** 分组卡片（M3 filled card）：加入容器并返回卡片内部的内容布局。 */
    private fun groupCard(titleRes: Int, container: LinearLayout): LinearLayout {
        val card = MaterialCardView(this, null,
            com.google.android.material.R.attr.materialCardViewFilledStyle)
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        inner.addView(label(getString(titleRes), 14f, bold = true).apply {
            setPadding(dp(4), 0, dp(4), dp(6))
        })
        card.addView(inner)
        container.addView(card, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(0, dp(12), 0, 0)
        })
        return inner
    }

    /** tonal 次要按钮（M3）。 */
    private fun tonalButton(textRes: Int, onClick: () -> Unit): MaterialButton =
        MaterialButton(this, null,
            com.google.android.material.R.attr.materialButtonTonalStyle).apply {
            text = getString(textRes)
            isAllCaps = false
            setOnClickListener { onClick() }
        }

    private fun buildUi() {
        val toolbar = MaterialToolbar(this).apply {
            title = getString(R.string.settings_title)
            navigationIcon = getDrawable(R.drawable.ic_back)?.mutate()?.apply {
                setTint(UiTheme.text(this@SettingsActivity))
            }
            setNavigationOnClickListener { finish() }
        }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        installSystemBarInsets(root)   // T66 edge-to-edge：状态栏/导航栏避让
        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(24))
        }

        content.addView(label(getString(R.string.settings_desc), 13f, secondary = true).apply {
            setPadding(dp(4), dp(4), dp(4), dp(4))
        })

        // T53：麦克风权限检查——语音功能的前置条件，缺失时置顶警告 + 跳权限设置按钮
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
            != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            content.addView(label(getString(R.string.mic_settings_warning), 13f,
                secondary = false).apply {
                setTextColor(UiTheme.error(this@SettingsActivity))
                setPadding(dp(4), dp(4), dp(4), dp(4))
            })
            content.addView(tonalButton(R.string.btn_grant_mic) {
                runCatching { startActivity(VoiceEngines.appPermissionSettings(this@SettingsActivity)) }
                    .onFailure { Toast.makeText(this@SettingsActivity,
                        getString(R.string.open_settings_fail), Toast.LENGTH_SHORT).show() }
            }, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }

        // ── 卡片 1：语音模式（T53 三选一 + T59 本地大模型） ──
        val voiceCard = groupCard(R.string.settings_group_voice, content)

        engineGroup = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        builtinRadio = MaterialRadioButton(this).apply {
            text = getString(R.string.engine_builtin_fmt,
                VoiceEngines.effectiveLabel(this@SettingsActivity, app.settings.builtinEnginePkg)
                    ?: getString(R.string.engine_label_default))
        }
        localModelRadio = MaterialRadioButton(this).apply { text = getString(R.string.engine_local) }
        cloudRadio = MaterialRadioButton(this).apply { text = getString(R.string.engine_cloud) }
        localLlmRadio = MaterialRadioButton(this).apply { text = getString(R.string.engine_local_llm) }
        engineGroup.addView(builtinRadio)
        engineGroup.addView(localModelRadio)
        engineGroup.addView(cloudRadio)
        engineGroup.addView(localLlmRadio)
        voiceCard.addView(engineGroup)

        // 引擎下拉框：本机检测到多个 RecognitionService 提供者时才显示
        engines = VoiceEngines.list(this).filter { it.enabled }
        if (engines.size > 1) {
            builtinForm = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            builtinForm!!.addView(label(getString(R.string.engine_spinner_label), 12f, secondary = true)
                .apply { setPadding(dp(16), dp(2), 0, dp(2)) })
            val (layout, menu) = dropdown()
            engineMenu = menu
            menu.setSimpleItems((listOf(getString(R.string.engine_system_default)) + engines.map {
                it.label + if (it.isDefault) getString(R.string.engine_default_tag) else ""
            }).toTypedArray())
            // 第 0 项 = 系统默认引擎（不显式绑定）；其后与本机引擎一一对应
            menu.setOnItemClickListener { _, _, position, _ ->
                selectedEnginePkg = if (position <= 0) ""
                else engines.getOrNull(position - 1)?.pkg ?: ""
                app.settings.builtinEnginePkg = selectedEnginePkg   // 即改即生效
                // 顶部单选文案跟随所选引擎
                builtinRadio.text = getString(R.string.engine_builtin_fmt,
                    VoiceEngines.effectiveLabel(this@SettingsActivity, selectedEnginePkg)
                        ?: getString(R.string.engine_label_default))
            }
            builtinForm!!.addView(layout, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                setMargins(dp(20), 0, dp(20), dp(4))
            })
            voiceCard.addView(builtinForm, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }

        // 本地识别模型下拉框：枚举本机离线识别模型（API 33+ 支持性查询，异步刷新）
        localModelForm = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        localModelForm.addView(label(getString(R.string.model_spinner_label), 12f, secondary = true)
            .apply { setPadding(dp(16), dp(2), 0, dp(2)) })
        models = listOf(LocalModel(VoiceModelCatalog.FOLLOW_SYSTEM,
            getString(R.string.model_follow_system), true))
        val (modelLayout, menu) = dropdown()
        modelMenu = menu
        menu.setOnItemClickListener { _, _, position, _ ->
            selectedModelTag = models.getOrNull(position)?.languageTag
                ?: VoiceModelCatalog.FOLLOW_SYSTEM
            app.settings.localModelTag = selectedModelTag   // 即改即生效
        }
        localModelForm.addView(modelLayout, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(dp(20), 0, dp(20), 0)
        })
        modelHint = label("", 12f, secondary = true).apply { setPadding(dp(20), dp(2), dp(20), dp(8)) }
        localModelForm.addView(modelHint)
        refreshModelSpinner()
        voiceCard.addView(localModelForm, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        cloudForm = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), 0, dp(8), 0)
        }
        val (urlLayout, urlBox) = textField(R.string.hint_api_url)
        val (keyLayout, keyBox) = textField(R.string.hint_api_key)
        val (modelLayout2, modelBuilder) = textField(R.string.hint_model)
        urlEdit = urlBox
        keyEdit = keyBox.apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        modelEdit = modelBuilder
        cloudForm.addView(urlLayout)
        cloudForm.addView(keyLayout, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(0, dp(4), 0, 0)
        })
        cloudForm.addView(modelLayout2, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(0, dp(4), 0, dp(4))
        })
        styleGroup = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        openaiRadio = MaterialRadioButton(this).apply { text = getString(R.string.style_openai) }
        rawRadio = MaterialRadioButton(this).apply { text = getString(R.string.style_raw) }
        styleGroup.addView(openaiRadio)
        styleGroup.addView(rawRadio)
        cloudForm.addView(label(getString(R.string.api_style), 12f, secondary = true)
            .apply { setPadding(dp(4), 0, 0, dp(2)) })
        cloudForm.addView(styleGroup)
        voiceCard.addView(cloudForm, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // T59：本地大模型 API 模式——OpenAI 兼容本地端点（Google AI Edge Gallery Edge
        // Server / Ollama 等，协议约定不绑定厂商）：服务地址 + 「检测模型」探测 + 模型下拉
        localLlmForm = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), 0, dp(8), 0)
        }
        val (llmUrlLayout, llmUrlBox) = textField(R.string.llm_url_hint)
        llmUrlEdit = llmUrlBox.apply {
            // 单行 URL 不换行；输入法回车收起键盘
            inputType = android.text.InputType.TYPE_TEXT_VARIATION_URI or
                android.text.InputType.TYPE_CLASS_TEXT
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
        }
        localLlmForm.addView(llmUrlLayout)
        llmProbeBtn = tonalButton(R.string.llm_probe_btn) { probeLocalLlm() }
        localLlmForm.addView(llmProbeBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(0, dp(4), 0, dp(4))
        })
        val (llmLayout, llmMenu) = dropdown()
        llmModelMenu = llmMenu
        llmMenu.setOnItemClickListener { _, _, position, _ ->
            selectedLlmModel = llmModels.getOrNull(position) ?: ""
            app.settings.localLlmModel = selectedLlmModel   // 即改即生效
        }
        localLlmForm.addView(llmLayout, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        llmHint = label("", 12f, secondary = true).apply { setPadding(dp(4), dp(2), 0, dp(8)) }
        localLlmForm.addView(llmHint)
        refreshLlmSpinner()
        voiceCard.addView(localLlmForm, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        engineGroup.setOnCheckedChangeListener { _, _ ->
            syncForms()
            app.settings.voiceMode = when {   // 即改即生效
                cloudRadio.isChecked -> VoiceMode.CLOUD
                localModelRadio.isChecked -> VoiceMode.LOCAL_MODEL
                localLlmRadio.isChecked -> VoiceMode.LOCAL_LLM
                else -> VoiceMode.BUILTIN
            }
        }
        styleGroup.setOnCheckedChangeListener { _, _ ->
            app.settings.cloudStyle = if (rawRadio.isChecked) "raw" else "openai"
        }
        // 文本字段改动即写入存储（SharedPreferences 幂等小写入，逐键安全）
        bindSaveOnChanged(urlEdit) { app.settings.cloudUrl = it }
        bindSaveOnChanged(keyEdit) { app.settings.cloudApiKey = it }
        bindSaveOnChanged(modelEdit) { app.settings.cloudModel = it }
        bindSaveOnChanged(llmUrlEdit) { app.settings.localLlmUrl = it }

        // T52：本地适配器按 ROM 画像在启动时选定，展示实际生效的适配器与系统画像
        // （T62：适配器显示名随界面语言走，core 的 label() 仅用于日志）
        val adapterName = when (app.voiceAdapterKind) {
            VoiceAdapterKind.XIAOMI -> getString(R.string.adapter_xiaomi)
            VoiceAdapterKind.GENERIC -> getString(R.string.adapter_generic)
        }
        voiceCard.addView(label(getString(R.string.voice_adapter_fmt, adapterName, app.romProfile.summary()),
            12f, secondary = true).apply { setPadding(dp(16), dp(6), 0, dp(2)) })
        // 动态诊断：本机识别服务能力发现（有无服务/默认服务/启用状态），替代静态提示
        val env = VoiceDiagnoser.diagnose(this)
        voiceCard.addView(label("${env.summary}\n${env.guidance}", 12f, secondary = true)
            .apply { setPadding(dp(16), dp(2), dp(4), dp(8)) })

        // T57：语音测试——按当前配置实测一次，结果弹窗展示（tonal 次要按钮）
        testBtn = tonalButton(R.string.test_voice) { toggleVoiceTest() }
        voiceCard.addView(testBtn, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // ── 卡片 2：输入行为 ──
        val inputCard = groupCard(R.string.settings_group_input, content)
        voiceSubmitSwitch = MaterialSwitch(this).apply {
            text = getString(R.string.submit_auto_return)
            setOnCheckedChangeListener { _, checked -> app.settings.voiceSubmit = checked }
        }
        inputCard.addView(voiceSubmitSwitch)
        // T55：调试日志上报开关（连接期间把手机日志批量发到电脑端 logs/phone-logs/）
        debugLogSwitch = MaterialSwitch(this).apply {
            text = getString(R.string.debug_log_upload)
            setOnCheckedChangeListener { _, checked -> app.settings.debugLogUpload = checked }
        }
        inputCard.addView(debugLogSwitch)

        // ── 卡片 3：语言与外观（T62） ──
        // 语音识别语言跟随界面语言（见 SpeechLanguage），因此切语言同时切换识别语言。
        val appearanceCard = groupCard(R.string.settings_group_appearance, content)
        appearanceCard.addView(dropdownRow(getString(R.string.language_label), buildLanguageMenu()))
        appearanceCard.addView(label(getString(R.string.voice_lang_note), 12f, secondary = true)
            .apply { setPadding(dp(16), dp(2), 0, dp(4)) })
        appearanceCard.addView(dropdownRow(getString(R.string.night_label), buildNightMenu()))

        scroll.addView(content, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(toolbar, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        speakCountdown = SpeakCountdown(this)
    }

    /** EditText 文本改动即写存储（SharedPreferences 写入幂等且轻，逐键安全）。 */
    private fun bindSaveOnChanged(edit: EditText, save: (String) -> Unit) {
        edit.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: android.text.Editable?) {
                save(s?.toString()?.trim() ?: "")
            }
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, e: Int) {}
        })
    }

    /** 按选中的语音模式显隐各自的下拉框/表单。 */
    private fun syncForms() {
        builtinForm?.visibility =
            if (builtinRadio.isChecked) android.view.View.VISIBLE else android.view.View.GONE
        localModelForm.visibility =
            if (localModelRadio.isChecked) android.view.View.VISIBLE else android.view.View.GONE
        cloudForm.visibility =
            if (cloudRadio.isChecked) android.view.View.VISIBLE else android.view.View.GONE
        localLlmForm.visibility =
            if (localLlmRadio.isChecked) android.view.View.VISIBLE else android.view.View.GONE
    }

    // ---- T62 语言与外观 ----

    /**
     * 「标签 + 下拉」一行。field 必须是 [dropdown] 返回的 TextInputLayout 外壳（menu 已在其内），
     * 直接 addView 裸 menu 会因 child 已有 parent 崩溃（T69 修正）。
     */
    private fun dropdownRow(labelText: String, field: TextInputLayout): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(4), dp(4), dp(4))
            addView(label(labelText, 14f),
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(field, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(dp(12), 0, 0, 0)
            })
        }

    /** 语言下拉：跟随系统 / 简体中文 / English（与 core AppLanguage.SUPPORTED、locales_config 一致）。 */
    private fun buildLanguageMenu(): TextInputLayout {
        val options = AppLocale.languageOptions(this)
        val tags = options.map { it.first }
        val (layout, menu) = dropdown()
        menu.setSimpleItems(options.map { it.second }.toTypedArray())
        val currentIdx = tags.indexOf(AppLocale.currentLanguage(this)).coerceAtLeast(0)
        menu.setText(options.getOrNull(currentIdx)?.second ?: "", false)
        // 用户真实选择且与当前语言不同才切换；API 33+ 由系统重建页面
        menu.setOnItemClickListener { _, _, position, _ ->
            val tag = tags.getOrNull(position) ?: return@setOnItemClickListener
            if (tag != AppLocale.currentLanguage(this@SettingsActivity)) {
                AppLocale.setLanguage(this@SettingsActivity, tag)
                // API 33+ 由系统应用语言并自动重建页面；更低版本这里手动重建
                if (Build.VERSION.SDK_INT < 33) recreate()
            }
        }
        return layout
    }

    /** 深色模式下拉：跟随系统 / 浅色 / 深色。 */
    private fun buildNightMenu(): TextInputLayout {
        val options = AppLocale.nightOptions(this)
        val modes = options.map { it.first }
        val (layout, menu) = dropdown()
        menu.setSimpleItems(options.map { it.second }.toTypedArray())
        val currentIdx = modes.indexOf(AppLocale.currentNight(this)).coerceAtLeast(0)
        menu.setText(options.getOrNull(currentIdx)?.second ?: "", false)
        // 深色渲染由 AppCompatDelegate 全局应用（AppLocale.setNight 同步设置，delegate 自动
        // 重建受影响页面，无需手动 recreate）
        menu.setOnItemClickListener { _, _, position, _ ->
            val mode = modes.getOrNull(position) ?: return@setOnItemClickListener
            if (mode != AppLocale.currentNight(this@SettingsActivity)) {
                AppLocale.setNight(this@SettingsActivity, mode)
            }
        }
        return layout
    }

    /** T59：探测本地大模型服务 /v1/models，刷新模型下拉与提示（后台线程，快速失败）。 */
    private fun probeLocalLlm() {
        val baseUrl = llmUrlEdit.text.toString().trim()
        if (baseUrl.isEmpty()) {
            llmHint.text = getString(R.string.llm_probe_empty_url)
            return
        }
        llmHint.text = getString(R.string.llm_probe_detecting)
        llmProbeBtn.isEnabled = false
        llmProbeThread = Thread {
            val result = runCatching {
                LocalLlmTranscriber.listModels(HttpPosterImpl(), baseUrl)
            }
            runOnUiThread {
                llmProbeBtn.isEnabled = true
                result.onSuccess { probed ->
                    llmModels = probed
                    refreshLlmSpinner()
                    llmHint.text = if (probed.isEmpty()) getString(R.string.llm_probe_empty)
                    else getString(R.string.llm_probe_ok_fmt, probed.size)
                    AppLog.i("LocalLlm", "探测 $baseUrl：${probed.size} 个模型 ${probed.take(5)}")
                }.onFailure { e ->
                    // 保持已有下拉不动（上次探测结果仍可选）；文案按结构化错误码本地化
                    llmHint.text = getString(R.string.llm_probe_fail_fmt, ErrorTexts.transcribe(this@SettingsActivity, e))
                    AppLog.w("LocalLlm", "探测 $baseUrl 失败：${e.message}")
                }
            }
        }.also { it.start() }
    }

    private fun refreshLlmSpinner() {
        llmModelMenu.setSimpleItems((if (llmModels.isEmpty()) listOf(getString(R.string.llm_model_auto))
        else llmModels).toTypedArray())
        val idx = llmModels.indexOfFirst { it == selectedLlmModel }
        llmModelMenu.setText(llmModels.getOrNull(idx)
            ?: getString(R.string.llm_model_auto), false)
    }

    /** 异步枚举本机离线识别模型并刷新下拉框（先展示「跟随系统」兜底项，查到后追加）。 */
    private fun loadLocalModels() {
        VoiceModelCatalog.list(this) { list, note ->
            runOnUiThread {
                models = list
                refreshModelSpinner()
                modelHint.text = when {
                    list.size > 1 -> getString(R.string.localmodel_count_fmt, list.size - 1)
                    note != null -> getString(R.string.localmodel_unavailable_fmt, note)
                    else -> getString(R.string.localmodel_hint)
                }
            }
        }
    }

    private fun refreshModelSpinner() {
        modelMenu.setSimpleItems(models.map { it.label }.toTypedArray())
        val idx = models.indexOfFirst { it.languageTag == selectedModelTag }
        modelMenu.setText(models.getOrNull(idx)?.label
            ?: models.firstOrNull()?.label ?: "", false)
    }

    private fun load() {
        when (app.settings.voiceMode) {
            VoiceMode.CLOUD -> cloudRadio.isChecked = true
            VoiceMode.LOCAL_MODEL -> localModelRadio.isChecked = true
            VoiceMode.LOCAL_LLM -> localLlmRadio.isChecked = true
            VoiceMode.BUILTIN -> builtinRadio.isChecked = true
        }
        selectedEnginePkg = app.settings.builtinEnginePkg
        selectedModelTag = app.settings.localModelTag
        selectedLlmModel = app.settings.localLlmModel
        // 引擎下拉：第 0 项是「系统默认引擎」，指定包名对应 +1 偏移
        val engineLabels = listOf(getString(R.string.engine_system_default)) + engines.map {
            it.label + if (it.isDefault) getString(R.string.engine_default_tag) else ""
        }
        val engineIdx = engines.indexOfFirst { it.pkg == selectedEnginePkg }
        engineMenu?.setText(engineLabels.getOrNull(engineIdx + 1)
            ?: engineLabels.firstOrNull() ?: "", false)
        urlEdit.setText(app.settings.cloudUrl)
        keyEdit.setText(app.settings.cloudApiKey)
        modelEdit.setText(app.settings.cloudModel)
        if (app.settings.cloudStyle == "raw") rawRadio.isChecked = true else openaiRadio.isChecked = true
        llmUrlEdit.setText(app.settings.localLlmUrl)
        refreshLlmSpinner()
        voiceSubmitSwitch.isChecked = app.settings.voiceSubmit
        debugLogSwitch.isChecked = app.settings.debugLogUpload
        syncForms()
        // T59：进入设置页自动探测一次本地大模型服务（不选中该模式也探测，提示可用性）
        probeLocalLlm()
    }

    // ---- T57 语音测试 ----

    /** 当前选中的语音模式（单选组状态；T66 起与存储恒等）。 */
    private fun currentMode(): VoiceMode = when {
        cloudRadio.isChecked -> VoiceMode.CLOUD
        localModelRadio.isChecked -> VoiceMode.LOCAL_MODEL
        localLlmRadio.isChecked -> VoiceMode.LOCAL_LLM
        else -> VoiceMode.BUILTIN
    }

    private fun toggleVoiceTest() {
        if (testActive) {
            endVoiceTest()
            return
        }
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
            != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            showMicDialog()
            return
        }
        when (currentMode()) {
            VoiceMode.CLOUD -> startCloudTest()
            VoiceMode.LOCAL_LLM -> startLocalLlmTest()
            else -> startLocalTest()
        }
    }

    /** 本机识别测试：当前配置实测（引擎/模型即改即生效）。 */
    private fun startLocalTest() {
        val mode = currentMode()
        // T62：识别语言跟随当前界面语言（小米适配器中文变体统一 zh-CN）
        val config = SpeechRecognitionConfig.forMode(mode,
            if (mode == VoiceMode.BUILTIN) selectedEnginePkg else "",
            if (mode == VoiceMode.LOCAL_MODEL) selectedModelTag else "",
            uiLocale = AppLocale.effective(this),
            unifyChineseToZhCn = app.voiceAdapterKind == VoiceAdapterKind.XIAOMI)
        AppLog.i("VoiceTest", "开始测试：mode=${mode.storageValue} " +
            "adapter=${app.voiceAdapterKind.label()} engine=${config.enginePkg.ifBlank { "-" }} " +
            "lang=${config.languageTag.ifBlank { "-" }}")
        // T65：配置页测试固定走引擎弹窗链路（界面式 5 秒短测试体验不变），不启流式
        val recognizer = VoiceRecognizerFactory.create(this, app.voiceAdapterKind, config,
            allowStreaming = false)
        // T56 同款：识别器报权限不足时给跳转引导，不只 toast
        (recognizer as? SpeechRecognizerAdapter)?.let { adapter ->
            adapter.onPermissionError = {
                runOnUiThread {
                    AppLog.w("VoiceTest", "识别器权限不足（bound=${adapter.boundEnginePkg ?: "-"}）")
                    if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                        == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                        // T58：引擎应用自身缺麦克风权限——弹对话框跳该引擎设置（与投屏页 T56 对齐）
                        showEngineMicPermissionDialog(adapter.boundEnginePkg)
                    } else {
                        showMicDialog()
                    }
                }
            }
        }
        testRecognizer = recognizer
        testActive = true
        testBtn.text = getString(R.string.test_voice_listening)
        scheduleTestFailsafe(15_000)
        recognizer.start { text -> onTestResult(text) }
        // T61：界面式识别由引擎控制收音窗口（5 秒硬限），顶部倒计时引导「数到 0 就停」
        if (recognizer is ActivityVoiceRecognizer) speakCountdown.start()
    }

    /** 云端转写测试：用当前配置（即存储值）现场转写一段录音。 */
    private fun startCloudTest() {
        val url = urlEdit.text.toString().trim()
        if (url.isEmpty()) {
            Toast.makeText(this, getString(R.string.cloud_not_configured), Toast.LENGTH_SHORT).show()
            return
        }
        val cfg = CloudTranscriberConfig(
            url = url,
            apiKey = keyEdit.text.toString().trim(),
            model = modelEdit.text.toString().trim().ifBlank { "whisper-1" },
            style = if (rawRadio.isChecked) "raw" else "openai",
            // T62：识别语言跟随当前界面语言
            language = SpeechLanguage.iso(AppLocale.effective(this)),
            responseField = "text")
        runRecordingTranscribeTest("Cloud") { wav ->
            CloudTranscriber(cfg, HttpPosterImpl()).transcribe(wav)
        }
    }

    /** 本地大模型转写测试（T59）：当前服务地址 + 所选模型（空 = 自动探测首个）。 */
    private fun startLocalLlmTest() {
        val baseUrl = llmUrlEdit.text.toString().trim()
        if (baseUrl.isEmpty()) {
            Toast.makeText(this, getString(R.string.llm_probe_empty_url), Toast.LENGTH_SHORT).show()
            return
        }
        // T62：转写指令按界面语言传入（中文界面给中文指令、英文界面给英文指令）
        val cfg = LocalLlmTranscriberConfig(baseUrl = baseUrl, model = selectedLlmModel,
            prompt = getString(R.string.llm_prompt))
        runRecordingTranscribeTest("LocalLlm") { wav ->
            LocalLlmTranscriber(cfg, HttpPosterImpl()).transcribe(wav)
        }
    }

    /** 录音 → WAV → 转写（云端/本地大模型共用，T57/T59）：失败 toast，成功弹结果窗。 */
    private fun runRecordingTranscribeTest(tag: String, transcribe: (ByteArray) -> String) {
        val minBuf = AudioRecord.getMinBufferSize(WavEncoder.SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) {
            Toast.makeText(this, getString(R.string.record_fail), Toast.LENGTH_SHORT).show()
            return
        }
        val audio = AudioRecord(MediaRecorder.AudioSource.MIC, WavEncoder.SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, 16384))
        if (audio.state != AudioRecord.STATE_INITIALIZED) {
            Toast.makeText(this, getString(R.string.record_init_fail), Toast.LENGTH_SHORT).show()
            audio.release()
            return
        }
        testRecording = true
        testActive = true
        testBtn.text = getString(R.string.test_voice_listening)
        scheduleTestFailsafe(60_000)   // 覆盖 30s 录音上限 + 上传转写耗时
        testThread = Thread {
            val buffer = ShortArray(3200)   // 100ms
            val collected = mutableListOf<ShortArray>()
            try {
                audio.startRecording()
                while (testRecording) {
                    val n = audio.read(buffer, 0, buffer.size)
                    if (n > 0) collected.add(buffer.copyOf(n))
                    // 测试上限 30 秒
                    if (collected.sumOf { it.size } > WavEncoder.SAMPLE_RATE * 30) break
                }
            } finally {
                audio.stop()
                audio.release()
            }
            val pcm = ShortArray(collected.sumOf { it.size })
            var offset = 0
            for (chunk in collected) {
                chunk.copyInto(pcm, offset)
                offset += chunk.size
            }
            if (pcm.isEmpty()) {
                runOnUiThread { onTestResult("") }
                return@Thread
            }
            try {
                val text = transcribe(WavEncoder.encode(pcm))
                runOnUiThread { onTestResult(text) }
            } catch (e: Exception) {
                AppLog.w(tag, "转写失败：${e.message}")
                runOnUiThread {
                    // T62：按结构化错误码本地化（HTTP 状态等语言无关信息原样保留）
                    Toast.makeText(this, getString(R.string.cloud_fail_fmt,
                        ErrorTexts.transcribe(this, e)), Toast.LENGTH_LONG).show()
                    resetTestUi()
                }
            }
        }.also { it.start() }
    }

    /** 聆听中再点一次 = 结束：本地等结果回调，云端停录音线程收尾转写。 */
    private fun endVoiceTest() {
        testRecording = false
        if (this::speakCountdown.isInitialized) speakCountdown.stop()
        testRecognizer?.stop()
    }

    private fun onTestResult(text: String) {
        if (!testActive) return   // failsafe 已触发过 / 之前的迟到回调
        testActive = false
        cancelTestFailsafe()
        testRecording = false
        val ok = text.isNotBlank()
        // 空结果时区分「没说话」与「说太久被引擎 5 秒上限截断」（仅界面式识别能判定）
        val outcome = (testRecognizer as? ActivityVoiceRecognizer)?.lastOutcome
        AppLog.i("VoiceTest", if (ok) "测试成功：$text" else "测试结束：无识别结果 outcome=$outcome")
        resetTestUi()
        if (isFinishing) return
        val dialog = if (ok) {
            MaterialAlertDialogBuilder(this)
                .setTitle(getString(R.string.test_ok_title))
                .setMessage(getString(R.string.test_ok_fmt, text.trim()))
                .setPositiveButton(getString(R.string.action_ok), null)
                .create()
        } else {
            MaterialAlertDialogBuilder(this)
                .setTitle(getString(R.string.test_fail_title))
                .setMessage(if (outcome == ActivityVoiceOutcome.TIMEOUT) {
                    getString(R.string.test_fail_timeout_msg, 5)
                } else {
                    getString(R.string.test_fail_msg)
                })
                .setPositiveButton(getString(R.string.action_ok), null)
                .create()
        }
        dialog.show()
    }

    private fun resetTestUi() {
        if (this::speakCountdown.isInitialized) speakCountdown.stop()
        testRecognizer?.destroy()
        testRecognizer = null
        testThread = null
        testActive = false
        testBtn.text = getString(R.string.test_voice)
    }

    /** 无结果/错误回调兜底：到点仍无结论则销毁识别器并提示（个别 ROM stop 后不回调）。 */
    private fun scheduleTestFailsafe(delayMs: Long) {
        cancelTestFailsafe()
        testFailsafe = Runnable {
            if (testActive) onTestResult("")
        }.also { handler.postDelayed(it, delayMs) }
    }

    private fun cancelTestFailsafe() {
        testFailsafe?.let { handler.removeCallbacks(it) }
        testFailsafe = null
    }

    /** 麦克风权限引导（与投屏页同文案）：提示 + 「去权限设置」跳本应用系统设置页。 */
    private fun showMicDialog() {
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.mic_perm_title))
            .setMessage(getString(R.string.mic_perm_msg))
            .setPositiveButton(getString(R.string.btn_open_app_settings)) { _, _ ->
                runCatching { startActivity(VoiceEngines.appPermissionSettings(this)) }
                    .onFailure { Toast.makeText(this, getString(R.string.open_settings_fail), Toast.LENGTH_SHORT).show() }
            }
            .setNegativeButton(getString(R.string.action_ok), null)
            .create()
        if (!isFinishing) dialog.show()
    }

    /** 语音引擎侧缺麦克风权限（T58 与投屏页 T56 对齐）：跳该引擎应用的系统详情页开启麦克风。 */
    private fun showEngineMicPermissionDialog(enginePkg: String?) {
        val engineName = enginePkg ?: getString(R.string.engine_label_default)
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.voice_engine_mic_title))
            .setMessage(getString(R.string.voice_engine_mic_msg, engineName))
            .setPositiveButton(getString(R.string.btn_open_engine_settings)) { _, _ ->
                runCatching { startActivity(VoiceEngines.appPermissionSettings(this, enginePkg ?: packageName)) }
                    .onFailure { Toast.makeText(this, getString(R.string.open_settings_fail), Toast.LENGTH_SHORT).show() }
            }
            .setNegativeButton(getString(R.string.action_ok), null)
            .create()
        if (!isFinishing) dialog.show()
    }

    override fun onDestroy() {
        super.onDestroy()
        cancelTestFailsafe()
        if (this::speakCountdown.isInitialized) speakCountdown.stop()
        testRecording = false
        testRecognizer?.destroy()
        testRecognizer = null
        // T59：探测线程可能还挂在 runOnUiThread 上——isFinishing 时 runOnUiThread 直跑，
        // 这里仅置空引用；线程本身是短命探测（3s 连接超时），不阻塞销毁
        llmProbeThread = null
    }
}

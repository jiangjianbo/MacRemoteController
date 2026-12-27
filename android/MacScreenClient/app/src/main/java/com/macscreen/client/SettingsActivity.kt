package com.macscreen.client

import android.app.AlertDialog
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.AdapterView
import android.widget.TextView
import android.widget.Toast
import com.macscreen.core.voice.CloudTranscriber
import com.macscreen.core.voice.CloudTranscriberConfig
import com.macscreen.core.voice.LocalLlmTranscriber
import com.macscreen.core.voice.LocalLlmTranscriberConfig
import com.macscreen.core.voice.SpeechLanguage
import com.macscreen.core.voice.VoiceAdapterKind
import com.macscreen.core.voice.VoiceMode
import com.macscreen.core.voice.WavEncoder

/** 设置页：语音模式（内置语音识别/本地识别模型/云端转写）、引擎与本地模型选择、云端 API 配置、自动发送、语言与外观等。 */
class SettingsActivity : BaseActivity() {

    private lateinit var app: ClientApp
    private lateinit var engineGroup: RadioGroup
    private lateinit var builtinRadio: RadioButton
    private lateinit var localModelRadio: RadioButton
    private lateinit var cloudRadio: RadioButton
    private var builtinForm: LinearLayout? = null   // 引擎下拉（检测到多引擎时才有）
    private var engineSpinner: Spinner? = null
    private lateinit var localModelForm: LinearLayout
    private lateinit var modelSpinner: Spinner
    private lateinit var modelHint: TextView
    private lateinit var cloudForm: LinearLayout
    private lateinit var urlEdit: EditText
    private lateinit var keyEdit: EditText
    private lateinit var modelEdit: EditText
    private lateinit var styleGroup: RadioGroup
    private lateinit var openaiRadio: RadioButton
    private lateinit var rawRadio: RadioButton
    // T59 本地大模型 API（OpenAI 兼容本地端点）
    private lateinit var localLlmRadio: RadioButton
    private lateinit var localLlmForm: LinearLayout
    private lateinit var llmUrlEdit: EditText
    private lateinit var llmModelSpinner: Spinner
    private lateinit var llmProbeBtn: Button
    private lateinit var llmHint: TextView
    private var llmModels: List<String> = emptyList()
    private var selectedLlmModel = ""
    private var llmProbeThread: Thread? = null
    private lateinit var voiceSubmitCheck: CheckBox
    private lateinit var debugLogCheck: CheckBox

    private var engines: List<VoiceEngines.Engine> = emptyList()
    private var models: List<LocalModel> = emptyList()
    private var selectedEnginePkg = ""
    private var selectedModelTag = ""

    // T57 语音测试：按表单当前所选（未保存也生效）实测一次识别
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var testBtn: Button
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

    private fun label(text: String, size: Float = 15f, bold: Boolean = false): TextView =
        TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(UiTheme.text(this@SettingsActivity))
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        }

    private fun buildUi() {
        val scroll = ScrollView(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(40), dp(20), dp(20))
        }
        scroll.addView(root, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        root.addView(label(getString(R.string.settings_title), 22f, true))
        root.addView(label(getString(R.string.settings_desc)).apply { setPadding(0, dp(4), 0, dp(8)) })

        // T53：麦克风权限检查——语音功能的前置条件，缺失时置顶警告 + 跳权限设置按钮
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
            != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            root.addView(label(getString(R.string.mic_settings_warning)).apply {
                textSize = 13f; setTextColor(0xFFB00020.toInt()); setPadding(0, dp(4), 0, dp(4))
            })
            root.addView(Button(this).apply {
                text = getString(R.string.btn_grant_mic)
                setOnClickListener {
                    runCatching { startActivity(VoiceEngines.appPermissionSettings(this@SettingsActivity)) }
                        .onFailure { Toast.makeText(this@SettingsActivity,
                            getString(R.string.open_settings_fail), Toast.LENGTH_SHORT).show() }
                }
            }, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }

        // T53：语音模式三选一——内置语音识别（顶部）/ 本地识别模型 / 云端转写
        engineGroup = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        builtinRadio = RadioButton(this).apply {
            text = getString(R.string.engine_builtin_fmt,
                VoiceEngines.effectiveLabel(this@SettingsActivity, app.settings.builtinEnginePkg)
                    ?: getString(R.string.engine_label_default))
        }
        localModelRadio = RadioButton(this).apply { text = getString(R.string.engine_local) }
        cloudRadio = RadioButton(this).apply { text = getString(R.string.engine_cloud) }
        engineGroup.addView(builtinRadio)
        engineGroup.addView(localModelRadio)
        engineGroup.addView(cloudRadio)
        root.addView(engineGroup)

        // 引擎下拉框：本机检测到多个 RecognitionService 提供者时才显示
        engines = VoiceEngines.list(this).filter { it.enabled }
        if (engines.size > 1) {
            builtinForm = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            builtinForm!!.addView(label(getString(R.string.engine_spinner_label))
                .apply { textSize = 12f; setTextColor(UiTheme.textSecondary(this@SettingsActivity)); setPadding(dp(24), dp(2), 0, dp(2)) })
            engineSpinner = Spinner(this).apply {
                adapter = ArrayAdapter(this@SettingsActivity,
                    android.R.layout.simple_spinner_dropdown_item,
                    listOf(getString(R.string.engine_system_default)) + engines.map {
                        it.label + if (it.isDefault) getString(R.string.engine_default_tag) else ""
                    })
                onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                    override fun onItemSelected(parent: AdapterView<*>?, view: android.view.View?,
                                                position: Int, id: Long) {
                        // 第 0 项 = 系统默认引擎（不显式绑定）；其后与本机引擎一一对应
                        selectedEnginePkg = if (position <= 0) ""
                        else engines.getOrNull(position - 1)?.pkg ?: ""
                        // 顶部单选文案跟随所选引擎
                        builtinRadio.text = getString(R.string.engine_builtin_fmt,
                            VoiceEngines.effectiveLabel(this@SettingsActivity, selectedEnginePkg)
                                ?: getString(R.string.engine_label_default))
                    }
                    override fun onNothingSelected(parent: AdapterView<*>?) {}
                }
            }
            builtinForm!!.addView(engineSpinner, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                setMargins(dp(24), 0, dp(24), 0)
            })
            root.addView(builtinForm, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }

        // 本地识别模型下拉框：枚举本机离线识别模型（API 33+ 支持性查询，异步刷新）
        localModelForm = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        localModelForm.addView(label(getString(R.string.model_spinner_label))
            .apply { textSize = 12f; setTextColor(UiTheme.textSecondary(this@SettingsActivity)); setPadding(dp(24), dp(2), 0, dp(2)) })
        models = listOf(LocalModel(VoiceModelCatalog.FOLLOW_SYSTEM,
            getString(R.string.model_follow_system), true))
        modelSpinner = Spinner(this).apply {
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: android.view.View?,
                                            position: Int, id: Long) {
                    selectedModelTag = models.getOrNull(position)?.languageTag
                        ?: VoiceModelCatalog.FOLLOW_SYSTEM
                }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }
        localModelForm.addView(modelSpinner, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(dp(24), 0, dp(24), 0)
        })
        modelHint = label("").apply {
            textSize = 12f; setTextColor(UiTheme.textSecondary(this@SettingsActivity)); setPadding(dp(24), dp(2), 0, dp(8))
        }
        localModelForm.addView(modelHint)
        refreshModelSpinner()
        root.addView(localModelForm, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        cloudForm = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), 0, 0, 0) }
        urlEdit = EditText(this).apply { hint = getString(R.string.hint_api_url) }
        keyEdit = EditText(this).apply { hint = getString(R.string.hint_api_key); inputType = android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD }
        modelEdit = EditText(this).apply { hint = getString(R.string.hint_model) }
        cloudForm.addView(urlEdit)
        cloudForm.addView(keyEdit)
        cloudForm.addView(modelEdit)
        styleGroup = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        openaiRadio = RadioButton(this).apply { text = getString(R.string.style_openai) }
        rawRadio = RadioButton(this).apply { text = getString(R.string.style_raw) }
        styleGroup.addView(openaiRadio)
        styleGroup.addView(rawRadio)
        cloudForm.addView(label(getString(R.string.api_style)))
        cloudForm.addView(styleGroup)
        root.addView(cloudForm)

        // T59：本地大模型 API 模式——OpenAI 兼容本地端点（Google AI Edge Gallery Edge
        // Server / Ollama 等，协议约定不绑定厂商）：服务地址 + 「检测模型」探测 + 模型下拉
        localLlmRadio = RadioButton(this).apply { text = getString(R.string.engine_local_llm) }
        engineGroup.addView(localLlmRadio)
        localLlmForm = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), 0, 0, 0) }
        llmUrlEdit = EditText(this).apply {
            hint = getString(R.string.llm_url_hint)
            // 单行 URL 不换行；输入法回车收起键盘
            inputType = android.text.InputType.TYPE_TEXT_VARIATION_URI or
                android.text.InputType.TYPE_CLASS_TEXT
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
        }
        localLlmForm.addView(llmUrlEdit)
        llmProbeBtn = Button(this).apply {
            text = getString(R.string.llm_probe_btn)
            setOnClickListener { probeLocalLlm() }
        }
        localLlmForm.addView(llmProbeBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(0, dp(4), 0, dp(4))
        })
        llmModelSpinner = Spinner(this)
        llmModelSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: android.view.View?,
                                        position: Int, id: Long) {
                selectedLlmModel = llmModels.getOrNull(position) ?: ""
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        localLlmForm.addView(llmModelSpinner)
        llmHint = label("").apply {
            textSize = 12f; setTextColor(UiTheme.textSecondary(this@SettingsActivity)); setPadding(0, dp(2), 0, dp(8))
        }
        localLlmForm.addView(llmHint)
        refreshLlmSpinner()
        root.addView(localLlmForm, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        engineGroup.setOnCheckedChangeListener { _, _ -> syncForms() }

        voiceSubmitCheck = CheckBox(this).apply { text = getString(R.string.submit_auto_return) }
        root.addView(voiceSubmitCheck)
        // T55：调试日志上报开关（连接期间把手机日志批量发到电脑端 logs/phone-logs/）
        debugLogCheck = CheckBox(this).apply { text = getString(R.string.debug_log_upload) }
        root.addView(debugLogCheck)

        // T52：本地适配器按 ROM 画像在启动时选定，展示实际生效的适配器与系统画像
        // （T62：适配器显示名随界面语言走，core 的 label() 仅用于日志）
        val adapterName = when (app.voiceAdapterKind) {
            VoiceAdapterKind.XIAOMI -> getString(R.string.adapter_xiaomi)
            VoiceAdapterKind.GENERIC -> getString(R.string.adapter_generic)
        }
        root.addView(label(getString(R.string.voice_adapter_fmt, adapterName, app.romProfile.summary()))
            .apply { textSize = 12f; setTextColor(UiTheme.textSecondary(this@SettingsActivity)); setPadding(dp(24), dp(2), 0, dp(4)) })
        // 动态诊断：本机识别服务能力发现（有无服务/默认服务/启用状态），替代静态提示
        val env = VoiceDiagnoser.diagnose(this)
        root.addView(label("${env.summary}\n${env.guidance}")
            .apply { textSize = 12f; setTextColor(UiTheme.textSecondary(this@SettingsActivity)); setPadding(dp(24), dp(2), 0, dp(8)) })

        // T57：语音测试——按表单当前模式/引擎/模型实测一次，结果弹窗展示
        testBtn = Button(this).apply { text = getString(R.string.test_voice) }
        testBtn.setOnClickListener { toggleVoiceTest() }
        root.addView(testBtn, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // T62：语言与外观——界面语言（跟随系统/简体中文/English）与深色模式（跟随系统/浅色/深色）。
        // 语音识别语言跟随界面语言（见 SpeechLanguage），因此切语言同时切换识别语言。
        root.addView(label(getString(R.string.appearance_section), 14f).apply {
            gravity = Gravity.CENTER; setPadding(0, dp(16), 0, dp(8))
        })
        root.addView(spinnerRow(getString(R.string.language_label), buildLanguageSpinner()))
        root.addView(label(getString(R.string.voice_lang_note))
            .apply { textSize = 12f; setTextColor(UiTheme.textSecondary(this@SettingsActivity)); setPadding(dp(24), dp(2), 0, dp(4)) })
        root.addView(spinnerRow(getString(R.string.night_label), buildNightSpinner()))

        val saveBtn = Button(this).apply { text = getString(R.string.btn_save) }
        saveBtn.setOnClickListener { save() }
        root.addView(saveBtn, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        setContentView(scroll)
        speakCountdown = SpeakCountdown(this)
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

    /** 「标签 + 下拉」一行。 */
    private fun spinnerRow(labelText: String, spinner: Spinner): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(24), dp(4), dp(24), dp(4))
            addView(label(labelText).apply { textSize = 14f },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(spinner, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(dp(12), 0, 0, 0)
            })
        }

    /** 语言下拉：跟随系统 / 简体中文 / English（与 core AppLanguage.SUPPORTED、locales_config 一致）。 */
    private fun buildLanguageSpinner(): Spinner {
        val options = AppLocale.languageOptions(this)
        val tags = options.map { it.first }
        val spinner = Spinner(this)
        spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item,
            options.map { it.second })
        spinner.setSelection(tags.indexOf(AppLocale.currentLanguage(this)).coerceAtLeast(0), false)
        // 以注册回调时的选中位为基准：个别 ROM 会给 setSelection(…, false) 补发回调，
        // 但直接吞首个回调会把用户的第一次真实选择一起吞掉——只有位置真正变化才处理
        var lastPos = spinner.selectedItemPosition
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: android.view.View?,
                                        position: Int, id: Long) {
                if (position == lastPos) return
                lastPos = position
                val tag = tags.getOrNull(position) ?: return
                if (tag != AppLocale.currentLanguage(this@SettingsActivity)) {
                    AppLocale.setLanguage(this@SettingsActivity, tag)
                    // API 33+ 由系统应用语言并自动重建页面；更低版本这里手动重建
                    if (Build.VERSION.SDK_INT < 33) recreate()
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        return spinner
    }

    /** 深色模式下拉：跟随系统 / 浅色 / 深色。 */
    private fun buildNightSpinner(): Spinner {
        val options = AppLocale.nightOptions(this)
        val modes = options.map { it.first }
        val spinner = Spinner(this)
        spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item,
            options.map { it.second })
        spinner.setSelection(modes.indexOf(AppLocale.currentNight(this)).coerceAtLeast(0), false)
        // 同语言下拉：基准位比较，位置变化才处理
        var lastNightPos = spinner.selectedItemPosition
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: android.view.View?,
                                        position: Int, id: Long) {
                if (position == lastNightPos) return
                lastNightPos = position
                val mode = modes.getOrNull(position) ?: return
                if (mode != AppLocale.currentNight(this@SettingsActivity)) {
                    AppLocale.setNight(this@SettingsActivity, mode)
                    // 深色渲染全版本由应用自身覆盖（见 AppLocale.wrap），切换后这里手动重建
                    recreate()
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        return spinner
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
                result.onSuccess { models ->
                    llmModels = models
                    refreshLlmSpinner()
                    llmHint.text = if (models.isEmpty()) getString(R.string.llm_probe_empty)
                    else getString(R.string.llm_probe_ok_fmt, models.size)
                    AppLog.i("LocalLlm", "探测 $baseUrl：${models.size} 个模型 ${models.take(5)}")
                }.onFailure { e ->
                    // 保持已有下拉不动（上次探测结果仍可选）；文案按结构化错误码本地化
                    llmHint.text = getString(R.string.llm_probe_fail_fmt, ErrorTexts.transcribe(this@SettingsActivity, e))
                    AppLog.w("LocalLlm", "探测 $baseUrl 失败：${e.message}")
                }
            }
        }.also { it.start() }
    }

    private fun refreshLlmSpinner() {
        llmModelSpinner.adapter = ArrayAdapter(this,
            android.R.layout.simple_spinner_dropdown_item,
            if (llmModels.isEmpty()) listOf(getString(R.string.llm_model_auto))
            else llmModels)
        val idx = llmModels.indexOfFirst { it == selectedLlmModel }
        if (idx >= 0) llmModelSpinner.setSelection(idx, false)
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
        modelSpinner.adapter = ArrayAdapter(this,
            android.R.layout.simple_spinner_dropdown_item, models.map { it.label })
        val idx = models.indexOfFirst { it.languageTag == selectedModelTag }
        if (idx > 0) modelSpinner.setSelection(idx, false)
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
        engines.indexOfFirst { it.pkg == selectedEnginePkg }.takeIf { it >= 0 }?.let {
            engineSpinner?.setSelection(it + 1, false)
        }
        urlEdit.setText(app.settings.cloudUrl)
        keyEdit.setText(app.settings.cloudApiKey)
        modelEdit.setText(app.settings.cloudModel)
        if (app.settings.cloudStyle == "raw") rawRadio.isChecked = true else openaiRadio.isChecked = true
        llmUrlEdit.setText(app.settings.localLlmUrl)
        refreshLlmSpinner()
        voiceSubmitCheck.isChecked = app.settings.voiceSubmit
        debugLogCheck.isChecked = app.settings.debugLogUpload
        syncForms()
        // T59：进入设置页自动探测一次本地大模型服务（不选中该模式也探测，提示可用性）
        probeLocalLlm()
    }

    private fun save() {
        app.settings.voiceMode = when {
            cloudRadio.isChecked -> VoiceMode.CLOUD
            localModelRadio.isChecked -> VoiceMode.LOCAL_MODEL
            localLlmRadio.isChecked -> VoiceMode.LOCAL_LLM
            else -> VoiceMode.BUILTIN
        }
        app.settings.builtinEnginePkg = selectedEnginePkg
        app.settings.localModelTag = selectedModelTag
        app.settings.cloudUrl = urlEdit.text.toString().trim()
        app.settings.cloudApiKey = keyEdit.text.toString().trim()
        app.settings.cloudModel = modelEdit.text.toString().trim()
        app.settings.cloudStyle = if (rawRadio.isChecked) "raw" else "openai"
        app.settings.localLlmUrl = llmUrlEdit.text.toString().trim()
        app.settings.localLlmModel = selectedLlmModel
        app.settings.voiceSubmit = voiceSubmitCheck.isChecked
        app.settings.debugLogUpload = debugLogCheck.isChecked
        Toast.makeText(this, getString(R.string.saved), Toast.LENGTH_SHORT).show()
        finish()
    }

    // ---- T57 语音测试 ----

    /** 表单当前选中的语音模式（与 save() 的读取一致）。 */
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

    /** 本机识别测试：表单所选模式 + 引擎/模型即时生效（不要求先保存）。 */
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

    /** 云端转写测试：用表单里的 URL/Key/Model（未保存值）现场转写一段录音。 */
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

    /** 本地大模型转写测试（T59）：表单里的服务地址 + 所选模型（空 = 自动探测首个）。 */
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
            AlertDialog.Builder(this)
                .setTitle(getString(R.string.test_ok_title))
                .setMessage(getString(R.string.test_ok_fmt, text.trim()))
                .setPositiveButton(getString(R.string.action_ok), null)
                .create()
        } else {
            AlertDialog.Builder(this)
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

    /** 麦克风权限引导（与投屏页同文案）：提示 + 跳本应用系统设置页。 */
    private fun showMicDialog() {
        val dialog = AlertDialog.Builder(this)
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
        val dialog = AlertDialog.Builder(this)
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

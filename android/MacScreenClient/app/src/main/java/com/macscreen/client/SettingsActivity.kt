package com.macscreen.client

import android.app.Activity
import android.os.Bundle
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
import com.macscreen.core.voice.VoiceMode

/** 设置页：语音模式（内置语音识别/本地识别模型/云端转写）、引擎与本地模型选择、云端 API 配置、自动发送等。 */
class SettingsActivity : Activity() {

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
    private lateinit var voiceSubmitCheck: CheckBox
    private lateinit var debugLogCheck: CheckBox

    private var engines: List<VoiceEngines.Engine> = emptyList()
    private var models: List<LocalModel> = emptyList()
    private var selectedEnginePkg = ""
    private var selectedModelTag = ""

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
            setTextColor(0xFF111111.toInt())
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
                .apply { textSize = 12f; setTextColor(0xFF888888.toInt()); setPadding(dp(24), dp(2), 0, dp(2)) })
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
            .apply { textSize = 12f; setTextColor(0xFF888888.toInt()); setPadding(dp(24), dp(2), 0, dp(2)) })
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
            textSize = 12f; setTextColor(0xFF888888.toInt()); setPadding(dp(24), dp(2), 0, dp(8))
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

        engineGroup.setOnCheckedChangeListener { _, _ -> syncForms() }

        voiceSubmitCheck = CheckBox(this).apply { text = getString(R.string.submit_auto_return) }
        root.addView(voiceSubmitCheck)
        // T55：调试日志上报开关（连接期间把手机日志批量发到电脑端 logs/phone-logs/）
        debugLogCheck = CheckBox(this).apply { text = getString(R.string.debug_log_upload) }
        root.addView(debugLogCheck)

        // T52：本地适配器按 ROM 画像在启动时选定，展示实际生效的适配器与系统画像
        root.addView(label(getString(R.string.voice_adapter_fmt,
            app.voiceAdapterKind.label(), app.romProfile.summary()))
            .apply { textSize = 12f; setTextColor(0xFF888888.toInt()); setPadding(dp(24), dp(2), 0, dp(4)) })
        // 动态诊断：本机识别服务能力发现（有无服务/默认服务/启用状态），替代静态提示
        val env = VoiceDiagnoser.diagnose(this)
        root.addView(label("${env.summary}\n${env.guidance}")
            .apply { textSize = 12f; setTextColor(0xFF888888.toInt()); setPadding(dp(24), dp(2), 0, dp(8)) })

        val saveBtn = Button(this).apply { text = getString(R.string.btn_save) }
        saveBtn.setOnClickListener { save() }
        root.addView(saveBtn, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        setContentView(scroll)
    }

    /** 按选中的语音模式显隐各自的下拉框/表单。 */
    private fun syncForms() {
        builtinForm?.visibility =
            if (builtinRadio.isChecked) android.view.View.VISIBLE else android.view.View.GONE
        localModelForm.visibility =
            if (localModelRadio.isChecked) android.view.View.VISIBLE else android.view.View.GONE
        cloudForm.visibility =
            if (cloudRadio.isChecked) android.view.View.VISIBLE else android.view.View.GONE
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
            VoiceMode.BUILTIN -> builtinRadio.isChecked = true
        }
        selectedEnginePkg = app.settings.builtinEnginePkg
        selectedModelTag = app.settings.localModelTag
        // 引擎下拉：第 0 项是「系统默认引擎」，指定包名对应 +1 偏移
        engines.indexOfFirst { it.pkg == selectedEnginePkg }.takeIf { it >= 0 }?.let {
            engineSpinner?.setSelection(it + 1, false)
        }
        urlEdit.setText(app.settings.cloudUrl)
        keyEdit.setText(app.settings.cloudApiKey)
        modelEdit.setText(app.settings.cloudModel)
        if (app.settings.cloudStyle == "raw") rawRadio.isChecked = true else openaiRadio.isChecked = true
        voiceSubmitCheck.isChecked = app.settings.voiceSubmit
        debugLogCheck.isChecked = app.settings.debugLogUpload
        syncForms()
    }

    private fun save() {
        app.settings.voiceMode = when {
            cloudRadio.isChecked -> VoiceMode.CLOUD
            localModelRadio.isChecked -> VoiceMode.LOCAL_MODEL
            else -> VoiceMode.BUILTIN
        }
        app.settings.builtinEnginePkg = selectedEnginePkg
        app.settings.localModelTag = selectedModelTag
        app.settings.cloudUrl = urlEdit.text.toString().trim()
        app.settings.cloudApiKey = keyEdit.text.toString().trim()
        app.settings.cloudModel = modelEdit.text.toString().trim()
        app.settings.cloudStyle = if (rawRadio.isChecked) "raw" else "openai"
        app.settings.voiceSubmit = voiceSubmitCheck.isChecked
        app.settings.debugLogUpload = debugLogCheck.isChecked
        Toast.makeText(this, getString(R.string.saved), Toast.LENGTH_SHORT).show()
        finish()
    }
}

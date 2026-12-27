package com.macscreen.client

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.nsd.NsdManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** 连接主界面：自动发现 / 扫码配对 / 手动输入。 */
class MainActivity : BaseActivity() {

    private lateinit var app: ClientApp
    private lateinit var discovery: NsdDiscovery
    private lateinit var statusText: TextView
    private lateinit var foundContainer: LinearLayout
    private lateinit var macsContainer: LinearLayout
    private val handler = Handler(Looper.getMainLooper())
    private val foundItems = mutableListOf<NsdDiscovery.Found>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = application as ClientApp

        val nsd = getSystemService(NSD_SERVICE) as NsdManager
        discovery = NsdDiscovery(nsd)

        buildUi()
        // 回填上次连接信息
        fillForm()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun buildUi() {
        val scroll = ScrollView(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(40), dp(20), dp(20))
        }
        scroll.addView(root, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        fun label(text: String, size: Float = 18f, bold: Boolean = false): TextView =
            TextView(this).apply {
                this.text = text
                textSize = size
                setTextColor(UiTheme.text(this@MainActivity))
                if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
            }

        root.addView(label(getString(R.string.app_title), 26f, true))
        statusText = label(getString(R.string.main_subtitle), 14f)
        statusText.setPadding(0, dp(8), 0, dp(16))
        root.addView(statusText)

        // 自动发现
        val discoverBtn = Button(this).apply { text = getString(R.string.discover_btn) }
        discoverBtn.setOnClickListener { startDiscovery() }
        root.addView(discoverBtn)
        foundContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(foundContainer)

        root.addView(label(getString(R.string.manual_section), 14f).apply { gravity = Gravity.CENTER; setPadding(0, dp(16), 0, dp(8)) })
        val hostEdit = EditText(this).apply {
            hint = getString(R.string.hint_host)
            inputType = android.text.InputType.TYPE_CLASS_PHONE
            tag = "host"
        }
        val portEdit = EditText(this).apply {
            hint = getString(R.string.hint_port)
            inputType = android.text.InputType.TYPE_CLASS_PHONE
            tag = "port"
        }
        val tokenEdit = EditText(this).apply {
            hint = getString(R.string.hint_token)
            tag = "token"
        }
        root.addView(hostEdit); root.addView(portEdit); root.addView(tokenEdit)

        val connectBtn = Button(this).apply { text = getString(R.string.btn_connect) }
        connectBtn.setOnClickListener {
            val host = hostEdit.text.toString().trim()
            val port = portEdit.text.toString().trim().toIntOrNull() ?: 9700
            val token = tokenEdit.text.toString().trim()
            if (host.isEmpty() || token.isEmpty()) {
                toast(getString(R.string.err_need_host_token))
                return@setOnClickListener
            }
            if (app.settings.pairKey.isEmpty()) {
                toast(getString(R.string.err_need_pair_key))
                return@setOnClickListener
            }
            app.settings.host = host
            app.settings.port = port
            app.settings.token = token
            openScreen()
        }
        root.addView(connectBtn)

        val qrBtn = Button(this).apply { text = getString(R.string.btn_qr_pair) }
        qrBtn.setOnClickListener {
            if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                startActivityForResult(Intent(this, QRScanActivity::class.java), REQ_QR)
            } else {
                requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_CAMERA)
            }
        }
        root.addView(qrBtn)

        // 我的电脑（T43）：点按免扫码直连，删除按钮移除记录
        root.addView(label(getString(R.string.my_macs_section), 14f).apply {
            gravity = Gravity.CENTER; setPadding(0, dp(16), 0, dp(8))
        })
        macsContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(macsContainer)

        val settingsBtn = Button(this).apply { text = getString(R.string.btn_voice_settings) }
        settingsBtn.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        root.addView(settingsBtn)

        setContentView(scroll)
        renderSavedMacs()
    }

    /** 渲染「我的电脑」列表：每条一行（名称 + host:port + 删除）。 */
    private fun renderSavedMacs() {
        macsContainer.removeAllViews()
        val macs = app.settings.savedMacs()
        if (macs.isEmpty()) {
            macsContainer.addView(TextView(this).apply {
                text = getString(R.string.my_macs_empty)
                textSize = 12f
                setTextColor(UiTheme.textSecondary(this@MainActivity))
                setPadding(0, dp(4), 0, dp(4))
            })
            return
        }
        for (mac in macs) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val title = buildString {
                if (mac.name.isNotEmpty()) append(mac.name)
                if (mac.macModel.isNotEmpty()) {
                    append(if (isEmpty()) "" else "（")
                    append(mac.macModel)
                    append("）")
                }
                if (isNotEmpty()) append("\n")
                append("${mac.host}:${mac.port}")
            }
            val btn = Button(this).apply {
                text = title
                isAllCaps = false
                setOnClickListener {
                    if (app.settings.pairKey.isEmpty()) {
                        toast(getString(R.string.err_need_pair_key))
                        return@setOnClickListener
                    }
                    app.settings.host = mac.host
                    app.settings.port = mac.port
                    app.settings.token = ""  // 专用令牌路径，无需全局配对令牌
                    openScreen()
                }
            }
            row.addView(btn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val del = Button(this).apply {
                text = getString(R.string.my_macs_delete)
                setOnClickListener {
                    app.settings.removeMac(mac.host, mac.port)
                    renderSavedMacs()
                    toast(getString(R.string.my_macs_deleted))
                }
            }
            row.addView(del, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            macsContainer.addView(row)
        }
    }

    private fun fillForm() {
        val host = findViewById<View>(android.R.id.content).findViewWithTag<EditText>("host")
        val port = findViewById<View>(android.R.id.content).findViewWithTag<EditText>("port")
        val token = findViewById<View>(android.R.id.content).findViewWithTag<EditText>("token")
        if (app.settings.host.isNotEmpty()) host.setText(app.settings.host)
        if (app.settings.port != 9700) port.setText(app.settings.port.toString())
        if (app.settings.token.isNotEmpty()) token.setText(app.settings.token)
    }

    private fun startDiscovery() {
        statusText.text = getString(R.string.discovering)
        foundItems.clear()
        foundContainer.removeAllViews()
        discovery.start(object : NsdDiscovery.Callback {
            override fun onFound(service: NsdDiscovery.Found) {
                if (foundItems.any { it.name == service.name }) return
                foundItems.add(service)
                val row = Button(this@MainActivity).apply {
                    text = getString(R.string.found_item, service.name, service.host, service.port.toString())
                    setOnClickListener {
                        app.settings.host = service.host
                        app.settings.port = service.port
                        // token 仍需手动/扫码获取（不随广播下发）
                        fillForm()
                        toast(getString(R.string.found_selected, service.name))
                    }
                }
                foundContainer.addView(row)
                statusText.text = getString(R.string.found_count, foundItems.size)
            }
            override fun onLost(name: String) {
                foundItems.removeAll { it.name == name }
            }
            override fun onError(kind: NsdDiscovery.ErrorKind, errorCode: Int, detail: String?) {
                statusText.text = when (kind) {
                    NsdDiscovery.ErrorKind.START_FAILED -> getString(R.string.nsd_start_failed_fmt, errorCode)
                    NsdDiscovery.ErrorKind.RESOLVE_FAILED -> getString(R.string.nsd_resolve_failed_fmt, detail ?: "")
                }
            }
        })
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_QR && resultCode == RESULT_OK) {
            val content = data?.getStringExtra("content") ?: return
            val info = com.macscreen.core.PairingUri.parse(content)
            if (info == null) {
                toast(getString(R.string.qr_bad_content, content.take(80)))
                return
            }
            app.settings.host = info.host
            app.settings.port = info.port
            app.settings.token = info.token
            app.settings.pairKey = info.pairKey   // T44：QR 带外下发握手密钥
            fillForm()
            openScreen()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_CAMERA && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            startActivityForResult(Intent(this, QRScanActivity::class.java), REQ_QR)
        }
    }

    private fun openScreen() {
        startActivity(Intent(this, ScreenActivity::class.java))
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val REQ_QR = 101
        private const val REQ_CAMERA = 102
    }
}

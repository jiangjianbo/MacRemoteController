package com.macscreen.client

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.net.nsd.NsdManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.DividerItemDecoration
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.macscreen.core.SavedMac

/** 连接主界面（T66 Material 3）：自动发现 / 扫码配对 / 手动输入 / 我的电脑（左滑删除+撤销）。 */
class MainActivity : BaseActivity() {

    private lateinit var app: ClientApp
    private lateinit var discovery: NsdDiscovery
    private lateinit var statusText: TextView
    private lateinit var foundContainer: LinearLayout
    private lateinit var macsRecycler: RecyclerView
    private lateinit var macsEmpty: TextView
    private lateinit var root: LinearLayout
    private lateinit var macsAdapter: SavedMacsAdapter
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

    private fun label(text: String, size: Float = 15f, bold: Boolean = false, secondary: Boolean = false): TextView =
        TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(if (secondary) UiTheme.textSecondary(this@MainActivity) else UiTheme.text(this@MainActivity))
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    /** 区段标题（居中小字 + 上下留白，弱化处理）。 */
    private fun sectionHeader(textRes: Int): TextView =
        label(getString(textRes), 14f, secondary = true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, dp(8))
        }

    /** Material 按钮层级（T66）：filled 主操作 / tonal 次要 / text 弱操作。 */
    private fun materialButton(textRes: Int, kind: Kind, onClick: () -> Unit): MaterialButton {
        // material 无 materialTextButtonStyle attr；M3 主题把 appcompat 的
        // borderlessButtonStyle 映射到 Widget.Material3.Button.TextButton，用它取文字按钮。
        val attr = when (kind) {
            Kind.FILLED -> com.google.android.material.R.attr.materialButtonStyle
            Kind.TONAL -> com.google.android.material.R.attr.materialButtonTonalStyle
            Kind.TEXT -> androidx.appcompat.R.attr.borderlessButtonStyle
        }
        return MaterialButton(this, null, attr).apply {
            text = getString(textRes)
            isAllCaps = false
            setOnClickListener { onClick() }
        }
    }

    private enum class Kind { FILLED, TONAL, TEXT }

    /** OutlinedBox 文本框（M3 规范外观）：浮动 hint + 主题描边。 */
    private fun textField(hintRes: Int, configure: TextInputEditText.() -> Unit): TextInputLayout {
        val layout = TextInputLayout(this)
        layout.boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
        layout.hint = getString(hintRes)
        val edit = TextInputEditText(this)
        edit.configure()
        layout.addView(edit, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return layout
    }

    /** 可点按列表行的水波纹背景（取主题 attr 资源，避免写死平台 drawable）。 */
    private fun rippleBackground(): android.graphics.drawable.Drawable? {
        val tv = TypedValue()
        theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
        return getDrawable(tv.resourceId)
    }

    private fun buildUi() {
        val toolbar = MaterialToolbar(this).apply { title = getString(R.string.app_title) }

        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        installSystemBarInsets(root)   // T66 edge-to-edge：顶栏垫状态栏、底部垫导航栏

        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(16))
        }

        statusText = label(getString(R.string.main_subtitle), 14f, secondary = true)
        statusText.setPadding(0, dp(4), 0, dp(12))
        content.addView(statusText)

        // 自动发现（text 弱操作）
        content.addView(materialButton(R.string.discover_btn, Kind.TEXT) { startDiscovery() })
        foundContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(foundContainer)

        // 手动连接
        content.addView(sectionHeader(R.string.manual_section))
        val hostEdit = textField(R.string.hint_host) {
            inputType = android.text.InputType.TYPE_CLASS_PHONE
            tag = "host"
        }
        val portEdit = textField(R.string.hint_port) {
            inputType = android.text.InputType.TYPE_CLASS_PHONE
            tag = "port"
        }
        val tokenEdit = textField(R.string.hint_token) {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            tag = "token"
        }
        content.addView(hostEdit); content.addView(portEdit); content.addView(tokenEdit)

        content.addView(materialButton(R.string.btn_connect, Kind.FILLED) {
            val host = hostEdit.editText?.text.toString().trim()
            val port = portEdit.editText?.text.toString().trim().toIntOrNull() ?: 9700
            val token = tokenEdit.editText?.text.toString().trim()
            if (host.isEmpty() || token.isEmpty()) {
                toast(getString(R.string.err_need_host_token))
                return@materialButton
            }
            if (app.settings.pairKey.isEmpty()) {
                toast(getString(R.string.err_need_pair_key))
                return@materialButton
            }
            app.settings.host = host
            app.settings.port = port
            app.settings.token = token
            openScreen()
        }.apply { layoutParams = contentMarginTop(dp(4)) })

        content.addView(materialButton(R.string.btn_qr_pair, Kind.TONAL) {
            if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                startActivityForResult(Intent(this@MainActivity, QRScanActivity::class.java), REQ_QR)
            } else {
                requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_CAMERA)
            }
        }.apply { layoutParams = contentMarginTop(dp(8)) })

        // 我的电脑（T43 直连；T66 左滑删除 + 撤销 Snackbar）
        content.addView(sectionHeader(R.string.my_macs_section))
        macsRecycler = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            isNestedScrollingEnabled = false   // 包在 ScrollView 里按内容高度展开
            addItemDecoration(DividerItemDecoration(this@MainActivity, DividerItemDecoration.VERTICAL))
        }
        macsAdapter = SavedMacsAdapter(onClick = { mac -> connectSaved(mac) })
        macsRecycler.adapter = macsAdapter
        attachSwipeDelete(macsRecycler, macsAdapter)
        content.addView(macsRecycler)
        macsEmpty = label(getString(R.string.my_macs_empty), 13f, secondary = true)
        macsEmpty.setPadding(dp(8), dp(4), dp(8), dp(4))
        content.addView(macsEmpty)

        content.addView(materialButton(R.string.btn_voice_settings, Kind.TEXT) {
            startActivity(Intent(this@MainActivity, SettingsActivity::class.java))
        }.apply { layoutParams = contentMarginTop(dp(8)) })

        scroll.addView(content, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(toolbar, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        refreshSavedMacs()
    }

    /**
     * 左滑删除（T66）：列表行本身只承载内容，滑动时在 RecyclerView 画布上绘制
     * colorError 衬底与垃圾桶图标（Material 列表删除惯例），松手删除并给撤销 Snackbar。
     */
    private fun attachSwipeDelete(recycler: RecyclerView, adapter: SavedMacsAdapter) {
        val bgPaint = Paint().apply { color = UiTheme.error(this@MainActivity) }
        val trash = getDrawable(R.drawable.ic_delete)!!.mutate()
        val callback = object : ItemTouchHelper.SimpleCallback(0, ItemTouchHelper.LEFT) {
            override fun onMove(rv: RecyclerView, vh: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder) = false
            override fun onSwiped(vh: RecyclerView.ViewHolder, dir: Int) {
                macsAdapter.deleteAt(vh.adapterPosition)?.let { deleteMac(it) }
            }
            override fun onChildDraw(c: Canvas, rv: RecyclerView, vh: RecyclerView.ViewHolder,
                                     dX: Float, dY: Float, actionState: Int, isCurrentlyActive: Boolean) {
                if (actionState == ItemTouchHelper.ACTION_STATE_SWIPE && dX < 0) {
                    val v = vh.itemView
                    // 已滑出的左侧区域画红色衬底，垃圾桶图标垂直居中、贴内容右缘
                    val revealed = RectF(v.right + dX, v.top.toFloat(), v.right.toFloat(), v.bottom.toFloat())
                    c.drawRect(revealed, bgPaint)
                    val side = (v.bottom - v.top - trash.intrinsicHeight) / 2f
                    val iconRight = (v.right + dX).toInt() - dp(12)
                    trash.setBounds(iconRight - trash.intrinsicWidth, (v.top + side).toInt(),
                        iconRight, (v.top + side + trash.intrinsicHeight).toInt())
                    trash.draw(c)
                }
                super.onChildDraw(c, rv, vh, dX, dY, actionState, isCurrentlyActive)
            }
        }
        ItemTouchHelper(callback).attachToRecyclerView(recycler)
    }

    private fun contentMarginTop(v: Int) = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = v }

    private fun connectSaved(mac: SavedMac) {
        if (app.settings.pairKey.isEmpty()) {
            toast(getString(R.string.err_need_pair_key))
            return
        }
        app.settings.host = mac.host
        app.settings.port = mac.port
        app.settings.token = ""  // 专用令牌路径，无需全局配对令牌
        openScreen()
    }

    /** 左滑删除：立即落盘 + Snackbar 撤销（撤销把记录写回，列表即时恢复）。 */
    private fun deleteMac(mac: SavedMac) {
        app.settings.removeMac(mac.host, mac.port)
        refreshSavedMacs()
        Snackbar.make(root, getString(R.string.my_macs_deleted), Snackbar.LENGTH_LONG)
            .setAction(getString(R.string.action_undo)) {
                app.settings.saveMac(mac)
                refreshSavedMacs()
            }
            .show()
    }

    /** 从存储刷新「我的电脑」列表与空态。 */
    private fun refreshSavedMacs() {
        val macs = app.settings.savedMacs()
        macsAdapter.submit(macs)
        macsEmpty.visibility = if (macs.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun fillForm() {
        val host = root.findViewWithTag<TextInputEditText>("host")
        val port = root.findViewWithTag<TextInputEditText>("port")
        val token = root.findViewWithTag<TextInputEditText>("token")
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
                // 列表行（非按钮）：名称 + host:port，点按仅回填表单
                val row = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    background = rippleBackground()
                    isClickable = true
                    isFocusable = true
                }
                val title = label(service.name, 15f)
                val sub = label("${service.host}:${service.port}", 13f, secondary = true)
                row.addView(title); row.addView(sub)
                row.setOnClickListener {
                    app.settings.host = service.host
                    app.settings.port = service.port
                    // token 仍需手动/扫码获取（不随广播下发）
                    fillForm()
                    toast(getString(R.string.found_selected, service.name))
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

/** 「我的电脑」列表适配器：行=名称(机型)+host:port；删除由 ItemTouchHelper 左滑触发。 */
private class SavedMacsAdapter(val onClick: (SavedMac) -> Unit) :
    RecyclerView.Adapter<SavedMacsAdapter.Holder>() {

    private val items = mutableListOf<SavedMac>()

    fun submit(macs: List<SavedMac>) {
        items.clear()
        items.addAll(macs)
        notifyDataSetChanged()
    }

    fun macAt(position: Int): SavedMac? = items.getOrNull(position)

    fun deleteAt(position: Int) = macAt(position)

    class Holder(val row: LinearLayout, val title: TextView, val sub: TextView) :
        RecyclerView.ViewHolder(row)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val ctx = parent.context
        val dp = { v: Int -> (v * ctx.resources.displayMetrics.density).toInt() }
        val title = TextView(ctx).apply {
            textSize = 15f
            setTextColor(UiTheme.text(ctx))
        }
        val sub = TextView(ctx).apply {
            textSize = 13f
            setTextColor(UiTheme.textSecondary(ctx))
            setPadding(0, dp(2), 0, 0)
        }
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
            val tv = TypedValue()
            ctx.theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
            background = ctx.getDrawable(tv.resourceId)
            isClickable = true
            isFocusable = true
            addView(title); addView(sub)
        }
        return Holder(row, title, sub)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val mac = items[position]
        holder.title.text = buildString {
            if (mac.name.isNotEmpty()) append(mac.name)
            if (mac.macModel.isNotEmpty()) {
                append(if (isEmpty()) "" else "（")
                append(mac.macModel)
                append("）")
            }
        }.ifEmpty { "${mac.host}:${mac.port}" }
        holder.sub.text = "${mac.host}:${mac.port}"
        holder.row.setOnClickListener { onClick(mac) }
    }
}

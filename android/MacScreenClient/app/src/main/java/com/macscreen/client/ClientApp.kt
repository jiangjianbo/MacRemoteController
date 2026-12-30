package com.macscreen.client

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.appcompat.app.AppCompatDelegate
import com.macscreen.core.MacConnection
import com.macscreen.core.SavedMac
import com.macscreen.core.voice.CloudTranscriberConfig
import com.macscreen.core.voice.RomProfile
import com.macscreen.core.voice.VoiceAdapterKind
import com.macscreen.core.voice.VoiceAdapterSelector
import com.macscreen.core.voice.VoiceMode

/** 全局状态：连接单例 + 设置。 */
class ClientApp : Application() {

    lateinit var settings: AppSettings
        private set

    /** 当前连接（Activity 之间共享）。 */
    var connection: MacConnection? = null

    /** ROM 画像（T52）：启动时采集一次，语音适配器选择与握手上报 osVersion 共用。 */
    lateinit var romProfile: RomProfile
        private set

    /** 本地语音适配器种类：按 ROM 画像在启动时选定，一次选定全程复用。 */
    lateinit var voiceAdapterKind: VoiceAdapterKind
        private set

    override fun onCreate() {
        super.onCreate()
        // T71：日志文件持久化最先初始化——其后所有日志（含崩溃钩子的栈）都进上报文件，
        // 下次启动连接后按游标补报
        AppLog.init(this)
        // T69：夜间模式真源在 AppCompatDelegate——首个 Activity 创建前按 prefs 预设全局夜模式
        // （AppLocale.setNight 负责运行期切档；手动覆盖 attachBaseContext 的 uiMode 会被
        // AppCompatDelegate 的 UNSPECIFIED→FOLLOW_SYSTEM 语义改写，见 AppLocale 类注释）
        AppCompatDelegate.setDefaultNightMode(AppLocale.toDelegateNightMode(AppLocale.currentNight(this)))
        settings = AppSettings(getSharedPreferences("macscreen", Context.MODE_PRIVATE))
        // T52 适配器选型：启动时获得手机操作系统名称/ROM 版本等画像，据此选适配器
        romProfile = DeviceProfileProbe.profile()
        voiceAdapterKind = VoiceAdapterSelector.select(romProfile)
        AppLog.i("ClientApp", "ROM 画像：${romProfile.summary()}，本地语音适配器：${voiceAdapterKind.label()}")
        installCrashLogger()
    }

    /**
     * 全局崩溃捕获：任何线程的未捕获异常先落盘 crash.log（内部 + 应用专属外部目录，
     * 用户无需 adb 用文件管理器即可取到），再交给系统默认处理（保留崩溃对话框/进程终止）。
     */
    private fun installCrashLogger() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val sb = StringBuilder()
                sb.append("==== ").append(java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
                    .format(java.util.Date())).append("  thread=").append(thread.name).append('\n')
                sb.append(android.util.Log.getStackTraceString(throwable)).append('\n')
                val text = sb.toString()
                AppLog.e("Crash", "未捕获异常 thread=${thread.name}", throwable)
                val dir = getExternalFilesDir(null)
                try { java.io.File(dir, "crash.log").appendText(text) } catch (_: Exception) {}
                try { java.io.File(filesDir, "crash.log").appendText(text) } catch (_: Exception) {}
            } catch (_: Throwable) {}
            previous?.uncaughtException(thread, throwable)
        }
    }
}

/** SharedPreferences 封装。 */
class AppSettings(private val prefs: SharedPreferences) {

    init {
        // T79：旧版本默认端口 9700 一次性迁移到新默认 6607（用户显式改过的其它端口保留）。
        if (!prefs.getBoolean("portMigrated6607", false)) {
            if (prefs.contains("port") && prefs.getInt("port", 0) == 9700) {
                prefs.edit().putInt("port", 6607).apply()
            }
            prefs.edit().putBoolean("portMigrated6607", true).apply()
        }
    }

    var host: String
        get() = prefs.getString("host", "") ?: ""
        set(v) { prefs.edit().putString("host", v).apply() }

    var port: Int
        get() = prefs.getInt("port", 6607)
        set(v) { prefs.edit().putInt("port", v).apply() }

    var token: String
        get() = prefs.getString("token", "") ?: ""
        set(v) { prefs.edit().putString("token", v).apply() }

    var deviceName: String
        get() = prefs.getString("deviceName", android.os.Build.MODEL ?: "phone") ?: "phone"
        set(v) { prefs.edit().putString("deviceName", v).apply() }

    /** 安装级稳定 UUID（T43：Mac 端设备目录主键），首次访问生成后不变。 */
    val deviceId: String
        get() {
            var id = prefs.getString("deviceId", null)
            if (id == null) {
                id = java.util.UUID.randomUUID().toString()
                prefs.edit().putString("deviceId", id).apply()
            }
            return id
        }

    /** 专用令牌（Mac 签发，免扫码直连用）。 */
    var deviceToken: String
        get() = prefs.getString("deviceToken", "") ?: ""
        set(v) { prefs.edit().putString("deviceToken", v).apply() }

    /** 握手加密密钥（T44：QR 带外下发；无密钥无法连接）。 */
    var pairKey: String
        get() = prefs.getString("pairKey", "") ?: ""
        set(v) { prefs.edit().putString("pairKey", v).apply() }

    /** 已连接电脑列表（T43）：读取（JSON → 列表）。 */
    fun savedMacs(): List<SavedMac> =
        SavedMac.listFromJson(prefs.getString("savedMacs", "") ?: "")

    /** 保存电脑记录：按 host:port 去重更新（不存在则新增）。 */
    fun saveMac(record: SavedMac) {
        val rest = savedMacs().filterNot { it.host == record.host && it.port == record.port }
        prefs.edit().putString("savedMacs", SavedMac.listToJson(rest + record)).apply()
    }

    /** 删除电脑记录。 */
    fun removeMac(host: String, port: Int) {
        val rest = savedMacs().filterNot { it.host == host && it.port == port }
        prefs.edit().putString("savedMacs", SavedMac.listToJson(rest)).apply()
    }

    /**
     * 语音模式（T53）：builtin（内置语音识别）/ localmodel（本地识别模型）/
     * cloud（云端转写）。存储沿用 voiceEngine 键；遗留 "local"（原本地识别）
     * 读作 builtin，保证老用户升级后行为不变。
     */
    var voiceMode: VoiceMode
        get() = VoiceMode.fromStored(prefs.getString("voiceEngine", null))
        set(v) { prefs.edit().putString("voiceEngine", v.storageValue).apply() }

    /** 内置语音识别指定引擎包名（T53）；"" = 系统默认引擎。 */
    var builtinEnginePkg: String
        get() = prefs.getString("builtinEnginePkg", "") ?: ""
        set(v) { prefs.edit().putString("builtinEnginePkg", v).apply() }

    /** 本地识别模型语言 tag（T53）；"" = 跟随系统语言（离线优先）。 */
    var localModelTag: String
        get() = prefs.getString("localModelTag", "") ?: ""
        set(v) { prefs.edit().putString("localModelTag", v).apply() }

    var cloudUrl: String
        get() = prefs.getString("cloudUrl", "") ?: ""
        set(v) { prefs.edit().putString("cloudUrl", v).apply() }

    var cloudApiKey: String
        get() = prefs.getString("cloudApiKey", "") ?: ""
        set(v) { prefs.edit().putString("cloudApiKey", v).apply() }

    var cloudModel: String
        get() = prefs.getString("cloudModel", "whisper-1") ?: "whisper-1"
        set(v) { prefs.edit().putString("cloudModel", v).apply() }

    var cloudStyle: String
        get() = prefs.getString("cloudStyle", "openai") ?: "openai"
        set(v) { prefs.edit().putString("cloudStyle", v).apply() }

    /**
     * 本地大模型服务地址（T59）：OpenAI 兼容本地端点根地址，如 Google AI Edge Gallery
     * Edge Server（社区 fork 默认 8888 端口）、Ollama（11434）等——仅约定协议不绑定厂商。
     */
    var localLlmUrl: String
        get() = prefs.getString("localLlmUrl", "http://127.0.0.1:8888")
            ?: "http://127.0.0.1:8888"
        set(v) { prefs.edit().putString("localLlmUrl", v).apply() }

    /** 本地大模型名（T59）；"" = 使用时经 /v1/models 探测取首个。 */
    var localLlmModel: String
        get() = prefs.getString("localLlmModel", "") ?: ""
        set(v) { prefs.edit().putString("localLlmModel", v).apply() }

    /** 语音识别完成后是否追加回车（submit）。 */
    var voiceSubmit: Boolean
        get() = prefs.getBoolean("voiceSubmit", false)
        set(v) { prefs.edit().putBoolean("voiceSubmit", v).apply() }

    /** 调试日志上报（T55）：连接期间把 AppLog 缓冲周期发往电脑端落盘；默认开。 */
    var debugLogUpload: Boolean
        get() = prefs.getBoolean("debugLogUpload", true)
        set(v) { prefs.edit().putBoolean("debugLogUpload", v).apply() }

    /** 云端转写配置（T62：识别语言跟随当前界面语言，由调用方传入）。 */
    fun cloudTranscriberConfig(language: String): CloudTranscriberConfig = CloudTranscriberConfig(
        url = cloudUrl,
        apiKey = cloudApiKey,
        model = cloudModel,
        style = cloudStyle,
        language = language,
        responseField = if (cloudStyle == "raw") "text" else "text",
    )
}

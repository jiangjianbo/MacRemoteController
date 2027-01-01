package com.macscreen.client

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * APK 下载与安装（T46/T80 自动更新）：按 hello-ack 下发的下载地址（release Mac 为 GitHub
 * Release 资产直链 apkUrl，debug Mac 为本地文件分享 http://<Mac>:<apkPort>/file）下载到
 * 公共「下载」目录，完成后自动拉起系统安装器。
 *
 * - API 29+：MediaStore.Downloads 写公共下载目录，无需存储权限；本 app 拥有该 content URI，
 *   可直接 FLAG_GRANT_READ_URI_PERMISSION 授权给系统安装器。
 * - API 26~28：写公共下载目录 File + FileProvider 共享，需调用方先取得
 *   WRITE_EXTERNAL_STORAGE 运行时权限（Manifest 声明 maxSdkVersion=28）。
 *
 * 「自动安装」的边界：系统级安装确认（含「安装未知应用」授权）由系统弹窗引导，无法也不应
 * 绕过；未授权时先跳系统设置页，授权返回后由调用方在 onResume 里继续拉起安装器。
 */
object ApkUpdater {

    private const val TAG = "ApkUpdater"
    const val APK_MIME = "application/vnd.android.package-archive"
    const val DISPLAY_NAME = "LAN-Mac-Controller-update.apk"

    /** 下载回调（全部在主线程回调）。 */
    interface Callbacks {
        /** 下载进度 0~100（Mac 未回 Content-Length 时不回调）。 */
        fun onProgress(percent: Int)
        /** 下载完成，uri 可直接交给 [install]。 */
        fun onDone(uri: Uri)
        fun onError(message: String)
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private fun main(block: () -> Unit) { mainHandler.post(block) }

    /** 本机已安装客户端的 versionCode（比较新旧用）。 */
    fun installedVersionCode(context: Context): Int {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        return if (Build.VERSION.SDK_INT >= 28) info.longVersionCode.toInt()
               else @Suppress("DEPRECATION") info.versionCode
    }

    /** 本机已安装客户端的版本名（提示框展示用）。 */
    fun installedVersionName(context: Context): String =
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: ""

    /**
     * 后台线程下载（回调在主线程）。url 为完整 http(s) 下载地址（见 core ApkUpdateUrl.resolve）。
     * 重复下载会先清掉旧的 MediaStore 条目 / 覆盖旧文件，不产生副本。
     */
    fun download(context: Context, url: String, callbacks: Callbacks) {
        val appContext = context.applicationContext
        Thread {
            try {
                AppLog.i(TAG, "开始下载：$url")
                val conn = URL(url).openConnection() as HttpURLConnection
                conn.connectTimeout = 8000
                conn.readTimeout = 30_000
                conn.instanceFollowRedirects = true
                conn.setRequestProperty("User-Agent", "MacScreenClient")
                try {
                    if (conn.responseCode != 200) throw IOException("HTTP ${conn.responseCode}")
                    val total = conn.contentLengthLong
                    val sink = openSink(appContext)
                    sink.output.use { out ->
                        conn.inputStream.use { input ->
                            val buf = ByteArray(64 * 1024)
                            var done = 0L
                            var lastLogged = -25
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                done += n
                                if (total > 0) {
                                    val percent = (done * 100 / total).toInt().coerceIn(0, 100)
                                    if (percent - lastLogged >= 25 || percent == 100) {
                                        lastLogged = percent
                                        AppLog.i(TAG, "下载进度 $percent%（$done/$total 字节）")
                                    }
                                    main { callbacks.onProgress(percent) }
                                }
                            }
                        }
                    }
                    AppLog.i(TAG, "下载完成，准备交给安装器")
                    main { callbacks.onDone(sink.uri()) }
                } finally {
                    conn.disconnect()
                }
            } catch (e: Exception) {
                AppLog.e(TAG, "下载失败：${e.message ?: e.javaClass.simpleName}", e)
                main { callbacks.onError(e.message ?: e.javaClass.simpleName) }
            }
        }.start()
    }

    /** 下载目标：API 29+ MediaStore.Downloads；26~28 公共下载目录 File。 */
    private class Sink(val output: java.io.OutputStream, val uri: () -> Uri)

    private fun openSink(context: Context): Sink {
        return if (Build.VERSION.SDK_INT >= 29) {
            // 同名旧条目先删，避免每次下载都生成 " (1)" 副本
            context.contentResolver.delete(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                "${MediaStore.Downloads.DISPLAY_NAME}=?", arrayOf(DISPLAY_NAME))
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, DISPLAY_NAME)
                put(MediaStore.Downloads.MIME_TYPE, APK_MIME)
            }
            val uri = context.contentResolver
                .insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("无法在下载目录创建文件")
            val out = context.contentResolver.openOutputStream(uri)
                ?: throw IOException("无法写入下载目录")
            Sink(out) { uri }
        } else {
            @Suppress("DEPRECATION")
            val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            dir.mkdirs()
            val file = File(dir, DISPLAY_NAME)
            Sink(FileOutputStream(file)) {
                FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            }
        }
    }

    /**
     * 拉起系统安装器。返回 false = 缺「安装未知应用」授权（已跳系统设置页），
     * 调用方在 onResume 检测授权返回后用同一 uri 重试。
     */
    fun install(context: Context, uri: Uri): Boolean {
        val appContext = context.applicationContext
        if (!appContext.packageManager.canRequestPackageInstalls()) {
            AppLog.w(TAG, "缺少「安装未知应用」授权，跳系统设置页")
            val intent = Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${appContext.packageName}"))
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            appContext.startActivity(intent)
            return false
        }
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, APK_MIME)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        appContext.startActivity(intent)
        AppLog.i(TAG, "已拉起系统安装器：uri=$uri")
        return true
    }
}

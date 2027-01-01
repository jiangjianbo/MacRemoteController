package com.macscreen.client

import android.content.Context
import android.util.Log
import com.macscreen.core.CursorLogFile
import com.macscreen.core.CursorStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/**
 * 上报日志缓冲（T55 调试，T71 持久化补报，T74 逻辑下沉 core）：包装 android.util.Log，
 * 日志行双写——内存环形缓冲 + 本地文件（filesDir/logs/app.log，write-through，崩溃/被杀
 * 不丢）；连接建立后由 ScreenActivity 周期经 `upload-log` 批量发往电脑端落盘。
 *
 * 游标/轮转/UTF-8 边界逻辑在 core [CursorLogFile]（纯 JVM 可测，崩溃补报/轮转/半个汉字
 * 场景均有单测钉死）；本类只做 Android 侧粘合：logcat 镜像、内存环形缓冲、SharedPreferences
 * 游标存储、文件不可用时退回内存语义。
 */
object AppLog {
    private const val MAX_LINES = 600
    private const val MAX_LINE_CHARS = 600
    private const val MAX_BATCH_BYTES = 64_000   // 单批上限（协议 Mac 端 256KB payload 内，JSON 转义有放大）
    private const val SOFT_MAX_BYTES = 2L * 1024 * 1024
    private const val HARD_MAX_BYTES = 8L * 1024 * 1024

    private val lock = Any()
    private val lines = ArrayDeque<String>()
    private val stamp = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    private var logFile: CursorLogFile? = null

    /**
     * 进程启动时初始化（ClientApp.onCreate 最先调用）：加载游标、必要时轮转旧文件；
     * init 之前已进内存缓冲的早期日志在此补写进文件，不丢（轮转先行，避免早期日志被
     * 轮进 .old 失去补报资格）。
     */
    fun init(context: Context) = synchronized(lock) {
        if (logFile != null) return
        val prefs = context.getSharedPreferences("applog", Context.MODE_PRIVATE)
        val dir = File(context.filesDir, "logs").apply { mkdirs() }
        val store = object : CursorStore {
            override fun get(): Long =
                try { prefs.getLong("upload_cursor", 0L) } catch (_: Exception) { 0L }
            override fun set(value: Long) {
                try { prefs.edit().putLong("upload_cursor", value).apply() } catch (_: Exception) {}
            }
        }
        val f = CursorLogFile(File(dir, "app.log"), store,
            softMaxBytes = SOFT_MAX_BYTES, hardMaxBytes = HARD_MAX_BYTES,
            maxBatchBytes = MAX_BATCH_BYTES)
        f.init()
        if (lines.isNotEmpty()) {
            for (line in lines) f.append(line)
            lines.clear()
        }
        logFile = f
    }

    fun i(tag: String, msg: String) = write("I", tag, msg)

    fun w(tag: String, msg: String) = write("W", tag, msg)

    fun e(tag: String, msg: String, tr: Throwable? = null) =
        write("E", tag, if (tr != null) "$msg\n${Log.getStackTraceString(tr)}" else msg)

    /** 同时写 logcat、内存缓冲与本地文件；超长行截断，防异常输出灌爆缓冲/文件。 */
    private fun write(level: String, tag: String, msg: String) {
        try {
            Log.println(
                when (level) { "W" -> Log.WARN; "E" -> Log.ERROR; else -> Log.INFO },
                tag, msg)
        } catch (_: Throwable) {}
        val clipped = if (msg.length > MAX_LINE_CHARS) msg.take(MAX_LINE_CHARS) + "…(截断)" else msg
        synchronized(lock) {
            // T87：SimpleDateFormat 非线程安全，复用实例的格式化统一放在锁内
            val line = "${stamp.format(Date())} $level/$tag: $clipped"
            lines.addLast(line)
            while (lines.size > MAX_LINES) lines.removeFirst()
            // write-through 落盘：崩溃/被杀后下次启动可补报（T71）
            try { logFile?.append(line) } catch (_: Exception) {}
        }
    }

    /** 取走下一批待上报日志（文件游标处起，单批上限内）；文件不可用时退回 T55 内存缓冲语义。 */
    fun takePending(): String? = synchronized(lock) {
        val f = logFile
        if (f == null || !f.exists()) return legacyTakePending()
        f.takePending()
    }
    /** 文件不可用（init 未调/存储异常）时退回 T55 内存缓冲语义，行为不劣化。 */
    private fun legacyTakePending(): String? {
        if (lines.isEmpty()) return null
        val sb = StringBuilder()
        val it = lines.iterator()
        while (it.hasNext() && sb.length < MAX_BATCH_BYTES) {
            sb.append(it.next()).append('\n')
            it.remove()
        }
        return sb.toString()
    }
}

package com.macscreen.client

import android.util.Log
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/**
 * 上报日志缓冲（T55 调试）：包装 android.util.Log，把日志行存入内存环形缓冲；
 * 连接建立后由 ScreenActivity 周期经 `upload-log` 批量发往电脑端落盘。
 * 进程被杀/崩溃路径不保证送达（崩溃仍以本地 crash.log 为准）。
 */
object AppLog {
    private const val MAX_LINES = 600
    private const val MAX_LINE_CHARS = 600
    private const val MAX_BATCH_CHARS = 8_000
    private val lock = Any()
    private val lines = ArrayDeque<String>()
    private val stamp = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    fun i(tag: String, msg: String) = write("I", tag, msg)

    fun w(tag: String, msg: String) = write("W", tag, msg)

    fun e(tag: String, msg: String, tr: Throwable? = null) =
        write("E", tag, if (tr != null) "$msg\n${Log.getStackTraceString(tr)}" else msg)

    /** 同时写 logcat 与上报缓冲；超长行截断，防异常输出灌爆缓冲。 */
    private fun write(level: String, tag: String, msg: String) {
        try {
            Log.println(
                when (level) { "W" -> Log.WARN; "E" -> Log.ERROR; else -> Log.INFO },
                tag, msg)
        } catch (_: Throwable) {}
        val clipped = if (msg.length > MAX_LINE_CHARS) msg.take(MAX_LINE_CHARS) + "…(截断)" else msg
        synchronized(lock) {
            lines.addLast("${stamp.format(Date())} $level/$tag: $clipped")
            while (lines.size > MAX_LINES) lines.removeFirst()
        }
    }

    /** 取走缓冲里的日志（多行文本，单批上限内）；无内容返回 null。 */
    fun takePending(): String? = synchronized(lock) {
        if (lines.isEmpty()) return null
        val sb = StringBuilder()
        val it = lines.iterator()
        while (it.hasNext() && sb.length < MAX_BATCH_CHARS) {
            sb.append(it.next()).append('\n')
            it.remove()
        }
        sb.toString()
    }
}

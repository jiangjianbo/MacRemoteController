package com.macscreen.client

import android.content.Context
import android.util.Log
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.charset.CharsetDecoder
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/**
 * 上报日志缓冲（T55 调试，T71 持久化补报）：包装 android.util.Log，日志行双写
 * ——内存环形缓冲 + 本地文件（filesDir/logs/app.log，write-through，崩溃/被杀不丢）；
 * 连接建立后由 ScreenActivity 周期经 `upload-log` 批量发往电脑端落盘。
 *
 * T71 上报游标：SharedPreferences 记「已上报到的字节偏移」，[takePending] 改为从文件
 * 游标处取下一批（跨启动生效）——上次上报之后的新日志（含崩溃栈：ClientApp 崩溃钩子
 * 会调 AppLog.e("Crash",…)，栈随 write-through 进文件）在下次启动连接后按序补齐，
 * 先补旧账再发新账，日志报全。
 *
 * 丢失窗口说明：发送是 fire-and-forget（协议无回执），游标在取批时前移——「发送失败
 * 丢该批」与 T55 内存缓冲「取走即删、发送失败丢失」一致，不劣化；换来的正是崩溃/
 * 被杀场景下日志可补报。
 *
 * 轮转（init 时执行）：app.log 超过 SOFT_MAX 且游标已追平（全部上报过）→ 重命名为
 * .old 后重新开始；长期未连电脑涨到 HARD_MAX → 强制轮转（.old 中未上报的尾部放弃，
 * 保护存储不无限增长）。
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

    private var logFile: File? = null
    private var prefs: android.content.SharedPreferences? = null
    private var cursor = 0L   // 已上报到的字节偏移（app.log 内）

    /**
     * 进程启动时初始化（ClientApp.onCreate 最先调用）：加载游标、必要时轮转旧文件；
     * init 之前已进内存缓冲的早期日志在此补写进文件，不丢。
     */
    fun init(context: Context) = synchronized(lock) {
        if (logFile != null) return
        prefs = context.getSharedPreferences("applog", Context.MODE_PRIVATE)
        cursor = prefs?.getLong("upload_cursor", 0L) ?: 0L
        val dir = File(context.filesDir, "logs").apply { mkdirs() }
        val f = File(dir, "app.log")
        if (lines.isNotEmpty()) {
            try { f.appendText(lines.joinToString("", postfix = "\n")) } catch (_: Exception) {}
            lines.clear()
        }
        if (f.exists()) {
            if (cursor > f.length()) cursor = 0L   // 文件被外部清掉等异常：从头补发
            if ((f.length() > SOFT_MAX_BYTES && cursor >= f.length()) || f.length() > HARD_MAX_BYTES) {
                // 追平了才软轮转（未上报尾部不丢）；涨到硬上限则强制轮转
                File(dir, "app.log.old").delete()
                f.renameTo(File(dir, "app.log.old"))
                cursor = 0L
                saveCursor()
            }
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
        val line = "${stamp.format(Date())} $level/$tag: $clipped\n"
        synchronized(lock) {
            lines.addLast(line.trimEnd('\n'))
            while (lines.size > MAX_LINES) lines.removeFirst()
            // write-through 落盘：崩溃/被杀后下次启动可补报（T71）
            try { logFile?.appendText(line) } catch (_: Exception) {}
        }
    }

    /** 取走下一批待上报日志（文件游标处起，单批上限内）；无内容返回 null。 */
    fun takePending(): String? = synchronized(lock) {
        val f = logFile
        if (f == null || !f.exists()) return legacyTakePending()
        val size = f.length()
        if (cursor >= size) return null
        val want = minOf(size - cursor, MAX_BATCH_BYTES.toLong()).toInt()
        val raw = ByteArray(want)
        var read = 0
        try {
            RandomAccessFile(f, "r").use { raf ->
                raf.seek(cursor)
                read = raf.read(raw)
            }
        } catch (_: Exception) { return null }
        if (read <= 0) return null
        // 批尾若截在 UTF-8 多字节字符中间，回退到字符边界（我们只追加不覆盖，此段内容稳定）
        var len = read
        var text: String? = null
        while (len > 0 && text == null) {
            text = try {
                val dec: CharsetDecoder = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                dec.decode(ByteBuffer.wrap(raw, 0, len)).toString()
            } catch (_: Exception) { len--; null }
        }
        if (text == null) return null
        cursor += text.toByteArray(StandardCharsets.UTF_8).size
        saveCursor()
        text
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

    private fun saveCursor() {
        try { prefs?.edit()?.putLong("upload_cursor", cursor)?.apply() } catch (_: Exception) {}
    }
}

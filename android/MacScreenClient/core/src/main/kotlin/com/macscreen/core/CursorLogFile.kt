package com.macscreen.core

import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/** 上报游标持久化：app 侧用 SharedPreferences 实现，测试用内存实现。 */
interface CursorStore {
    fun get(): Long
    fun set(value: Long)
}

/**
 * 调试日志持久化 + 上报游标（T71，纯 JVM 可测）：日志行 write-through 追加 [file]
 * （崩溃/被杀不丢已写行），[takePending] 从「已上报字节偏移」处取下一批——跨启动/跨连接
 * 生效，上次上报之后的新日志（含崩溃栈）在下次连接后按序补齐，先补旧账再发新账。
 *
 * 丢失窗口说明：发送方 fire-and-forget（协议无回执），游标在取批时前移——「发送失败丢该批」
 * 与旧内存缓冲「取走即删、发送失败丢失」一致，不劣化。
 *
 * 轮转（[init] 时执行）：文件超过 [softMaxBytes] 且游标已追平（全部上报过）→ 重命名为
 * `<name>.old` 重新开始；涨到 [hardMaxBytes] → 强制轮转（.old 中未上报尾部放弃，保护存储）。
 * 游标越过文件大小（异常）→ 归零重读。
 *
 * UTF-8 边界：批尾截在多字节字符中间时按字节回退到字符边界，让下一批完整取回（半个汉字
 * 不丢不乱）。
 *
 * T87：追加写入复用同一个 [FileOutputStream]（不逐行 open/close），每次 write 直接走系统
 * 调用保持 write-through；轮转/关闭前释放句柄再重命名，之后按需重开新文件。
 */
class CursorLogFile(
    private val file: File,
    private val cursorStore: CursorStore,
    private val softMaxBytes: Long = 2L * 1024 * 1024,
    private val hardMaxBytes: Long = 8L * 1024 * 1024,
    private val maxBatchBytes: Int = 64_000,
) {
    private val lock = Any()
    private var initialized = false
    private var appendOut: FileOutputStream? = null

    /** 幂等初始化：游标异常归零 + 按需轮转。 */
    fun init() = synchronized(lock) {
        if (initialized) return
        initialized = true
        if (cursorStore.get() > if (file.exists()) file.length() else 0L) {
            // 文件被外部清掉/替换等异常：从头补发
            cursorStore.set(0)
        }
        rotateIfNeeded()
    }

    /** 追加一行（含换行由本类负责）。复用追加句柄，write-through 不丢崩溃前日志。 */
    fun append(line: String) {
        synchronized(lock) {
            val bytes = (line + "\n").toByteArray(Charsets.UTF_8)
            val out = ensureAppendStream()
            try {
                out.write(bytes)
            } catch (e: Exception) {
                closeAppendStream()
                throw e
            }
        }
    }

    /** 关闭追加写入句柄（幂等）；轮转前必须调用，避免句柄指向旧 inode。 */
    fun close() {
        synchronized(lock) { closeAppendStream() }
    }

    private fun ensureAppendStream(): FileOutputStream {
        val existing = appendOut
        if (existing != null && file.exists()) return existing
        closeAppendStream()
        file.parentFile?.mkdirs()
        return FileOutputStream(file, true).also { appendOut = it }
    }

    private fun closeAppendStream() {
        try { appendOut?.close() } catch (_: Exception) {}
        appendOut = null
    }

    /** 日志文件是否已存在（调用方据此选择文件语义或退回内存缓冲语义）。 */
    fun exists(): Boolean = file.exists()

    /** 取走下一批待上报文本（游标处起、单批上限内、UTF-8 边界安全）；无内容返回 null。 */
    fun takePending(): String? = synchronized(lock) {
        if (!file.exists()) return null
        var cursor = cursorStore.get().coerceAtLeast(0L)
        if (cursor > file.length()) cursor = 0L
        val remaining = (file.length() - cursor).toInt()
        if (remaining <= 0) return null
        val len = minOf(remaining, maxBatchBytes)
        val raw = ByteArray(len)
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(cursor)
            raf.readFully(raw, 0, len)
        }
        var n = len
        var text: String? = null
        while (n > 0 && text == null) {
            text = try {
                val dec = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                dec.decode(ByteBuffer.wrap(raw, 0, n)).toString()
            } catch (_: CharacterCodingException) {
                n--   // 批尾截在多字节字符中间：回退到字符边界，下一批完整取回
                null
            }
        }
        if (text == null) return null
        cursorStore.set(cursor + n.toLong())
        return text
    }

    private fun rotateIfNeeded() {
        if (!file.exists()) return
        val size = file.length()
        val cursor = cursorStore.get()
        if ((size > softMaxBytes && cursor >= size) || size > hardMaxBytes) {
            closeAppendStream()
            val old = File(file.parentFile, file.name + ".old")
            old.delete()
            file.renameTo(old)
            cursorStore.set(0)
        }
    }
}

package com.macscreen.core

import java.nio.file.Files
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * T71/T74：日志持久化补报回归防线。钉死语义：
 * - 游标推进不重不漏（先补旧账再发新账——用户需求「上次上报之后的新日志，下次启动先补报」）；
 * - 跨实例（崩溃/重启模拟）补报：未上报的行在新实例 init 后仍能取到；
 * - UTF-8 多字节批尾回退（半个汉字不丢不乱）；
 * - 游标越过文件大小归零；软轮转（追平才轮转）/硬轮转（强制）。
 */
class CursorLogFileTest {

    private lateinit var dir: File
    private lateinit var file: File
    private lateinit var store: MemStore

    private class MemStore(var v: Long = 0L) : CursorStore {
        override fun get() = v
        override fun set(value: Long) { v = value }
    }

    @BeforeTest
    fun setUp() {
        dir = Files.createTempDirectory("cursorlog").toFile()
        file = File(dir, "app.log")
        store = MemStore()
    }

    @AfterTest
    fun tearDown() {
        dir.listFiles()?.forEach { it.delete() }
        dir.delete()
    }

    /** 基本流：追加→取批→游标推进；新追加只在下一批出现，不重不漏。 */
    @Test
    fun appendTakeNoDupNoLoss() {
        val log = CursorLogFile(file, store)
        log.append("line-1")
        log.append("line-2")
        val first = log.takePending()
        assertNotNull(first)
        assertTrue(first.contains("line-1") && first.contains("line-2"), "首批应含全部旧账")
        assertNull(log.takePending(), "游标追平后无待报")
        log.append("line-3")
        val second = log.takePending()
        assertNotNull(second)
        assertTrue(second.contains("line-3"))
        assertFalse(second.contains("line-1"), "已上报过的行不得重发")
    }

    /** T71 核心场景：写完未上报即「崩溃」→ 新实例（同文件同游标存储）init 后补报全部。 */
    @Test
    fun crossInstanceSupplementAfterCrash() {
        CursorLogFile(file, store).apply {
            append("crash-before-1")
            append("crash-before-2")
            // 不 takePending，直接「进程死亡」
        }
        val reborn = CursorLogFile(file, store)
        reborn.init()
        val batch = reborn.takePending()
        assertNotNull(batch, "崩溃前未上报的行必须在下次启动补报")
        assertTrue(batch.contains("crash-before-1") && batch.contains("crash-before-2"))
    }

    /** UTF-8 批尾截在汉字中间：回退到字符边界，下一批完整取回，半个汉字不丢不乱。 */
    @Test
    fun utf8BoundaryFallback() {
        // "汉字汉字\n" = 4×3B + 1B = 13B；批上限 10B 必截在第 4 个汉字中间
        val log = CursorLogFile(file, store, maxBatchBytes = 10)
        log.append("汉字汉字")
        val first = log.takePending()
        assertEquals("汉字汉", first, "批尾半个汉字按字节回退")
        val second = log.takePending()
        assertNotNull(second)
        assertTrue(second.startsWith("字"), "剩余部分下一批完整取回")
        assertFalse(second.contains('\uFFFD'), "不得出现替换符（乱码）")
        assertNull(log.takePending())
    }

    /** ASCII 批尾按字节切（单字节字符无回退），游标按实际字节推进。 */
    @Test
    fun asciiSplitsByByte() {
        val log = CursorLogFile(file, store, maxBatchBytes = 4)
        log.append("abcdefghij")
        assertEquals("abcd", log.takePending())
        assertEquals("efgh", log.takePending())
        assertEquals("ij\n", log.takePending())
        assertNull(log.takePending())
    }

    /** 游标越过文件大小（文件被外部清掉等异常）：归零重读，日志不丢。 */
    @Test
    fun cursorBeyondFileSizeResetsToZero() {
        val log = CursorLogFile(file, store)
        log.append("keep-me")
        store.set(999L)
        log.init()
        val batch = log.takePending()
        assertNotNull(batch)
        assertTrue(batch.contains("keep-me"))
    }

    /** 软轮转只在游标追平时执行（未上报尾部不丢）。 */
    @Test
    fun softRotationOnlyWhenCaughtUp() {
        val log = CursorLogFile(file, store, softMaxBytes = 20, hardMaxBytes = 100)
        log.append("0123456789")
        log.append("0123456789")
        log.append("0123456789")   // 33B > 软上限 20B，游标 0 未追平
        log.init()
        assertTrue(file.exists(), "游标未追平不得软轮转")
        // 追平游标后重启 init → 轮转
        while (log.takePending() != null) { /* 模拟上报追平 */ }
        val after = CursorLogFile(file, store, softMaxBytes = 20, hardMaxBytes = 100)
        after.init()
        assertFalse(file.exists(), "追平后软轮转把 app.log 挪走")
        assertTrue(File(dir, "app.log.old").exists(), "旧文件落 .old")
        assertNull(after.takePending(), "轮转后从头开始（无内容）")
    }

    /** 硬轮转：超过硬上限时即使游标未追平也强制轮转（保护存储）。 */
    @Test
    fun hardRotationForces() {
        val log = CursorLogFile(file, store, softMaxBytes = 20, hardMaxBytes = 30)
        repeat(4) { log.append("0123456789") }   // 44B > 硬上限，游标 0 未追平
        log.init()
        assertFalse(file.exists(), "超硬上限强制轮转")
        assertTrue(File(dir, "app.log.old").exists())
        assertNull(log.takePending())
    }

    /** 单批上限：取批不超过 maxBatchBytes 对应的字节数（UTF-8 边界内）。 */
    @Test
    fun batchLimitRespected() {
        val log = CursorLogFile(file, store, maxBatchBytes = 16)
        repeat(5) { log.append("0123456789") }   // 每行 11B
        var total = 0
        var batches = 0
        while (true) {
            val b = log.takePending() ?: break
            total += b.toByteArray(Charsets.UTF_8).size
            batches++
            assertTrue(batches < 10, "不得死循环")
        }
        assertEquals(55, total, "分批不丢字节")
        assertTrue(batches >= 4, "单批上限应导致多批")
    }

    /** T87 复用追加句柄：轮转后继续 append 写入新文件，旧文件保留 .old；不丢行。 */
    @Test
    fun appendAfterRotationWritesNewFileWithReusedHandle() {
        val log = CursorLogFile(file, store, softMaxBytes = 10, hardMaxBytes = 100)
        log.append("old-line-abcdef")   // 16B > softMax
        while (log.takePending() != null) { /* 追平游标 */ }
        val reborn = CursorLogFile(file, store, softMaxBytes = 10, hardMaxBytes = 100)
        reborn.init()   // 追平且超软上限 → 轮转
        assertFalse(file.exists())
        assertTrue(File(dir, "app.log.old").exists())
        reborn.append("new-1")
        reborn.append("new-2")
        assertTrue(file.exists(), "轮转后复用写入路径应重建 app.log")
        val content = file.readText()
        assertTrue(content.contains("new-1") && content.contains("new-2"))
        assertFalse(content.contains("old-line"), "旧内容只在 .old")
        val batch = reborn.takePending()
        assertNotNull(batch)
        assertTrue(batch.indexOf("new-1") < batch.indexOf("new-2"), "顺序保持")
        assertNull(reborn.takePending())
        reborn.close()
    }

    /** T87 连续多行复用同一句柄：大量追加后一次性补报，内容完整无截断。 */
    @Test
    fun manyAppendsThroughReusedHandleStayIntact() {
        val log = CursorLogFile(file, store)
        val expected = (1..200).joinToString("\n") { "line-$it" }
        repeat(200) { log.append("line-${it + 1}") }
        val batch = log.takePending()
        assertEquals(expected + "\n", batch)
        log.close()
    }
}

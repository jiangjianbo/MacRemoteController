package com.macscreen.core

/**
 * H.264 Annex-B 访问单元解析（纯 JVM 逻辑，与 Mac 端 H264AnnexB 输出对齐）。
 * Mac 端 VideoToolbox 输出的每个访问单元格式：若干「4 字节起始码 00 00 00 01 + NAL」；
 * 首帧/每个 IDR 前内嵌 SPS(7)/PPS(8)。供 app 层解码器探测参数集与 IDR。
 */
object H264Au {

    /** NAL 载荷（不含起始码）。 */
    data class Nal(val type: Int, val bytes: ByteArray)

    const val NAL_SLICE = 1
    const val NAL_IDR = 5
    const val NAL_SPS = 7
    const val NAL_PPS = 8

    /**
     * 扫描访问单元中的全部 NAL。H.264 防竞争字节保证 NAL 载荷内不会出现
     * 00 00 01 序列，按起始码搜索边界是安全的；坏数据（无起始码/空 NAL）静默跳过。
     */
    fun scan(accessUnit: ByteArray): List<Nal> {
        val out = mutableListOf<Nal>()
        walkNals(accessUnit) { type, data, from, to -> out.add(Nal(type, data.copyOfRange(from, to))) }
        return out
    }

    /** 取访问单元中首个指定类型的 NAL（如 SPS/PPS，MediaCodec csd 用）。 */
    fun findNal(accessUnit: ByteArray, nalType: Int): ByteArray? {
        var found: ByteArray? = null
        walkNals(accessUnit) { type, data, from, to ->
            if (found == null && type == nalType) found = data.copyOfRange(from, to)
            found == null
        }
        return found
    }

    /** 访问单元是否为 IDR（关键帧）：含 NAL 5 或携带参数集的首帧。 */
    fun isIDR(accessUnit: ByteArray): Boolean = hasNalType(accessUnit, NAL_IDR)

    /** 访问单元是否内嵌 SPS（Mac 端仅首个访问单元与每个 IDR 前会带）。 */
    fun hasSps(accessUnit: ByteArray): Boolean = hasNalType(accessUnit, NAL_SPS)

    /** 单趟无分配探测指定类型的 NAL（找到即提前退出）。 */
    private fun hasNalType(accessUnit: ByteArray, nalType: Int): Boolean {
        var found = false
        walkNals(accessUnit) { type, _, _, _ ->
            if (type == nalType) found = true
            !found
        }
        return found
    }

    /**
     * 单趟遍历 NAL（不复制载荷）：回调返回 false 时提前终止。
     * [from] 为 NAL 起始下标（起始码后），[to] 为下一个起始码位置（不含）。
     */
    private inline fun walkNals(accessUnit: ByteArray, visit: (type: Int, data: ByteArray, from: Int, to: Int) -> Boolean) {
        val n = accessUnit.size
        var i = 0
        while (i + 3 <= n) {
            val scLen = startCodeLength(accessUnit, i)
            if (scLen == 0) { i++; continue }
            val nalStart = i + scLen
            val next = nextStartCode(accessUnit, nalStart)
            if (next > nalStart) {
                val type = accessUnit[nalStart].toInt() and 0x1F
                if (!visit(type, accessUnit, nalStart, next)) return
            }
            if (next <= i) return
            i = next
        }
    }

    /** 起始码长度：4 字节 00 00 00 01 或 3 字节 00 00 01；0 表示不在起始码。 */
    private fun startCodeLength(data: ByteArray, i: Int): Int {
        val n = data.size
        if (i + 3 < n && data[i] == 0.toByte() && data[i + 1] == 0.toByte() &&
            data[i + 2] == 0.toByte() && data[i + 3] == 1.toByte()) return 4
        if (i + 2 < n && data[i] == 0.toByte() && data[i + 1] == 0.toByte() &&
            data[i + 2] == 1.toByte()) return 3
        return 0
    }

    /** 找 [from] 起的下一个起始码；4 字节形式的前导 0x00 归入起始码（回退一位）。 */
    private fun nextStartCode(data: ByteArray, from: Int): Int {
        val n = data.size
        var j = from
        while (j + 2 < n) {
            if (data[j] == 0.toByte() && data[j + 1] == 0.toByte() && data[j + 2] == 1.toByte()) {
                return if (j > from && data[j - 1] == 0.toByte()) j - 1 else j
            }
            j++
        }
        return n
    }
}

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
        var i = 0
        while (i + 3 <= accessUnit.size) {
            // 起始码：4 字节 00 00 00 01 或 3 字节 00 00 01
            val scLen = when {
                accessUnit[i] == 0.toByte() && accessUnit[i + 1] == 0.toByte() &&
                    accessUnit[i + 2] == 0.toByte() && accessUnit[i + 3] == 1.toByte() -> 4
                accessUnit[i] == 0.toByte() && accessUnit[i + 1] == 0.toByte() &&
                    accessUnit[i + 2] == 1.toByte() -> 3
                else -> 0
            }
            if (scLen == 0) { i++; continue }
            val nalStart = i + scLen
            // 找下一个起始码（含 3/4 字节形式，回退处理 4 字节形式的前导 0x00）
            var next = accessUnit.size
            var j = nalStart
            while (j + 2 < accessUnit.size) {
                if (accessUnit[j] == 0.toByte() && accessUnit[j + 1] == 0.toByte() &&
                    accessUnit[j + 2] == 1.toByte()) {
                    next = if (j > nalStart && accessUnit[j - 1] == 0.toByte()) j - 1 else j
                    break
                }
                j++
            }
            if (next > nalStart) {
                out.add(Nal(accessUnit[nalStart].toInt() and 0x1F,
                            accessUnit.copyOfRange(nalStart, next)))
            }
            i = next
        }
        return out
    }

    /** 取访问单元中首个指定类型的 NAL（如 SPS/PPS，MediaCodec csd 用）。 */
    fun findNal(accessUnit: ByteArray, nalType: Int): ByteArray? =
        scan(accessUnit).firstOrNull { it.type == nalType }?.bytes

    /** 访问单元是否为 IDR（关键帧）：含 NAL 5 或携带参数集的首帧。 */
    fun isIDR(accessUnit: ByteArray): Boolean =
        scan(accessUnit).any { it.type == NAL_IDR }

    /** 访问单元是否内嵌 SPS（Mac 端仅首个访问单元与每个 IDR 前会带）。 */
    fun hasSps(accessUnit: ByteArray): Boolean =
        scan(accessUnit).any { it.type == NAL_SPS }
}

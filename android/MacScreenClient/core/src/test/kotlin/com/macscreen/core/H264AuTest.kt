package com.macscreen.core

import kotlin.test.*

class H264AuTest {

    private fun au(vararg nals: ByteArray): ByteArray {
        val out = mutableListOf<Byte>()
        for (nal in nals) {
            out += listOf<Byte>(0, 0, 0, 1)
            out += nal.toList()
        }
        return out.toByteArray()
    }

    @Test
    fun scanSplitsParameterSetsAndSlice() {
        val sps = byteArrayOf(0x67, 0x42, 0xC0.toByte(), 0x1E)
        val pps = byteArrayOf(0x68, 0xCE.toByte(), 0x3C, 0x80.toByte())
        val idr = byteArrayOf(0x65, 0x88.toByte(), 0x84.toByte(), 0x00, 0x10)
        val nals = H264Au.scan(au(sps, pps, idr))
        assertEquals(3, nals.size)
        assertEquals(H264Au.NAL_SPS, nals[0].type)
        assertContentEquals(sps, nals[0].bytes)
        assertEquals(H264Au.NAL_PPS, nals[1].type)
        assertEquals(H264Au.NAL_IDR, nals[2].type)
        assertContentEquals(idr, nals[2].bytes)
    }

    @Test
    fun scanSingleSlice() {
        val slice = byteArrayOf(0x41, 0x9A.toByte(), 0x02)
        val nals = H264Au.scan(au(slice))
        assertEquals(1, nals.size)
        assertEquals(H264Au.NAL_SLICE, nals[0].type)
        assertContentEquals(slice, nals[0].bytes)
    }

    @Test
    fun scanToleratesThreeByteStartCode() {
        // 部分编码器输出 3 字节起始码 00 00 01
        val data = byteArrayOf(0, 0, 1, 0x65, 0x11.toByte())
        val nals = H264Au.scan(data)
        assertEquals(1, nals.size)
        assertEquals(H264Au.NAL_IDR, nals[0].type)
        assertContentEquals(byteArrayOf(0x65, 0x11.toByte()), nals[0].bytes)
    }

    @Test
    fun scanGarbageReturnsEmpty() {
        assertTrue(H264Au.scan(ByteArray(0)).isEmpty())
        assertTrue(H264Au.scan(byteArrayOf(1, 2, 3, 4, 5)).isEmpty())
        assertTrue(H264Au.scan(byteArrayOf(0, 0, 0, 1)).isEmpty(), "起始码后无载荷应跳过")
    }

    @Test
    fun findNalReturnsFirstMatch() {
        val sps = byteArrayOf(0x67, 0x42)
        val auBytes = au(sps, byteArrayOf(0x68, 0xCE.toByte()))
        assertContentEquals(sps, H264Au.findNal(auBytes, H264Au.NAL_SPS)!!)
        assertNull(H264Au.findNal(auBytes, H264Au.NAL_IDR))
    }

    @Test
    fun isIDRAndHasSps() {
        val idrAu = au(byteArrayOf(0x67, 0x42), byteArrayOf(0x68, 0xCE.toByte()), byteArrayOf(0x65, 0x88.toByte()))
        val interAu = au(byteArrayOf(0x41, 0x9A.toByte()))
        assertTrue(H264Au.isIDR(idrAu))
        assertTrue(H264Au.hasSps(idrAu))
        assertFalse(H264Au.isIDR(interAu))
        assertFalse(H264Au.hasSps(interAu))
    }

    @Test
    fun trailingZeroBytesDoNotCrashOrProduceNal() {
        // T86 修复：尾部恰为 00 00 00 时起始码探测不得越界
        val trailing = byteArrayOf(0, 0, 0)
        assertTrue(H264Au.scan(trailing).isEmpty())
        assertFalse(H264Au.isIDR(trailing))
        assertFalse(H264Au.hasSps(trailing))
        assertNull(H264Au.findNal(trailing, H264Au.NAL_SPS))

        val validThenZeros = au(byteArrayOf(0x65, 0x11.toByte())) + byteArrayOf(0, 0, 0)
        assertTrue(H264Au.isIDR(validThenZeros))
        assertEquals(1, H264Au.scan(validThenZeros).size)
    }

    @Test
    fun scanSkipsEmptyNalAndToleratesExtraZeroBeforeStartCode() {
        val sps = byteArrayOf(0x67, 0x42, 0x01)
        val pps = byteArrayOf(0x68, 0xCE.toByte())
        // 前导零 + 4 字节起始码 + SPS + 4 字节起始码 + 空 NAL + 3 字节起始码 + PPS
        val data = byteArrayOf(0, 0, 0, 0, 1) + sps +
            byteArrayOf(0, 0, 0, 1, 0, 0, 1) + pps
        val nals = H264Au.scan(data)
        assertEquals(listOf(H264Au.NAL_SPS, H264Au.NAL_PPS), nals.map { it.type })
        assertContentEquals(sps, nals[0].bytes)
        assertContentEquals(pps, nals[1].bytes)
        assertContentEquals(pps, H264Au.findNal(data, H264Au.NAL_PPS)!!)
    }
}

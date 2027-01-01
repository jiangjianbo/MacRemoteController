package com.macscreen.core

import kotlin.test.*

class ProtocolTest {
    @Test
    fun encodeMatchesSwiftBytes() {
        // 互操作向量：Swift 端 ProtocolFrame.json(["op":"ping"]).encoded() 的精确字节
        val payload = """{"op":"ping"}""".toByteArray(Charsets.UTF_8)
        val expected = byteArrayOf(
            0x4D, 0x53, 0x01, 0x00,
            payload.size.toByte(), 0x00, 0x00, 0x00,
        ) + payload
        val frame = ProtocolFrame.json(Requests.ping())
        assertEquals(expected.toList(), frame.encoded().toList())
    }

    @Test
    fun roundtrip() {
        val frame = ProtocolFrame.jpeg(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x01, 0xFF.toByte(), 0xD9.toByte()))
        val decoder = FrameDecoder()
        val frames = decoder.feed(frame.encoded())
        assertEquals(1, frames.size)
        assertEquals(frame, frames[0])
    }

    @Test
    fun multipleFramesInOneChunk() {
        val f1 = ProtocolFrame.json("""{"a":1}""".toByteArray())
        val f2 = ProtocolFrame.jpeg(byteArrayOf(1, 2, 3))
        val decoder = FrameDecoder()
        val frames = decoder.feed(f1.encoded() + f2.encoded())
        assertEquals(listOf(f1, f2), frames)
    }

    @Test
    fun splitAcrossChunks() {
        val payload = ByteArray(200) { (it % 251).toByte() }
        val frame = ProtocolFrame(ProtocolFrame.Kind.JSON, payload)
        val bytes = frame.encoded()
        val decoder = FrameDecoder()
        val collected = mutableListOf<ProtocolFrame>()
        for (b in bytes) {
            collected += decoder.feed(byteArrayOf(b))
        }
        assertEquals(listOf(frame), collected)
    }

    @Test
    fun corruptMagicResyncs() {
        val good = ProtocolFrame.json("""{"a":1}""".toByteArray()).encoded()
        val decoder = FrameDecoder()
        val frames = decoder.feed(byteArrayOf(0x00, 0x11, 0x22) + good)
        assertEquals(1, frames.size)
        assertEquals(3, decoder.droppedBytes)
    }

    @Test
    fun oversizedLengthDropped() {
        val evil = byteArrayOf(0x4D, 0x53, 0x01, 0x00, 0x00, 0x00, 0x00, 0x0A.toByte()) // 100MB
        val good = ProtocolFrame.json("""{"a":1}""".toByteArray()).encoded()
        val decoder = FrameDecoder()
        val frames = decoder.feed(evil + good)
        assertEquals(1, frames.size, "超长帧应被丢弃，后续帧可解出")
        assertTrue(decoder.droppedBytes > 0)
    }

    @Test
    fun jpegFrameHeaderKind() {
        val header = FrameHeader.parse(
            ProtocolFrame.jpeg(ByteArray(3)).encoded(), 0,
            ProtocolFrame.HEADER_SIZE + 3,
        )
        assertNotNull(header)
        assertEquals(ProtocolFrame.Kind.JPEG, header.kind)
        assertEquals(3, header.length)
    }

    @Test
    fun h264FrameRoundtrip() {
        val au = byteArrayOf(0, 0, 0, 1, 0x67, 0x42, 0xC0.toByte(), 0, 0, 0, 1, 0x65, 0x11)
        val frame = ProtocolFrame.h264(au)
        assertEquals(ProtocolFrame.Kind.H264, frame.kind)
        assertEquals(0x03, frame.kind.value, "H.264 kind 应为 0x03（与 Mac 端对齐）")
        val decoder = FrameDecoder()
        val frames = decoder.feed(frame.encoded())
        assertEquals(listOf(frame), frames)
    }

    @Test
    fun bufferedBytesTracksPartialFrameAndResetClears() {
        val frame = ProtocolFrame.h264(ByteArray(100) { it.toByte() })
        val bytes = frame.encoded()
        val decoder = FrameDecoder()
        assertTrue(decoder.feed(bytes, 0, 10).isEmpty())
        assertEquals(10, decoder.bufferedBytes)
        val frames = decoder.feed(bytes, 10, bytes.size - 10)
        assertEquals(listOf(frame), frames)
        assertEquals(0, decoder.bufferedBytes, "完整解出后不应残留缓冲")

        assertTrue(decoder.feed(bytes, 0, 5).isEmpty())
        assertEquals(5, decoder.bufferedBytes)
        decoder.reset()
        assertEquals(0, decoder.bufferedBytes)
    }

    @Test
    fun largeFrameAcrossManyChunksAndBackToBackFrames() {
        // 大于初始 1024 字节容量，触发扩容/压缩路径；分片 + 粘包混合
        val big = ProtocolFrame.jpeg(ByteArray(5000) { (it * 31 % 251).toByte() })
        val small1 = ProtocolFrame.json("""{"a":1}""".toByteArray())
        val small2 = ProtocolFrame.json("""{"b":2}""".toByteArray())
        val blob = big.encoded() + small1.encoded() + small2.encoded()
        val decoder = FrameDecoder()
        val out = mutableListOf<ProtocolFrame>()
        var offset = 0
        var step = 37
        while (offset < blob.size) {
            val n = minOf(step, blob.size - offset)
            out += decoder.feed(blob, offset, n)
            offset += n
            step = (step * 7 + 11) % 4096 + 17
        }
        assertEquals(listOf(big, small1, small2), out)
        assertEquals(0, decoder.bufferedBytes)
    }

    @Test
    fun corruptBytesBetweenFramesResyncWithReusableBuffer() {
        val decoder = FrameDecoder()
        val f1 = ProtocolFrame.json("""{"n":1}""".toByteArray())
        val f2 = ProtocolFrame.json("""{"n":2}""".toByteArray())
        val garbage = ByteArray(20) { (0x30 + it).toByte() }
        val first = decoder.feed(f1.encoded() + garbage, 0, f1.encoded().size + garbage.size)
        assertEquals(listOf(f1), first)
        // 尾后仍有垃圾（< 8 字节时保留等待更多数据），补上 f2 后跳过垃圾解出 f2
        val second = decoder.feed(f2.encoded())
        assertEquals(listOf(f2), second)
        assertTrue(decoder.droppedBytes >= garbage.size)
    }

    @Test
    fun inputBufferMutationDoesNotAffectDecodedPayload() {
        val source = ProtocolFrame.json("""{"k":"v"}""".toByteArray()).encoded()
        val decoder = FrameDecoder()
        val frames = decoder.feed(source)
        source.fill(0)
        assertEquals(ProtocolFrame.json("""{"k":"v"}""".toByteArray()), frames[0],
            "解码结果应独立于调用方后续修改的输入数组")
    }
}

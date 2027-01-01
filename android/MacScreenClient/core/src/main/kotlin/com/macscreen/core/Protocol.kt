package com.macscreen.core

/**
 * 通信协议帧（与 macOS 端一致）：
 * ```
 * 偏移 长度 内容
 * 0   2    magic 'M''S'
 * 2   1    kind: 0x01=JSON, 0x02=JPEG, 0x03=H.264 Annex-B 访问单元
 * 3   1    flags(保留, 0)
 * 4   4    payload 长度 uint32 小端
 * 8   N    payload
 * ```
 */
data class ProtocolFrame(val kind: Kind, val payload: ByteArray) {
    enum class Kind(val value: Int) {
        JSON(0x01), JPEG(0x02), H264(0x03);

        companion object {
            fun from(value: Int): Kind? = entries.firstOrNull { it.value == value }
        }
    }

    companion object {
        const val HEADER_SIZE = 8
        const val MAX_PAYLOAD = 64 * 1024 * 1024

        fun json(jsonBytes: ByteArray): ProtocolFrame = ProtocolFrame(Kind.JSON, jsonBytes)

        fun jpeg(bytes: ByteArray): ProtocolFrame = ProtocolFrame(Kind.JPEG, bytes)

        fun h264(annexBAccessUnit: ByteArray): ProtocolFrame = ProtocolFrame(Kind.H264, annexBAccessUnit)
    }

    fun encoded(): ByteArray {
        val out = ByteArray(HEADER_SIZE + payload.size)
        out[0] = 0x4D; out[1] = 0x53
        out[2] = kind.value.toByte()
        out[3] = 0
        val len = payload.size
        out[4] = (len and 0xFF).toByte()
        out[5] = ((len shr 8) and 0xFF).toByte()
        out[6] = ((len shr 16) and 0xFF).toByte()
        out[7] = ((len shr 24) and 0xFF).toByte()
        payload.copyInto(out, HEADER_SIZE)
        return out
    }

    override fun equals(other: Any?): Boolean =
        other is ProtocolFrame && other.kind == kind && other.payload.contentEquals(payload)

    override fun hashCode(): Int = kind.hashCode() * 31 + payload.contentHashCode()
}

/** 头部解析结果。 */
data class FrameHeader(val kind: ProtocolFrame.Kind, val length: Int) {
    companion object {
        fun parse(buf: ByteArray, offset: Int = 0, available: Int): FrameHeader? {
            if (available < ProtocolFrame.HEADER_SIZE) return null
            if (buf[offset] != 0x4D.toByte() || buf[offset + 1] != 0x53.toByte()) return null
            val kind = ProtocolFrame.Kind.from(buf[offset + 2].toInt() and 0xFF) ?: return null
            val len = (buf[offset + 4].toInt() and 0xFF) or
                      ((buf[offset + 5].toInt() and 0xFF) shl 8) or
                      ((buf[offset + 6].toInt() and 0xFF) shl 16) or
                      ((buf[offset + 7].toInt() and 0xFF) shl 24)
            return FrameHeader(kind, len)
        }
    }
}

/**
 * 增量解码器：容忍分片、粘包、坏数据（逐字节滑动重同步）。
 * T86：内部维护可复用字节缓冲 + 读偏移 [start]/写偏移 [end]，解析不移动未消费区，
 * 坏数据只前移 [start]（不再 copyOfRange 整个缓冲），每次 feed 最多在收尾压缩一次剩余字节；
 * 完整帧输入零整块拷贝（payload 本身仍需新建结果数组）。
 */
class FrameDecoder {
    private var buffer = ByteArray(0)
    private var start = 0
    private var end = 0
    /** 因无法同步而丢弃的字节数。 */
    var droppedBytes = 0
        private set

    val bufferedBytes: Int get() = end - start

    fun feed(data: ByteArray, offset: Int = 0, length: Int = data.size - offset): List<ProtocolFrame> {
        if (length > 0) {
            val remaining = end - start
            // 尾部容量不足时：先把已消费前缀清掉（常见于上批留半帧后的新块），仍不足再扩容
            if (buffer.size - end < length) {
                if (start > 0) {
                    System.arraycopy(buffer, start, buffer, 0, remaining)
                    start = 0
                    end = remaining
                }
                if (buffer.size - end < length) {
                    val required = end + length
                    val grown = maxOf(required, maxOf(1024, buffer.size * 2))
                    val next = ByteArray(grown)
                    if (remaining > 0) System.arraycopy(buffer, start, next, 0, remaining)
                    buffer = next
                    start = 0
                    end = remaining
                }
            }
            System.arraycopy(data, offset, buffer, end, length)
            end += length
        }

        val frames = mutableListOf<ProtocolFrame>()
        while (end - start >= ProtocolFrame.HEADER_SIZE) {
            val header = FrameHeader.parse(buffer, start, end - start)
            if (header == null) {
                start++
                droppedBytes++
                continue
            }
            if (header.length > ProtocolFrame.MAX_PAYLOAD) {
                start++
                droppedBytes++
                continue
            }
            val total = ProtocolFrame.HEADER_SIZE + header.length
            if (end - start < total) break
            val payload = buffer.copyOfRange(start + ProtocolFrame.HEADER_SIZE, start + total)
            frames.add(ProtocolFrame(header.kind, payload))
            start += total
        }

        if (start == end) {
            // 缓冲区完全消费：重置偏移，保留底层数组容量供后续复用
            start = 0
            end = 0
        }
        // 仍有未消费的半帧时保留 start 偏移，不逐次 feed 压缩搬运；
        // 只有下次追加容量不足时才在 feed 入口压缩一次。
        return frames
    }

    fun reset() {
        buffer = ByteArray(0)
        start = 0
        end = 0
    }
}

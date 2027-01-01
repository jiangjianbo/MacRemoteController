import Foundation

// MARK: - H.264 Annex-B 工具（纯逻辑可测）

/// H.264 NAL 工具：AVCC（长度前缀）→ Annex-B（起始码）转换与 NAL 类型探测。
/// VTCompressionSession 输出为 AVCC 格式，手机端 MediaCodec 需要 Annex-B 流。
public enum H264AnnexB {
    public static let startCode: [UInt8] = [0x00, 0x00, 0x00, 0x01]

    /// NAL 类型（nal_unit_type：1=非IDR切片 5=IDR 7=SPS 8=PPS）。
    public static func nalType(of nal: ArraySlice<UInt8>) -> UInt8 {
        guard let first = nal.first else { return 0 }
        return first & 0x1F
    }

    /// AVCC 访问单元 → Annex-B 访问单元，同时报告是否含 IDR 切片。
    /// AVCC 布局：若干「4 字节大端长度 + NAL」；异常数据返回 nil（调用侧丢帧）。
    /// T86：直接读取原始连续内存（`CMBlockBuffer` 无需先拷成 `Data`），一次分配输出、
    /// 按起始码等长替换长度前缀（输出字节数 == 输入字节数），仅在复制 NAL 载荷时发生一次拷贝。
    public static func convert(avcc: Data) -> (annexB: Data, hasIDR: Bool)? {
        avcc.withUnsafeBytes { convert(bytes: $0) }
    }

    /// 直接消费原始 AVCC 字节（`H264Encoder` 从 `CMBlockBuffer` 取连续内存后调用，零 AVCC 拷贝）。
    public static func convert(bytes: UnsafeRawBufferPointer) -> (annexB: Data, hasIDR: Bool)? {
        let count = bytes.count
        guard count >= 4, let srcBase = bytes.baseAddress else { return nil }
        var out = Data(count: count)
        var hasIDR = false
        var offset = 0
        var outOffset = 0
        let ok: Bool = out.withUnsafeMutableBytes { rawDst in
            guard let dstBase = rawDst.baseAddress else { return false }
            let dst = dstBase.bindMemory(to: UInt8.self, capacity: count)
            while offset + 4 <= count {
                let length = (Int(bytes[offset]) << 24) | (Int(bytes[offset + 1]) << 16)
                    | (Int(bytes[offset + 2]) << 8) | Int(bytes[offset + 3])
                offset += 4
                guard length > 0, length <= count - offset else { return false }
                // 4 字节起始码 00 00 00 01 等长替换 4 字节长度前缀
                dst[outOffset] = 0
                dst[outOffset + 1] = 0
                dst[outOffset + 2] = 0
                dst[outOffset + 3] = 1
                outOffset += 4
                UnsafeMutableRawPointer(dstBase).advanced(by: outOffset)
                    .copyMemory(from: srcBase.advanced(by: offset), byteCount: length)
                if (bytes[offset] & 0x1F) == 5 { hasIDR = true }
                offset += length
                outOffset += length
            }
            return offset == count && outOffset > 4
        }
        guard ok else { return nil }
        return (out, hasIDR)
    }

    /// 在 Annex-B 访问单元前拼上 SPS/PPS（每个前加起始码）。
    public static func prefixingParameterSets(sps: Data, pps: Data, annexB: Data) -> Data {
        var out = Data(capacity: startCode.count * 2 + sps.count + pps.count + annexB.count)
        out.append(contentsOf: startCode)
        out.append(sps)
        out.append(contentsOf: startCode)
        out.append(pps)
        out.append(annexB)
        return out
    }
}

// MARK: - 事件驱动帧源的速率上限（纯逻辑可测）

/// CGDisplayStream 事件驱动帧源的帧率闸门：fps 设置语义为「上限」——画面变化事件可能
/// 以显示刷新率（60Hz+）到达，超出最小间隔的帧直接丢弃（实时流丢帧即最新帧，无需缓存）。
/// 静止画面时系统根本不推帧，闸门自然闲置。
struct FrameRateLimiter {
    private var lastPass: Double = .nan

    /// `time` 为帧时间戳（秒，单调）；`minInterval` 为允许的最小帧间隔。
    /// 检测到时间倒退（换显示器/睡眠唤醒导致 displayTime 跳变）时重置基准并放行，
    /// 避免此后长时间永久吞帧。
    mutating func shouldPass(at time: Double, minInterval: Double) -> Bool {
        if lastPass.isNaN || time < lastPass {
            lastPass = time
            return true
        }
        guard time - lastPass >= minInterval - 1e-9 else { return false }
        lastPass = time
        return true
    }

    mutating func reset() { lastPass = .nan }
}

// MARK: - 码率映射（纯逻辑可测）

/// quality（0.1~1.0，沿用手机端既有「画质」档位）→ H.264 目标码率。
/// 基准取每像素每帧 0.12 bit：1280×800 @12fps、quality 0.6 ≈ 0.9 Mbps。
enum BitratePolicy {
    static let minBitrate = 256_000
    static let maxBitrate = 20_000_000

    static func bitrate(width: Int, height: Int, fps: Int, quality: Double) -> Int {
        let q = min(1.0, max(0.1, quality))
        let base = Double(width * height) * Double(max(fps, 1)) * 0.12
        return min(maxBitrate, max(minBitrate, Int((base * q).rounded())))
    }
}

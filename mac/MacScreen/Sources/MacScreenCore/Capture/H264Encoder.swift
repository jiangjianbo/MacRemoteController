import Foundation
import CoreVideo
import CoreMedia
import VideoToolbox

/// VideoToolbox H.264 编码器封装：CVPixelBuffer（IOSurface 零拷贝）入，
/// Annex-B 访问单元出。硬件加速优先（Intel QuickSync / Apple 媒体引擎，创建失败自动
/// 落回软件编码器），编码走媒体引擎不占 CPU。IDR 访问单元（以及首个输出）自动内嵌
/// SPS/PPS，手机端任意时刻加入/丢包都能在下一个关键帧恢复画面。
///
/// 编码拥塞控制：VT 异步出帧，pending 上限内的帧才接收，超限直接拒收（实时流丢帧
/// 即最新帧）；调用方可用返回值感知（帧源据此不动，无需缓存）。
public final class H264Encoder {
    /// 收到一帧 Annex-B 访问单元（VT 输出回调线程调用；下游注册表广播线程安全）。
    public var onAccessUnit: ((Data) -> Void)?

    private let width: Int
    private let height: Int
    private let bitrate: Int
    private let fps: Int
    private var session: VTCompressionSession?
    /// 已入队未出帧的数量（拥塞闸门）。
    private var pending = 0
    private let maxPending = 3
    /// 是否已产出过访问单元（首帧必须带参数集，即使它不是 IDR）。
    private var hasEmitted = false
    /// 保护 session/pending/hasEmitted/finished：encode/finish/update 与 VT 输出回调在不同线程。
    private let lock = NSLock()
    private var finished = false

    /// VTCompressionSessionCreate 的 outputCallback 需要 C 函数指针，经 box 间接持有
    /// self（weak，避免回调引用环）。
    private final class Box: @unchecked Sendable {
        weak var encoder: H264Encoder?
    }
    private let box = Box()

    public init(width: Int, height: Int, fps: Int, bitrate: Int) throws {
        self.width = width
        self.height = height
        self.fps = fps
        self.bitrate = bitrate
        try createSession()
    }

    deinit {
        lock.lock()
        let s = session
        session = nil
        finished = true
        lock.unlock()
        if let s = s {
            VTCompressionSessionInvalidate(s)
        }
    }

    /// 编码一帧；返回 false 表示被拒收（会话不可用或拥塞超限），调用侧直接丢帧。
    public func encode(_ pixelBuffer: CVPixelBuffer, ptsSeconds: Double) -> Bool {
        lock.lock()
        guard !finished, let session = session, pending < maxPending else {
            lock.unlock()
            return false
        }
        pending += 1
        let status = VTCompressionSessionEncodeFrame(
            session,
            imageBuffer: pixelBuffer,
            presentationTimeStamp: CMTime(seconds: ptsSeconds, preferredTimescale: 1_000_000),
            duration: .invalid,
            frameProperties: nil,
            sourceFrameRefcon: nil,
            infoFlagsOut: nil)
        if status != noErr {
            pending -= 1
            lock.unlock()
            return false
        }
        lock.unlock()
        return true
    }

    /// T87：输出尺寸不变时动态更新帧率/码率（不重建 VT 会话）。返回属性设置是否成功。
    @discardableResult
    public func update(fps: Int, bitrate: Int) -> Bool {
        let f = max(1, fps)
        let properties: [CFString: Any] = [
            kVTCompressionPropertyKey_AverageBitRate: max(1, bitrate),
            kVTCompressionPropertyKey_ExpectedFrameRate: Int32(f),
            kVTCompressionPropertyKey_MaxKeyFrameInterval: Int32(max(f * 2, 2)),
        ]
        lock.lock()
        defer { lock.unlock() }
        guard !finished, let session = session else { return false }
        let status = VTSessionSetProperties(session, propertyDictionary: properties as CFDictionary)
        if status != noErr {
            Log.e("H264 编码器动态更新失败（fps=\(f) bitrate=\(bitrate)）：\(status)")
            return false
        }
        return true
    }

    /// 结束会话（冲刷未决帧并释放编码器）。停源时调用；之后 encode 一律拒收。
    /// 不持锁等待 VT 冲刷：先摘除 session 并置 finished，回调看到 finished 后忽略剩余帧。
    public func finish() {
        lock.lock()
        let s = session
        session = nil
        finished = true
        pending = 0
        lock.unlock()
        if let session = s {
            VTCompressionSessionCompleteFrames(session, untilPresentationTimeStamp: .invalid)
            VTCompressionSessionInvalidate(session)
        }
    }

    // MARK: - 内部

    private func createSession() throws {
        let callback: VTCompressionOutputCallback = { refCon, _, status, _, sampleBuffer in
            guard let refCon = refCon else { return }
            let box = Unmanaged<Box>.fromOpaque(refCon).takeUnretainedValue()
            box.encoder?.handleOutput(status: status, sampleBuffer: sampleBuffer)
        }
        // 硬件加速优先；不设 Require，创建失败或无硬件时由系统落回软件编码器兜底。
        let specification: CFDictionary = [
            kVTVideoEncoderSpecification_EnableHardwareAcceleratedVideoEncoder: true,
        ] as CFDictionary
        let sourceAttributes: CFDictionary = [
            kCVPixelBufferPixelFormatTypeKey: Int32(kCVPixelFormatType_32BGRA),
            kCVPixelBufferWidthKey: width,
            kCVPixelBufferHeightKey: height,
            kCVPixelBufferIOSurfacePropertiesKey: [:] as CFDictionary,
        ] as CFDictionary
        box.encoder = self
        let ref = Unmanaged.passUnretained(box).toOpaque()
        var session: VTCompressionSession?
        let status = VTCompressionSessionCreate(
            allocator: nil,
            width: Int32(width),
            height: Int32(height),
            codecType: kCMVideoCodecType_H264,
            encoderSpecification: specification,
            imageBufferAttributes: sourceAttributes,
            compressedDataAllocator: nil,
            outputCallback: callback,
            refcon: ref,
            compressionSessionOut: &session)
        guard status == noErr, let s = session else {
            throw CaptureError.encoderInitFailed(status)
        }
        self.session = s
        let properties: [CFString: Any] = [
            kVTCompressionPropertyKey_RealTime: true,
            // Baseline：无 B 帧低延迟，任何 Android/iOS 解码器都支持
            kVTCompressionPropertyKey_ProfileLevel: kVTProfileLevel_H264_Baseline_AutoLevel,
            kVTCompressionPropertyKey_AverageBitRate: bitrate,
            kVTCompressionPropertyKey_ExpectedFrameRate: Int32(fps),
            // 关键帧间隔约 2 秒：中途加入/丢包快速恢复；每 IDR 自动内嵌参数集
            kVTCompressionPropertyKey_MaxKeyFrameInterval: Int32(max(fps * 2, 2)),
            kVTCompressionPropertyKey_AllowFrameReordering: false,
        ]
        guard VTSessionSetProperties(s, propertyDictionary: properties as CFDictionary) == noErr,
              VTCompressionSessionPrepareToEncodeFrames(s) == noErr else {
            VTCompressionSessionInvalidate(s)
            self.session = nil
            throw CaptureError.encoderInitFailed(kVTPropertyNotSupportedErr)
        }
    }

    /// VT 输出回调（非 self 持有队列）：AVCC → Annex-B，IDR/首帧前置 SPS/PPS。
    /// T86：优先直接读取 CMBlockBuffer 连续内存（省去 AVCC 整块拷贝）；
    /// 只在输出回调末尾（解锁后）调用下游，避免下游回调与编码器状态互锁。
    private func handleOutput(status: OSStatus, sampleBuffer: CMSampleBuffer?) {
        lock.lock()
        if pending > 0 { pending -= 1 }
        let ignore = finished
        lock.unlock()
        guard !ignore, status == noErr, let sampleBuffer = sampleBuffer,
              CMSampleBufferDataIsReady(sampleBuffer) else { return }
        guard CMSampleBufferGetFormatDescription(sampleBuffer) != nil,
              let block = CMSampleBufferGetDataBuffer(sampleBuffer) else { return }
        let size = CMSampleBufferGetTotalSampleSize(sampleBuffer)
        guard size > 0 else { return }

        let converted: (annexB: Data, hasIDR: Bool)?
        var lengthAtOffset = 0
        var totalLength = 0
        var dataPointer: UnsafeMutablePointer<Int8>?
        let pointerStatus = CMBlockBufferGetDataPointer(
            block, atOffset: 0, lengthAtOffsetOut: &lengthAtOffset,
            totalLengthOut: &totalLength, dataPointerOut: &dataPointer)
        if pointerStatus == kCMBlockBufferNoErr,
           let pointer = dataPointer, lengthAtOffset >= size {
            let raw = UnsafeRawBufferPointer(start: UnsafeRawPointer(pointer), count: size)
            converted = H264AnnexB.convert(bytes: raw)
        } else {
            var avcc = Data(count: size)
            let copied = avcc.withUnsafeMutableBytes {
                CMBlockBufferCopyDataBytes(block, atOffset: 0, dataLength: size,
                                           destination: $0.baseAddress!)
            }
            guard copied == kCMBlockBufferNoErr else { return }
            converted = H264AnnexB.convert(avcc: avcc)
        }
        guard let (annexB, hasIDR) = converted else { return }
        guard let desc = CMSampleBufferGetFormatDescription(sampleBuffer) else { return }

        lock.lock()
        let includeParameterSets = hasIDR || !hasEmitted
        hasEmitted = true
        lock.unlock()

        var payload = annexB
        if includeParameterSets, let (sps, pps) = Self.parameterSets(of: desc) {
            payload = H264AnnexB.prefixingParameterSets(sps: sps, pps: pps, annexB: annexB)
        }
        onAccessUnit?(payload)
    }

    /// 从格式描述提取 SPS/PPS（VT 在首个输出给出格式描述）。
    static func parameterSets(of desc: CMFormatDescription) -> (sps: Data, pps: Data)? {
        var count = 0
        var spsSize = 0
        var ppsSize = 0
        var spsPtr: UnsafePointer<UInt8>?
        var ppsPtr: UnsafePointer<UInt8>?
        guard CMVideoFormatDescriptionGetH264ParameterSetAtIndex(
            desc, parameterSetIndex: 0, parameterSetPointerOut: &spsPtr,
            parameterSetSizeOut: &spsSize, parameterSetCountOut: &count, nalUnitHeaderLengthOut: nil) == noErr,
            count >= 2,
            CMVideoFormatDescriptionGetH264ParameterSetAtIndex(
                desc, parameterSetIndex: 1, parameterSetPointerOut: &ppsPtr,
                parameterSetSizeOut: &ppsSize, parameterSetCountOut: nil, nalUnitHeaderLengthOut: nil) == noErr,
            let sps = spsPtr, let pps = ppsPtr else { return nil }
        return (Data(bytes: sps, count: spsSize), Data(bytes: pps, count: ppsSize))
    }
}

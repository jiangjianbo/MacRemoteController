import Foundation
import CoreGraphics
import CoreVideo
import IOSurface
import AppKit

/// JPEG 编码（NSBitmapImageRep，系统内置），支持按最大宽度缩放。
/// 仅 Mock 视频源使用（真实捕获走 H.264 硬编码，见 DisplayStreamH264Source）。
public enum JPEGEncoder {
    /// CGImage → JPEG Data；maxWidth > 0 且原图更宽时按比例缩小。
    public static func encode(_ image: CGImage, quality: Double, maxWidth: Int) -> Data? {
        var target = image
        if maxWidth > 0, image.width > maxWidth {
            let scale = Double(maxWidth) / Double(image.width)
            let w = maxWidth
            let h = max(1, Int((Double(image.height) * scale).rounded()))
            guard let ctx = CGContext(data: nil, width: w, height: h,
                                      bitsPerComponent: 8, bytesPerRow: 0,
                                      space: CGColorSpace(name: CGColorSpace.sRGB)!,
                                      bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue) else { return nil }
            ctx.interpolationQuality = .medium
            ctx.draw(image, in: CGRect(x: 0, y: 0, width: w, height: h))
            guard let scaled = ctx.makeImage() else { return nil }
            target = scaled
        }
        let rep = NSBitmapImageRep(cgImage: target)
        return rep.representation(using: .jpeg, properties: [.compressionFactor: quality])
    }

    /// 判断数据是否为 JPEG（FFD8 开头 FFD9 结尾）。
    public static func isJPEG(_ data: Data) -> Bool {
        guard data.count >= 4 else { return false }
        let first = [UInt8](data.prefix(2))
        let last = [UInt8](data.suffix(2))
        return first == [0xFF, 0xD8] && last == [0xFF, 0xD9]
    }
}

/// 视频源信息。
public struct FrameSourceInfo {
    public var pixelWidth: Int
    public var pixelHeight: Int

    public init(pixelWidth: Int, pixelHeight: Int) {
        self.pixelWidth = pixelWidth
        self.pixelHeight = pixelHeight
    }
}

/// 帧源协议：产视频帧 Data（Mock 源=JPEG；真实源=H.264 Annex-B 访问单元）。
/// 所有实现必须线程安全。
public protocol FrameSource: AnyObject {
    var info: FrameSourceInfo { get }
    /// 收到一帧（帧数据）。回调可能在后台线程。
    var onFrame: ((Data) -> Void)? { get set }
    func start() throws
    func stop()
    var running: Bool { get }
    /// T87：输出尺寸不变时原地更新 fps/quality；返回 false 表示源不支持，需要重启。
    @discardableResult
    func update(fps: Int, quality: Double) -> Bool
}

public extension FrameSource {
    @discardableResult
    func update(fps: Int, quality: Double) -> Bool { false }
}

/// 捕获失败原因。
public enum CaptureError: Error, CustomStringConvertible {
    case screenRecordingPermissionDenied
    case noDisplay
    case alreadyRunning
    case encoderInitFailed(OSStatus)

    public var description: String {
        switch self {
        case .screenRecordingPermissionDenied: return "未授予「屏幕录制」权限"
        case .noDisplay: return "找不到显示器"
        case .alreadyRunning: return "捕获已在运行"
        case .encoderInitFailed(let status): return "H.264 编码器初始化失败（\(status)）"
        }
    }
}

// MARK: - Mock 帧源（CGContext 画测试图案，稳定可断言）

public final class MockFrameSource: FrameSource {
    public var onFrame: ((Data) -> Void)?
    public private(set) var running = false
    public let info: FrameSourceInfo

    private let queue = DispatchQueue(label: "macscreen.mockcapture")
    private var timer: DispatchSourceTimer?
    private var frameIndex = 0
    private var fps: Int
    private var quality: Double

    public init(width: Int = 800, height: Int = 500, fps: Int = 12, quality: Double = 0.6) {
        self.info = FrameSourceInfo(pixelWidth: width, pixelHeight: height)
        self.fps = fps
        self.quality = quality
    }

    public func start() throws {
        guard !running else { throw CaptureError.alreadyRunning }
        running = true
        let t = DispatchSource.makeTimerSource(queue: queue)
        t.schedule(deadline: .now(), repeating: 1.0 / Double(fps))
        t.setEventHandler { [weak self] in self?.produceFrame() }
        timer = t
        t.resume()
    }

    public func stop() {
        timer?.cancel()
        timer = nil
        running = false
    }

    /// T87：尺寸不变，直接调整定时器周期与 JPEG 质量，不重建源。
    @discardableResult
    public func update(fps: Int, quality: Double) -> Bool {
        let f = max(1, fps)
        let q = min(1.0, max(0.1, quality))
        queue.sync {
            self.fps = f
            self.quality = q
            guard let timer = self.timer else { return }
            let interval = 1.0 / Double(f)
            timer.schedule(deadline: .now() + interval, repeating: interval)
        }
        return true
    }

    /// 生成一帧测试图案（渐变底 + 帧号 + 时间戳文字）。
    func produceFrame() {
        let w = info.pixelWidth, h = info.pixelHeight
        guard let ctx = CGContext(data: nil, width: w, height: h,
                                  bitsPerComponent: 8, bytesPerRow: 0,
                                  space: CGColorSpace(name: CGColorSpace.sRGB)!,
                                  bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue) else { return }
        // 深色底
        ctx.setFillColor(CGColor(red: 0.08, green: 0.10, blue: 0.16, alpha: 1))
        ctx.fill(CGRect(x: 0, y: 0, width: w, height: h))
        // 渐变条纹（随帧号移动，验证画面在动）
        frameIndex += 1
        let offset = CGFloat(frameIndex % 10) * 20
        ctx.setFillColor(CGColor(red: 0.2, green: 0.55, blue: 0.9, alpha: 1))
        for i in 0..<8 {
            let x = CGFloat(i) * CGFloat(w) / 8 + offset
            ctx.fill(CGRect(x: x.truncatingRemainder(dividingBy: CGFloat(w)), y: CGFloat(h) - 40,
                            width: 14, height: 40))
        }
        // 文字
        let formatter = DateFormatter()
        formatter.dateFormat = "HH:mm:ss"
        let text = "MacScreen Mock 帧 #\(frameIndex)  \(formatter.string(from: Date()))"
        let attrs: [NSAttributedString.Key: Any] = [
            .font: NSFont.monospacedSystemFont(ofSize: 28, weight: .medium),
            .foregroundColor: NSColor.white,
        ]
        NSAttributedString(string: text, attributes: attrs)
            .draw(in: CGRect(x: 20, y: CGFloat(h) / 2 - 20, width: CGFloat(w) - 40, height: 40))
        guard let image = ctx.makeImage(),
              let jpeg = JPEGEncoder.encode(image, quality: quality, maxWidth: 0) else { return }
        onFrame?(jpeg)
    }
}

// MARK: - 真实捕获：CGDisplayStream 事件驱动 + VideoToolbox 硬件 H.264

/// 事件驱动帧源：系统仅在屏幕内容变化时回调（推送 IOSurface），静止画面零轮询零编码；
/// 帧率上限由 FrameRateLimiter 施加（fps 语义=上限而非定时器周期）。
/// 缩放发生在捕获层（CGDisplayStream 内部缩放到目标尺寸），编码经 IOSurface 零拷贝
/// 进 VideoToolbox 硬件编码器，全程无 CPU 位图缩放、无 CPU JPEG 编码。
public final class DisplayStreamH264Source: FrameSource {
    public var onFrame: ((Data) -> Void)?
    public private(set) var running = false
    public let info: FrameSourceInfo

    private let displayID: CGDirectDisplayID
    private var fps: Int
    private var bitrate: Int
    private var quality: Double
    private let queue = DispatchQueue(label: "macscreen.capture.h264")
    /// mach_absolute_time 刻度 → 秒 的换算系数（displayTime 为 Mach 刻度）。
    private let machToSeconds: Double
    private var stream: CGDisplayStream?
    private var encoder: H264Encoder?
    private var limiter = FrameRateLimiter()

    /// 权限预检（10.15+）。无权限时 CGDisplayStream 拿不到窗口内容。
    public static func hasScreenRecordingPermission() -> Bool {
        CGPreflightScreenCaptureAccess()
    }

    public init(fps: Int, maxWidth: Int, quality: Double,
                displayID: CGDirectDisplayID = CGMainDisplayID()) {
        self.displayID = displayID
        self.fps = fps
        let bounds = CGDisplayBounds(displayID)
        let pw = maxWidth > 0 ? maxWidth : Int(bounds.width)
        let ph = max(1, Int((bounds.height * (Double(pw) / max(bounds.width, 1))).rounded()))
        self.info = FrameSourceInfo(pixelWidth: pw, pixelHeight: ph)
        self.bitrate = BitratePolicy.bitrate(width: pw, height: ph, fps: fps, quality: quality)
        self.quality = quality
        var timebase = mach_timebase_info_data_t()
        _ = mach_timebase_info(&timebase)
        self.machToSeconds = Double(timebase.numer) / Double(timebase.denom) / 1_000_000_000
    }

    public func start() throws {
        guard !running else { throw CaptureError.alreadyRunning }
        guard CGDisplayIsActive(displayID) != 0 else { throw CaptureError.noDisplay }
        let encoder = try H264Encoder(width: info.pixelWidth, height: info.pixelHeight,
                                      fps: fps, bitrate: bitrate)
        encoder.onAccessUnit = { [weak self] data in self?.onFrame?(data) }
        let handler: CGDisplayStreamFrameAvailableHandler = { [weak self] status, machTime, surface, _ in
            self?.handleFrame(status: status, machTime: machTime, surface: surface)
        }
        guard let stream = CGDisplayStream(
            dispatchQueueDisplay: displayID,
            outputWidth: info.pixelWidth, outputHeight: info.pixelHeight,
            pixelFormat: Int32(kCVPixelFormatType_32BGRA),
            properties: nil,
            queue: queue,
            handler: handler) else { throw CaptureError.noDisplay }
        stream.start()
        self.stream = stream
        self.encoder = encoder
        limiter.reset()
        running = true
    }

    public func stop() {
        running = false
        stream?.stop()
        stream = nil
        encoder?.finish()
        encoder = nil
    }

    /// T87：输出尺寸不变时原地更新限速间隔、目标码率与编码器期望帧率，不重启 CGDisplayStream。
    @discardableResult
    public func update(fps: Int, quality: Double) -> Bool {
        let f = max(1, fps)
        let q = min(1.0, max(0.1, quality))
        queue.sync {
            self.fps = f
            self.quality = q
            self.bitrate = BitratePolicy.bitrate(width: info.pixelWidth,
                                                 height: info.pixelHeight, fps: f, quality: q)
            self.encoder?.update(fps: f, bitrate: self.bitrate)
        }
        return running
    }

    /// 屏幕变化回调（在捕获队列上）：限速 → IOSurface 包 CVPixelBuffer → 硬编码器。
    /// 编码器拥塞超限拒收时直接丢帧（实时流，下一帧即为最新画面）。
    private func handleFrame(status: CGDisplayStreamFrameStatus, machTime: UInt64, surface: IOSurface?) {
        guard running, status == .frameComplete, let surface = surface, let encoder = encoder else { return }
        let seconds = Double(machTime) * machToSeconds
        guard limiter.shouldPass(at: seconds, minInterval: 1.0 / Double(fps)) else { return }
        var unmanaged: Unmanaged<CVPixelBuffer>?
        guard CVPixelBufferCreateWithIOSurface(kCFAllocatorDefault, surface, nil, &unmanaged) == kCVReturnSuccess,
              let buffer = unmanaged?.takeRetainedValue() else { return }
        _ = encoder.encode(buffer, ptsSeconds: seconds)
    }
}

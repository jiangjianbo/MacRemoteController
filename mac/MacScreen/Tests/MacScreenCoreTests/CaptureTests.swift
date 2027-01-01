import XCTest
@testable import MacScreenCore

/// 幂等 fulfill：mock 帧源按 fps 持续出帧，wait 返回到 stop 之间再来一帧
/// 就构成多次 fulfill——旧 XCTest 只警告，Xcode 16 起抛
/// NSInternalInconsistencyException 直接杀掉测试进程（CI 曾因此 signal 6）。
final class FulfillOnce {
    private let exp: XCTestExpectation
    private let lock = NSLock()
    private var done = false
    init(_ exp: XCTestExpectation) { self.exp = exp }
    func call() {
        lock.lock()
        let first = !done
        done = true
        lock.unlock()
        if first { exp.fulfill() }
    }
}

final class CaptureTests: XCTestCase {
    func testMockFrameSourceProducesValidJPEG() throws {
        let source = MockFrameSource(width: 640, height: 400, fps: 30)
        var frames: [Data] = []
        let got = expectation(description: "frame")
        let fulfillOnce = FulfillOnce(got)
        source.onFrame = { data in
            frames.append(data)
            fulfillOnce.call()
        }
        try source.start()
        wait(for: [got], timeout: 3)
        source.stop()

        XCTAssertGreaterThanOrEqual(frames.count, 1)
        XCTAssertTrue(JPEGEncoder.isJPEG(frames[0]), "应为合法 JPEG（FFD8..FFD9）")
        XCTAssertEqual(source.info.pixelWidth, 640)
        XCTAssertFalse(source.running, "stop 后应停止")
    }

    func testMockFrameSourceRejectsDoubleStart() throws {
        let source = MockFrameSource(fps: 30)
        try source.start()
        XCTAssertThrowsError(try source.start()) { error in
            XCTAssertTrue(String(describing: error).contains("运行"), "重复启动应报 alreadyRunning")
        }
        source.stop()
    }

    func testJpegMagicCheck() {
        XCTAssertTrue(JPEGEncoder.isJPEG(Data([0xFF, 0xD8, 0x00, 0xFF, 0xD9])))
        XCTAssertFalse(JPEGEncoder.isJPEG(Data([0x89, 0x50, 0x00, 0x00, 0x01])))
        XCTAssertFalse(JPEGEncoder.isJPEG(Data([0xFF, 0xD8])))
        XCTAssertFalse(JPEGEncoder.isJPEG(Data()))
    }

    func testJpegEncoderScalesDown() throws {
        let source = MockFrameSource(width: 800, height: 500)
        let got = expectation(description: "frame")
        let fulfillOnce = FulfillOnce(got)
        source.onFrame = { _ in
            // 直接从 mock 源重新生成一帧拿 CGImage 太绕；改为手工构造大图测试缩放
            fulfillOnce.call()
        }
        try source.start()
        wait(for: [got], timeout: 3)
        source.stop()

        let big = try XCTUnwrap(CGContext.makeTestImage(width: 2000, height: 1200))
        let small = try XCTUnwrap(JPEGEncoder.encode(big, quality: 0.7, maxWidth: 640))
        // 解码回读尺寸
        let rep = try XCTUnwrap(NSBitmapImageRep(data: small))
        XCTAssertEqual(rep.pixelsWide, 640, "应缩放到 maxWidth")
        XCTAssertEqual(rep.pixelsHigh, 384)
        let full = try XCTUnwrap(JPEGEncoder.encode(big, quality: 0.7, maxWidth: 0))
        let repFull = try XCTUnwrap(NSBitmapImageRep(data: full))
        XCTAssertEqual(repFull.pixelsWide, 2000, "maxWidth=0 不缩放")
    }
}

extension CGContext {
    /// 生成测试图片（纯色渐变矩形）。
    static func makeTestImage(width: Int, height: Int) -> CGImage? {
        guard let ctx = CGContext(data: nil, width: width, height: height,
                                  bitsPerComponent: 8, bytesPerRow: 0,
                                  space: CGColorSpace(name: CGColorSpace.sRGB)!,
                                  bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue) else { return nil }
        ctx.setFillColor(CGColor(red: 0.2, green: 0.4, blue: 0.8, alpha: 1))
        ctx.fill(CGRect(x: 0, y: 0, width: width, height: height))
        ctx.setFillColor(CGColor(red: 1, green: 0, blue: 0, alpha: 1))
        ctx.fill(CGRect(x: 0, y: 0, width: width / 2, height: height / 2))
        return ctx.makeImage()
    }
}

/// CaptureController 状态机测试（全 Mock）。
final class CaptureControllerTests: XCTestCase {
    func testStartWithMockConfig() {
        let settings = InMemorySettingsStore()
        var config = LaunchConfig()
        config.mockCapture = true
        let controller = CaptureController(settings: settings, config: config)
        var stateEvents: [ServerEvent] = []
        controller.onStateChange = { stateEvents.append($0) }

        controller.startIfNeeded()
        XCTAssertTrue(controller.isRunning)
        XCTAssertTrue(controller.usingMock)
        XCTAssertEqual(stateEvents.count, 1)
        XCTAssertEqual(stateEvents[0].dict["enabled"] as? Bool, true)
        controller.stop()
        XCTAssertFalse(controller.isRunning)
    }

    func testDisabledDoesNotStart() {
        let settings = InMemorySettingsStore()
        settings.captureEnabled = false
        var config = LaunchConfig()
        config.mockCapture = true
        let controller = CaptureController(settings: settings, config: config)
        controller.startIfNeeded()
        XCTAssertFalse(controller.isRunning)
    }

    func testUpdateRecreatesWithNewParams() {
        let settings = InMemorySettingsStore()
        var config = LaunchConfig()
        config.mockCapture = true
        let controller = CaptureController(settings: settings, config: config)
        // 新语义：set-capture 的启停/重启也由观看者门控决定，先给一个前台订阅者
        controller.setViewers(ViewerStats(subscribers: 1, anyActive: true, minWidth: nil))
        XCTAssertTrue(controller.isRunning)

        let event = controller.update(enabled: nil, fps: 25, quality: 0.9, maxWidth: 800)
        XCTAssertEqual(settings.fps, 25)
        XCTAssertEqual(event.dict["op"] as? String, "capture-state")
        XCTAssertEqual(event.dict["mock"] as? Bool, true)
        XCTAssertTrue(controller.isRunning, "参数更新后应重启源继续运行")
        XCTAssertEqual(controller.currentInfo().fps, 25)
        controller.setViewers(ViewerStats(subscribers: 0, anyActive: true, minWidth: nil))
    }

    func testCurrentInfoReflectsSettings() {
        let settings = InMemorySettingsStore()
        settings.fps = 17
        var config = LaunchConfig()
        config.mockCapture = true
        let controller = CaptureController(settings: settings, config: config)
        controller.startIfNeeded()
        let info = controller.currentInfo()
        XCTAssertEqual(info.fps, 17)
        XCTAssertTrue(info.mock)
        XCTAssertEqual(info.widthPts, Double(CGDisplayBounds(CGMainDisplayID()).width))
        controller.stop()
    }
}

/// T42 订阅者门控 + 后台降帧 + 手机视口缩放：无人观看不烧 CPU，
/// 全退后台降 idleFps 保活，分辨率取 min(设置, 手机视口)。
final class SubscriberGatingTests: XCTestCase {
    /// Mock 源控制器（不依赖屏幕录制权限，结果确定）。
    private func makeController(enabled: Bool = true) -> (CaptureController, InMemorySettingsStore) {
        let settings = InMemorySettingsStore()
        settings.captureEnabled = enabled
        var config = LaunchConfig()
        config.mockCapture = true
        return (CaptureController(settings: settings, config: config), settings)
    }

    private func stats(_ subscribers: Int, active: Bool = true, minWidth: Int? = nil) -> ViewerStats {
        ViewerStats(subscribers: subscribers, anyActive: active, minWidth: minWidth)
    }

    func testNoSubscriberNoCapture() {
        let (controller, _) = makeController()
        controller.refresh()
        XCTAssertFalse(controller.isRunning, "无订阅者不应启动捕获")
    }

    func testSubscribeStartsUnsubscribeStops() {
        let (controller, _) = makeController()
        controller.setViewers(stats(1))
        XCTAssertTrue(controller.isRunning, "有订阅者应自动启动捕获")
        XCTAssertEqual(controller.videoSubscribers, 1)
        controller.setViewers(stats(0))
        XCTAssertFalse(controller.isRunning, "订阅者归零应自动停止")
    }

    func testMasterSwitchOverridesSubscribers() {
        let (controller, _) = makeController(enabled: false)
        controller.setViewers(stats(2))
        XCTAssertFalse(controller.isRunning, "总开关关闭时即使有订阅者也不捕获")
    }

    func testMenuPauseAndResume() {
        let (controller, settings) = makeController()
        controller.setViewers(stats(1))
        XCTAssertTrue(controller.isRunning)
        // 菜单栏「暂停投屏」
        settings.captureEnabled = false
        controller.refresh()
        XCTAssertFalse(controller.isRunning, "暂停应立即停止捕获")
        // 「继续投屏」：有订阅者则恢复
        settings.captureEnabled = true
        controller.refresh()
        XCTAssertTrue(controller.isRunning)
        controller.setViewers(stats(0))
    }

    func testSetCaptureStartsOnlyWithSubscriber() {
        let (controller, _) = makeController(enabled: false)
        controller.setViewers(stats(1))
        XCTAssertFalse(controller.isRunning)
        let on = controller.update(enabled: true, fps: nil, quality: nil, maxWidth: nil)
        XCTAssertTrue(controller.isRunning, "手机开启捕获且有订阅者应启动")
        XCTAssertEqual(on.dict["enabled"] as? Bool, true)
        let off = controller.update(enabled: false, fps: nil, quality: nil, maxWidth: nil)
        XCTAssertFalse(controller.isRunning, "手机关闭捕获应立即停止")
        XCTAssertEqual(off.dict["enabled"] as? Bool, false)
    }

    func testParamChangeRestartsWhileSubscribed() {
        let (controller, settings) = makeController()
        controller.setViewers(stats(1))
        XCTAssertTrue(controller.isRunning)
        settings.fps = 24
        controller.refresh()
        XCTAssertTrue(controller.isRunning, "参数变化应更新源继续运行")
        XCTAssertEqual(controller.currentInfo().fps, 24)
        controller.setViewers(stats(0))
    }

    /// T87：fps/quality 变化在输出尺寸不变时动态更新（不 stop/start，无额外状态事件）；
    /// maxWidth/视口变化导致输出尺寸改变时才重启源。
    func testDynamicFpsQualityUpdateDoesNotRestartButWidthChangeDoes() {
        let (controller, settings) = makeController()
        var stateEvents: [ServerEvent] = []
        controller.onStateChange = { stateEvents.append($0) }
        controller.setViewers(stats(1))
        XCTAssertTrue(controller.isRunning)
        XCTAssertEqual(stateEvents.count, 1, "启动时一次 capture-state")

        settings.fps = 24
        controller.refresh()
        settings.quality = 0.9
        controller.refresh()
        XCTAssertEqual(controller.currentInfo().fps, 24)
        XCTAssertEqual(controller.currentInfo().quality, 0.9, accuracy: 0.0001)
        XCTAssertEqual(stateEvents.count, 1, "动态更新不得触发重启（无 stop/start 状态事件）")

        // 视口导致 maxWidth 改变 → 输出尺寸变化 → 必须重启源（stop+start 各一次状态事件）
        controller.setViewers(stats(1, minWidth: 720))
        XCTAssertTrue(controller.isRunning)
        XCTAssertEqual(controller.currentInfo().maxWidth, 720)
        XCTAssertGreaterThanOrEqual(stateEvents.count, 2, "尺寸变化应重启并发出状态事件")
        controller.setViewers(stats(0))
    }

    /// Mock 源支持原地 update；更新后仍持续出帧，stop 正常。
    func testMockFrameSourceDynamicUpdate() throws {
        let source = MockFrameSource(width: 320, height: 200, fps: 30, quality: 0.5)
        XCTAssertTrue(source.update(fps: 15, quality: 0.8))
        XCTAssertTrue(source.update(fps: 0, quality: 5.0), "非法参数应被夹紧而非崩溃")
        var frames = 0
        let got = expectation(description: "frame-after-update")
        let once = FulfillOnce(got)
        source.onFrame = { _ in
            frames += 1
            once.call()
        }
        try source.start()
        wait(for: [got], timeout: 3)
        XCTAssertTrue(source.update(fps: 20, quality: 0.7))
        source.stop()
        XCTAssertGreaterThanOrEqual(frames, 1)
    }

    /// 全部观看者退后台：保持订阅不停止，但帧率压到 idleFps；回前台恢复。
    func testIdleViewerThrottlesFps() {
        let (controller, settings) = makeController()
        settings.fps = 12
        controller.setViewers(stats(1, active: false))
        XCTAssertTrue(controller.isRunning, "后台保活不应停止捕获")
        XCTAssertEqual(controller.currentInfo().fps, controller.idleFps, "退后台应降帧")
        controller.setViewers(stats(1, active: true))
        XCTAssertEqual(controller.currentInfo().fps, 12, "回前台应恢复全帧率")
        controller.setViewers(stats(0))
    }

    /// 分辨率取 min(用户设置, 手机视口)，视口夹在 [320, 3840]，无人上报用设置值。
    func testViewportWidthClamps() {
        let (controller, settings) = makeController()
        settings.maxWidth = 1280
        controller.setViewers(stats(1, minWidth: 720))
        XCTAssertTrue(controller.isRunning)
        XCTAssertEqual(controller.currentInfo().maxWidth, 720, "应按手机视口缩放")
        controller.setViewers(stats(1, minWidth: 3840))
        XCTAssertEqual(controller.currentInfo().maxWidth, 1280, "视口大于设置时用设置值")
        controller.setViewers(stats(1, minWidth: 100))
        XCTAssertEqual(controller.currentInfo().maxWidth, 320, "过小视口应夹到下限")
        controller.setViewers(stats(1, minWidth: nil))
        XCTAssertEqual(controller.currentInfo().maxWidth, 1280, "无提示回退设置值")
        controller.setViewers(stats(0))
    }
}

/// T64 H.264 管线：限速器、码率映射、Annex-B 转换（纯逻辑）+ VT 编码器本机冒烟。
final class H264PipelineTests: XCTestCase {
    /// 事件驱动限速器：fps 语义为「上限」，超最小间隔的帧被吞，静止后恢复放行。
    func testFrameRateLimiterEnforcesInterval() {
        var limiter = FrameRateLimiter()
        // fps=10 → 最小间隔 0.1s
        XCTAssertTrue(limiter.shouldPass(at: 1.000, minInterval: 0.1), "首帧放行")
        XCTAssertFalse(limiter.shouldPass(at: 1.05, minInterval: 0.1), "间隔不足应吞帧")
        XCTAssertFalse(limiter.shouldPass(at: 1.0999, minInterval: 0.1), "临界仍吞（浮点容差内）")
        XCTAssertTrue(limiter.shouldPass(at: 1.100, minInterval: 0.1), "达到最小间隔应放行")
        XCTAssertTrue(limiter.shouldPass(at: 5.0, minInterval: 0.1), "长时间静默后放行")
    }

    /// 乱序/退步时间戳防御：时间倒流（换显示器/睡眠唤醒）后重置基准放行而非永久吞帧。
    func testFrameRateLimiterSurvivesTimeRegression() {
        var limiter = FrameRateLimiter()
        XCTAssertTrue(limiter.shouldPass(at: 100.0, minInterval: 0.1))
        XCTAssertFalse(limiter.shouldPass(at: 100.05, minInterval: 0.1))
        // 时间倒退 50s：检测到倒退立即重置基准并放行，恢复限速节奏
        XCTAssertTrue(limiter.shouldPass(at: 50.0, minInterval: 0.1))
        XCTAssertFalse(limiter.shouldPass(at: 50.05, minInterval: 0.1), "重置后仍按最小间隔限速")
        XCTAssertTrue(limiter.shouldPass(at: 50.2, minInterval: 0.1))
    }

    /// quality(0.1~1.0) → 码率：与画质单调相关、夹在 [256k, 20M]。
    func testBitratePolicyMapsQualityAndClamps() {
        let lo = BitratePolicy.bitrate(width: 1280, height: 800, fps: 12, quality: 0.1)
        let mid = BitratePolicy.bitrate(width: 1280, height: 800, fps: 12, quality: 0.6)
        let hi = BitratePolicy.bitrate(width: 1280, height: 800, fps: 12, quality: 1.0)
        XCTAssertTrue(lo < mid && mid < hi, "码率应随画质单调上升：\(lo) < \(mid) < \(hi)")
        let tiny = BitratePolicy.bitrate(width: 320, height: 180, fps: 1, quality: 0.1)
        XCTAssertEqual(tiny, BitratePolicy.minBitrate, "过小场景应夹到下限")
        let huge = BitratePolicy.bitrate(width: 3840, height: 2160, fps: 60, quality: 1.0)
        XCTAssertEqual(huge, BitratePolicy.maxBitrate, "过大场景应夹到上限")
        // 基准锚点：1280×800@12fps q0.6 ≈ 0.88 Mbps（±20%）
        let anchor = BitratePolicy.bitrate(width: 1280, height: 800, fps: 12, quality: 0.6)
        XCTAssertEqual(Double(anchor), 884_736, accuracy: 884_736 * 0.2)
    }

    /// AVCC → Annex-B 转换：长度前缀换起始码、IDR 探测、坏数据拒绝。
    func testH264AnnexBConvert() {
        // 构造 AVCC：[len=3][0x65 ...]（IDR 切片） + [len=2][0x41 0x9A]（非 IDR）
        let nal1: [UInt8] = [0x65, 0x88, 0x84]
        let nal2: [UInt8] = [0x41, 0x9A]
        var avcc = Data()
        avcc.append(contentsOf: be32(3))
        avcc.append(contentsOf: nal1)
        avcc.append(contentsOf: be32(2))
        avcc.append(contentsOf: nal2)

        let result = H264AnnexB.convert(avcc: avcc)
        XCTAssertNotNil(result)
        XCTAssertEqual(result?.hasIDR, true, "应探测到 IDR 切片（NAL type 5）")
        var expected = Data(H264AnnexB.startCode)
        expected.append(avcc.subdata(in: 4..<7))
        expected.append(contentsOf: H264AnnexB.startCode)
        expected.append(avcc.subdata(in: 11..<13))
        XCTAssertEqual(result?.annexB, expected)

        // 非 IDR（NAL type 1）：AVCC [len=2][0x41 0x9A]
        let nonIDR = Data([0x00, 0x00, 0x00, 0x02, 0x41, 0x9A])
        XCTAssertEqual(H264AnnexB.convert(avcc: nonIDR)?.hasIDR, false)

        // 坏数据：长度越界 → nil
        XCTAssertNil(H264AnnexB.convert(avcc: Data([0x00, 0x00, 0x00, 0xFF, 0x65])))
        XCTAssertNil(H264AnnexB.convert(avcc: Data([0x00, 0x00, 0x00])))
        // 空载荷拒绝
        XCTAssertNil(H264AnnexB.convert(avcc: Data([0x00, 0x00, 0x00, 0x00])))

        // T86：直接消费原始内存重载与 Data 重载结果一致（供 CMBlockBuffer 零拷贝调用）
        let rawResult: (annexB: Data, hasIDR: Bool)? = avcc.withUnsafeBytes {
            H264AnnexB.convert(bytes: $0)
        }
        XCTAssertEqual(rawResult?.annexB, result?.annexB)
        XCTAssertEqual(rawResult?.hasIDR, true)
    }

    /// SPS/PPS 前置拼接：起始码 + 参数集 + 原访问单元。
    func testH264AnnexBPrefixesParameterSets() {
        let sps = Data([0x67, 0x42, 0xC0])
        let pps = Data([0x68, 0xCE])
        let au = Data([0x00, 0x00, 0x00, 0x01, 0x65, 0x11])
        let out = H264AnnexB.prefixingParameterSets(sps: sps, pps: pps, annexB: au)
        XCTAssertEqual(Array(out.prefix(4)), H264AnnexB.startCode)
        XCTAssertTrue(out.starts(with: Data(H264AnnexB.startCode) + sps))
        XCTAssertTrue(out.range(of: Data(H264AnnexB.startCode) + pps) != nil)
        XCTAssertTrue(out.suffix(au.count).elementsEqual(au), "原访问单元应保留在尾部")
    }

    /// VT 编码器本机冒烟（集成级，非 Mock）：真实 VideoToolbox 会话出 Annex-B 访问单元，
    /// 首帧自动内嵌 SPS/PPS。初始化失败（无编码器的裸环境）跳过而非失败。
    func testH264EncoderSmokeEmitsParameterSets() throws {
        let encoder = try H264Encoder(width: 320, height: 240, fps: 30, bitrate: 500_000)
        defer { encoder.finish() }
        var units: [Data] = []
        let lock = NSLock()
        let got = expectation(description: "access-unit")
        let fulfillOnce = FulfillOnce(got)
        encoder.onAccessUnit = { au in
            lock.lock(); units.append(au); lock.unlock()
            fulfillOnce.call()
        }
        // 编码 12 帧纯色画面（画面前后变化，逼出 IDR 与非 IDR）
        for i in 0..<12 {
            var pb: CVPixelBuffer?
            let attrs: CFDictionary = [kCVPixelBufferIOSurfacePropertiesKey: [:] as CFDictionary] as CFDictionary
            XCTAssertEqual(CVPixelBufferCreate(kCFAllocatorDefault, 320, 240,
                                               kCVPixelFormatType_32BGRA, attrs, &pb), kCVReturnSuccess)
            let buffer = pb!
            CVPixelBufferLockBaseAddress(buffer, [])
            if let base = CVPixelBufferGetBaseAddress(buffer) {
                let fill: UInt8 = i % 2 == 0 ? 0x30 : 0xC0
                memset(base, Int32(fill), CVPixelBufferGetDataSize(buffer))
            }
            CVPixelBufferUnlockBaseAddress(buffer, [])
            _ = encoder.encode(buffer, ptsSeconds: Double(i) / 30.0)
        }
        wait(for: [got], timeout: 10)
        // 等 VT 出完全部帧（异步），再断言
        let deadline = Date().addingTimeInterval(3)
        while Date() < deadline {
            lock.lock(); let n = units.count; lock.unlock()
            if n >= 2 { break }
            Thread.sleep(forTimeInterval: 0.05)
        }
        lock.lock(); let count = units.count; lock.unlock()
        XCTAssertGreaterThanOrEqual(count, 1, "应至少产出 1 个 Annex-B 访问单元")
        // 首个访问单元应以起始码开头且含 SPS（NAL type 7）
        let first = units[0]
        XCTAssertEqual(Array(first.prefix(4)), [0x00, 0x00, 0x00, 0x01], "首帧应为 Annex-B")
        let types = annexBNalTypes(first)
        XCTAssertTrue(types.contains(7), "首帧应内嵌 SPS（NAL 7），实际类型 \(types)")
    }

    /// 解析 Annex-B 访问单元的全部 NAL 类型（测试辅助）。
    private func annexBNalTypes(_ data: Data) -> [UInt8] {
        let bytes = [UInt8](data)
        var types: [UInt8] = []
        var i = 0
        while i + 4 <= bytes.count {
            guard bytes[i] == 0, bytes[i + 1] == 0, bytes[i + 2] == 0, bytes[i + 3] == 1 else { i += 1; continue }
            if i + 4 < bytes.count { types.append(bytes[i + 4] & 0x1F) }
            i += 4
        }
        return types
    }
}

/// uint32 大端字节（AVCC 长度前缀，测试辅助）。
private func be32(_ v: UInt32) -> [UInt8] {
    [UInt8((v >> 24) & 0xFF), UInt8((v >> 16) & 0xFF), UInt8((v >> 8) & 0xFF), UInt8(v & 0xFF)]
}

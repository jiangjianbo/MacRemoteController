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
        XCTAssertTrue(controller.isRunning, "参数变化应重启源继续运行")
        XCTAssertEqual(controller.currentInfo().fps, 24)
        controller.setViewers(stats(0))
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

    /// 64×64 灰度签名：同画面一致，异画面不同（帧去重依据）。
    func testThumbnailSignatureStableAndSensitive() {
        func makeImage(_ white: CGFloat) -> CGImage {
            let ctx = CGContext(data: nil, width: 200, height: 120, bitsPerComponent: 8,
                                bytesPerRow: 0,
                                space: CGColorSpace(name: CGColorSpace.sRGB)!,
                                bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue)!
            ctx.setFillColor(CGColor(gray: white, alpha: 1))
            ctx.fill(CGRect(x: 0, y: 0, width: 200, height: 120))
            return ctx.makeImage()!
        }
        let a1 = CGSnapshotFrameSource.thumbnailSignature(of: makeImage(1.0))
        let a2 = CGSnapshotFrameSource.thumbnailSignature(of: makeImage(1.0))
        let b = CGSnapshotFrameSource.thumbnailSignature(of: makeImage(0.0))
        XCTAssertNotNil(a1)
        XCTAssertEqual(a1, a2, "同画面签名应一致")
        XCTAssertNotEqual(a1, b, "不同画面签名应不同")
        XCTAssertEqual(a1?.count, 64 * 64)
    }
}

/// 帧去重闸门状态机（CGSnapshotFrameSource 的判定核心，抽纯结构后可测）。
final class FrameDedupGateTests: XCTestCase {
    func testIdenticalSignatureSendsOnlyFirstFrame() {
        var gate = FrameDedupGate()
        let sig = Data([1, 2, 3])
        XCTAssertTrue(gate.shouldSend(sig), "首帧必须放行")
        XCTAssertFalse(gate.shouldSend(sig), "相同签名应被吞")
        XCTAssertFalse(gate.shouldSend(sig), "连续相同帧持续被吞")
    }

    func testChangedSignatureSendsAgain() {
        var gate = FrameDedupGate()
        XCTAssertTrue(gate.shouldSend(Data([1])))
        XCTAssertTrue(gate.shouldSend(Data([2])), "画面变化应放行")
        XCTAssertFalse(gate.shouldSend(Data([2])), "新画面稳态后继续吞")
    }

    func testNilSignatureSendsAndResets() {
        var gate = FrameDedupGate()
        XCTAssertTrue(gate.shouldSend(Data([7])))
        XCTAssertTrue(gate.shouldSend(nil), "采样失败应放行兜底帧")
        XCTAssertTrue(gate.shouldSend(Data([7])), "复位后同签名也应放行（不误吞变化）")
    }
}

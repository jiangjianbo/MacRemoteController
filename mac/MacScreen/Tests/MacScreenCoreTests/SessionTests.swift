import XCTest
@testable import MacScreenCore

/// FakeConnection：测试用连接，记录发送数据，允许手动注入接收。
final class FakeConnection: Connection {
    var peerAddress: String = "127.0.0.1:12345"
    var onReceive: ((Data) -> Void)?
    var onReady: (() -> Void)?
    var onClose: ((String?) -> Void)?
    var sendBacklog: Int = 0
    private(set) var sent = Data()
    private(set) var closed = false

    func start() { onReady?() }
    func send(_ data: Data) { sent.append(data) }
    func close() {
        closed = true
        onClose?(nil)
    }
    /// 测试辅助：清空发送记录。
    func clearSent() { sent = Data() }

    /// 测试辅助：模拟服务端收到字节。
    func simulateInbound(_ data: Data) { onReceive?(data) }

    /// 解析已发送的 JSON 事件。
    func sentEvents() -> [[String: Any]] {
        var decoder = FrameDecoder()
        let frames = decoder.feed(sent)
        return frames.compactMap { frame in
            guard frame.kind == .json,
                  let obj = try? JSONSerialization.jsonObject(with: frame.payload) as? [String: Any] else { return nil }
            return obj
        }
    }

    func sentJpegFrames() -> Int {
        var decoder = FrameDecoder()
        return decoder.feed(sent).filter { $0.kind == .jpeg }.count
    }

    func sentFrames() -> [ProtocolFrame] {
        var decoder = FrameDecoder()
        return decoder.feed(sent)
    }
}

/// 会话级测试：鉴权状态机、订阅、视频分发、错误路径。
final class SessionTests: XCTestCase {
    var settings: InMemorySettingsStore!
    var windows: MockWindowService!
    var injector: MockInputInjector!
    var capture: CaptureController!
    var router: CommandRouter!
    var registry: SessionRegistry!
    var tokenStore: InMemoryTokenStore!
    var lanGuard: LANGuard!

    override func setUp() {
        super.setUp()
        settings = InMemorySettingsStore()
        windows = MockWindowService()
        injector = MockInputInjector()
        var config = LaunchConfig()
        config.mockCapture = true
        capture = CaptureController(settings: settings, config: config)
        router = CommandRouter(windowService: windows, injector: injector, capture: capture,
                               settings: settings, serverName: "TestMac", echoInputs: true)
        registry = SessionRegistry()
        // 与 Runtime 相同的接线：观看者统计驱动捕获门控/降帧/缩放
        registry.onViewersChanged = { [weak capture] stats in capture?.setViewers(stats) }
        tokenStore = InMemoryTokenStore(token: "goodtoken")
        lanGuard = LANGuard(provider: { LocalInterfaces(
            v4: [IPv4Subnet(address: "192.168.1.10", prefix: 24)!],
            v6Prefixes: []) })
    }

    func makeSession(peer: String = "192.168.1.55:5000") -> (Session, FakeConnection) {
        let conn = FakeConnection()
        conn.peerAddress = peer
        let session = Session(connection: conn, tokenStore: tokenStore,
                              lanGuard: lanGuard, router: router, registry: registry)
        registry.add(session)
        session.start()
        return (session, conn)
    }

    /// T44：握手一律加密信封——测试发送端封包。
    private func sendHello(_ conn: FakeConnection, _ inner: [String: Any]) {
        let envelope = HelloCipher.seal(inner, pairKey: tokenStore.pairKey)!
        conn.simulateInbound(ProtocolFrame.json(envelope)!.encoded())
    }

    /// T44：hello-ack 为信封，解密取内层再断言。
    private func decryptAck(_ outer: [String: Any]) -> [String: Any]? {
        HelloCipher.open(outer, pairKey: tokenStore.pairKey)
    }

    private func runOnSessionQueue(_ session: Session, _ body: @escaping () -> Void) {
        let exp = expectation(description: "queue")
        session.queue.async {
            body()
            exp.fulfill()
        }
        wait(for: [exp], timeout: 3)
    }

    func testHelloSuccessFlow() throws {
        let (session, conn) = makeSession()
        sendHello(conn, ["op": "hello", "token": "goodtoken", "deviceName": "测试手机"])
        runOnSessionQueue(session) {}

        let events = conn.sentEvents()
        let ack = events.first { $0["op"] as? String == "hello-ack" }.flatMap(decryptAck)
        XCTAssertNotNil(ack, "应收到（解密后的）hello-ack")
        XCTAssertEqual(ack?["ok"] as? Bool, true)
        XCTAssertEqual(ack?["serverName"] as? String, "TestMac")
        XCTAssertNotNil(events.first { $0["op"] as? String == "screen-info" })
        XCTAssertNotNil(events.first { $0["op"] as? String == "capture-state" })
        conn.close()
    }

    /// T80：hello-ack 按更新来源携带 apkUrl（release/GitHub）或 apkPort（debug/本地分享）。
    func testHelloAckCarriesApkUpdateFields() throws {
        let (session, conn) = makeSession()
        session.apkUpdateProvider = {
            ApkUpdateAnnouncement(versionName: "1.22-t80", versionCode: 25,
                                  port: 0, url: "https://example.com/app.apk")
        }
        sendHello(conn, ["op": "hello", "token": "goodtoken", "deviceName": "测试手机"])
        runOnSessionQueue(session) {}
        let ack = conn.sentEvents().first { $0["op"] as? String == "hello-ack" }.flatMap(decryptAck)
        XCTAssertEqual(ack?["apkVersion"] as? String, "1.22-t80")
        XCTAssertEqual((ack?["apkCode"] as? NSNumber)?.intValue, 25)
        XCTAssertEqual(ack?["apkUrl"] as? String, "https://example.com/app.apk")
        XCTAssertNil(ack?["apkPort"], "port=0 时不应下发 apkPort")
        conn.close()

        let (session2, conn2) = makeSession()
        session2.apkUpdateProvider = {
            ApkUpdateAnnouncement(versionName: "1.22-t80", versionCode: 25, port: 6608)
        }
        sendHello(conn2, ["op": "hello", "token": "goodtoken", "deviceName": "测试手机"])
        runOnSessionQueue(session2) {}
        let ack2 = conn2.sentEvents().first { $0["op"] as? String == "hello-ack" }.flatMap(decryptAck)
        XCTAssertEqual((ack2?["apkPort"] as? NSNumber)?.intValue, 6608)
        XCTAssertNil(ack2?["apkUrl"], "本地分享不应下发 apkUrl")
        conn2.close()
    }

    func testWrongTokenRejectedAndClosed() throws {
        let (session, conn) = makeSession()
        sendHello(conn, ["op": "hello", "token": "WRONG"])
        runOnSessionQueue(session) {}

        let events = conn.sentEvents()
        let error = events.first { $0["op"] as? String == "error" }
        XCTAssertNotNil(error, "应收到 error")
        XCTAssertEqual(error?["code"] as? String, "auth")
        XCTAssertNil(events.first { $0["op"] as? String == "hello-ack" })
        // close 延迟 0.3s，等一拍
        let exp = expectation(description: "closed")
        session.queue.asyncAfter(deadline: .now() + 0.5) { exp.fulfill() }
        wait(for: [exp], timeout: 2)
        XCTAssertTrue(conn.closed, "错误 token 必须断开")
    }

    func testNonLANPeerRejected() throws {
        let (session, conn) = makeSession(peer: "88.88.88.88:1234")
        sendHello(conn, ["op": "hello", "token": "goodtoken"])
        runOnSessionQueue(session) {}

        let events = conn.sentEvents()
        XCTAssertEqual(events.first { $0["op"] as? String == "error" }?["code"] as? String, "forbidden")
    }

    func testRequestBeforeHelloRejected() throws {
        let (session, conn) = makeSession()
        conn.simulateInbound(ProtocolFrame.json(["op": "ping"])!.encoded())
        runOnSessionQueue(session) {}
        let events = conn.sentEvents()
        XCTAssertEqual(events.first { $0["op"] as? String == "error" }?["code"] as? String, "auth")
        conn.close()
    }

    /// 轮询等待跨队列异步生效（注册表回调在 registry queue 上执行）。
    private func waitUntilTrue(_ message: String, timeout: TimeInterval = 2,
                               _ cond: @escaping () -> Bool) {
        let deadline = Date().addingTimeInterval(timeout)
        while !cond() && Date() < deadline { Thread.sleep(forTimeInterval: 0.02) }
        XCTAssertTrue(cond(), message)
    }

    /// 完整复刻 Runtime.init 的双向接线拓扑（曾因只接单向漏过死锁）。
    /// 死锁环：registry queue 同步回调 → setViewers → startIfNeeded → emitState
    /// → broadcastEvent → queue.sync 回注册表队列。本测试把两条边都接上，
    /// 断言状态事件与帧流都能走通、断开后捕获自停。
    func testRuntimeWiringFullCycleNoDeadlock() throws {
        // 捕获 → 注册表两条回调（生产接线），与 setUp 里的注册表 → 捕获合成完整环
        capture.onStateChange = { [weak registry] event in registry?.broadcastEvent(event) }
        capture.onFrame = { [weak registry] jpeg in registry?.broadcastVideo(jpeg, h264: false) }
        defer {
            capture.onStateChange = nil
            capture.onFrame = nil
        }

        let (session, conn) = makeSession()
        sendHello(conn, ["op": "hello", "token": "goodtoken"])
        conn.simulateInbound(ProtocolFrame.json(["op": "subscribe", "video": true])!.encoded())
        runOnSessionQueue(session) {}

        // emitState 路径：capture-state 应经 broadcastEvent 送达会话
        waitUntilTrue("应经广播链收到 capture-state") {
            conn.sentEvents().contains { $0["op"] as? String == "capture-state" }
        }
        // broadcastVideo 路径：帧应送达会话
        waitUntilTrue("应经广播链收到视频帧") { conn.sentJpegFrames() >= 1 }
        XCTAssertTrue(capture.isRunning)

        // 断开 → 订阅归零 → 捕获自动停止
        conn.close()
        waitUntilTrue("断开后捕获应自动停止") { !self.capture.isRunning }
    }

    /// 注册表层回归：观看者回调里 queue.sync 回注册表队列不得死锁。
    /// （旧实现在注册表队列上同步调回调，正是 e2e 全挂的根因；若回归，
    /// 本测试 expectation 超时失败而非永久卡死。）
    func testViewerNotifyDoesNotSyncBackOnRegistryQueue() {
        let freshRegistry = SessionRegistry()
        freshRegistry.onViewersChanged = { [weak freshRegistry] _ in
            // 模拟 capture.setViewers → emitState 的回环：queue.sync 回注册表
            freshRegistry?.broadcastEvent(.pong(id: nil))
        }
        let conn = FakeConnection()
        let stub = Session(connection: conn, tokenStore: InMemoryTokenStore(),
                           lanGuard: lanGuard, router: router, registry: freshRegistry)
        let done = expectation(description: "add→notify→回调回环不死锁")
        DispatchQueue.global().async {
            freshRegistry.add(stub)
            DispatchQueue.global().asyncAfter(deadline: .now() + 0.3) { done.fulfill() }
        }
        wait(for: [done], timeout: 3)
    }

    /// 订阅链路端到端：subscribe 带 active/viewportW → 注册表统计 → 捕获降帧/缩放。
    func testBackgroundViewerThrottlesFpsAndViewportScales() throws {
        let (session, conn) = makeSession()
        sendHello(conn, ["op": "hello", "token": "goodtoken"])
        conn.simulateInbound(ProtocolFrame.json(["op": "subscribe", "video": true,
                                                 "viewportW": 720])!.encoded())
        runOnSessionQueue(session) {}
        waitUntilTrue("订阅后应自动启动") { self.capture.isRunning }
        waitUntilTrue("应按手机视口缩放") { self.capture.currentInfo().maxWidth == 720 }
        XCTAssertEqual(capture.currentInfo().fps, settings.fps, "前台应全帧率")

        // 退后台不退订：降帧保活
        conn.simulateInbound(ProtocolFrame.json(["op": "subscribe", "video": true,
                                                 "active": false])!.encoded())
        runOnSessionQueue(session) {}
        waitUntilTrue("退后台应降帧") { self.capture.currentInfo().fps == self.capture.idleFps }
        XCTAssertTrue(capture.isRunning, "后台保活不应停止捕获")

        // 回前台恢复全帧率与新视口
        conn.simulateInbound(ProtocolFrame.json(["op": "subscribe", "video": true,
                                                 "active": true, "viewportW": 1080])!.encoded())
        runOnSessionQueue(session) {}
        waitUntilTrue("回前台应恢复全帧率") { self.capture.currentInfo().fps == self.settings.fps }
        XCTAssertEqual(capture.currentInfo().maxWidth, 1080)

        capture.stop()
        conn.close()
    }

    func testVideoSubscriptionAndBroadcast() throws {
        let (session, conn) = makeSession()
        sendHello(conn, ["op": "hello", "token": "goodtoken"])
        runOnSessionQueue(session) {}
        conn.clearSent()

        // 启动 mock 捕获并广播
        capture.onFrame = { [weak self] jpeg in self?.registry.broadcastVideo(jpeg, h264: false) }
        capture.startIfNeeded()
        XCTAssertTrue(capture.isRunning)

        // 未订阅 → 不收帧
        runOnSessionQueue(session) {}
        XCTAssertEqual(conn.sentJpegFrames(), 0, "未订阅不应收到帧")

        // 订阅
        conn.simulateInbound(ProtocolFrame.json(["op": "subscribe", "video": true])!.encoded())
        runOnSessionQueue(session) {}

        let gotFrames = expectation(description: "frames")
        session.queue.asyncAfter(deadline: .now() + 0.5) { gotFrames.fulfill() }
        wait(for: [gotFrames], timeout: 3)
        XCTAssertGreaterThanOrEqual(conn.sentJpegFrames(), 1, "订阅后应收到视频帧")

        capture.stop()
        conn.close()
    }

    func testUnsubscribedSessionGetsNoFramesAfterUnsubscribe() throws {
        let (session, conn) = makeSession()
        sendHello(conn, ["op": "hello", "token": "goodtoken"])
        conn.simulateInbound(ProtocolFrame.json(["op": "subscribe", "video": true])!.encoded())
        conn.simulateInbound(ProtocolFrame.json(["op": "subscribe", "video": false])!.encoded())
        runOnSessionQueue(session) {}
        XCTAssertFalse(session.wantsVideo)
        capture.onFrame = { [weak self] jpeg in self?.registry.broadcastVideo(jpeg, h264: false) }
        capture.startIfNeeded()
        runOnSessionQueue(session) {}
        XCTAssertEqual(conn.sentJpegFrames(), 0)
        capture.stop()
        conn.close()
    }

    /// T87：subscribe 一次带多个字段（video/active/viewportW）只触发一次观看者统计通知；
    /// 重复相同报文不触发；退订复位 active/viewport 并只触发一次。
    func testSubscribeAppliesMultipleFieldsWithSingleNotification() {
        let fresh = SessionRegistry()
        let (session, conn) = makeSession(on: fresh)
        helloAndSubscribe(conn, extra: ["active": false, "viewportW": 720])
        runOnSessionQueue(session) {}
        XCTAssertEqual(fresh.viewersDidChangeRequests, 1, "一次 subscribe 应只通知一次")
        XCTAssertTrue(session.wantsVideo)
        XCTAssertFalse(session.isViewerActive)
        XCTAssertEqual(session.viewportWidth, 720)

        conn.simulateInbound(ProtocolFrame.json(["op": "subscribe", "video": true,
                                                 "active": false, "viewportW": 720])!.encoded())
        runOnSessionQueue(session) {}
        XCTAssertEqual(fresh.viewersDidChangeRequests, 1, "参数未变不应再通知")

        conn.simulateInbound(ProtocolFrame.json(["op": "subscribe", "video": true,
                                                 "active": true, "viewportW": 1080])!.encoded())
        runOnSessionQueue(session) {}
        XCTAssertEqual(fresh.viewersDidChangeRequests, 2, "一次修改两个字段也只通知一次")
        XCTAssertTrue(session.isViewerActive)
        XCTAssertEqual(session.viewportWidth, 1080)

        conn.simulateInbound(ProtocolFrame.json(["op": "subscribe", "video": false])!.encoded())
        runOnSessionQueue(session) {}
        XCTAssertEqual(fresh.viewersDidChangeRequests, 3, "退订只通知一次")
        XCTAssertFalse(session.wantsVideo)
        XCTAssertTrue(session.isViewerActive, "退订复位 active")
        XCTAssertNil(session.viewportWidth, "退订复位 viewport")
        fresh.onViewersChanged = nil
    }

    /// T87：广播视频帧只编码一次，多个订阅会话收到完全相同的字节；未订阅会话不落帧。
    func testBroadcastVideoDeliversIdenticalEncodedFrameToAllSubscribers() {
        let fresh = SessionRegistry()
        let (s1, c1) = makeSession(on: fresh)
        let (s2, c2) = makeSession(on: fresh)
        let (s3, c3) = makeSession(on: fresh)
        for c in [c1, c2, c3] { sendHello(c, ["op": "hello", "token": "goodtoken"]) }
        c1.simulateInbound(ProtocolFrame.json(["op": "subscribe", "video": true])!.encoded())
        c2.simulateInbound(ProtocolFrame.json(["op": "subscribe", "video": true])!.encoded())
        runOnSessionQueue(s1) {}
        runOnSessionQueue(s2) {}
        runOnSessionQueue(s3) {}
        c1.clearSent(); c2.clearSent(); c3.clearSent()

        let payload = Data([0x00, 0x00, 0x00, 0x01, 0x65, 0x88, 0x84, 0x21])
        fresh.broadcastVideo(payload, h264: true)
        runOnSessionQueue(s1) {}
        runOnSessionQueue(s2) {}
        runOnSessionQueue(s3) {}

        let f1 = c1.sentFrames()
        let f2 = c2.sentFrames()
        XCTAssertEqual(f1.count, 1)
        XCTAssertEqual(f1[0].kind, .h264)
        XCTAssertEqual(f1[0].payload, payload)
        XCTAssertEqual(c1.sent, c2.sent, "所有订阅会话共享同一编码结果")
        XCTAssertEqual(f2.count, 1)
        XCTAssertEqual(c3.sentFrames().count, 0, "未订阅会话不应收到视频帧")
    }

    func testRegistryRemovesClosedSessions() throws {
        let (session, conn) = makeSession()
        runOnSessionQueue(session) { _ = self.registry.count() }
        let countBefore = self.registry.count()
        XCTAssertGreaterThanOrEqual(countBefore, 1)
        conn.close()
        // 等待关闭处理
        let exp = expectation(description: "wait")
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.3) { exp.fulfill() }
        wait(for: [exp], timeout: 2)
        XCTAssertEqual(registry.count(), 0, "关闭后会话应从注册表移除")
    }
}

// MARK: - T42 注册表聚合（ViewerStats）

extension SessionTests {
    /// 在独立注册表上构造会话（不触碰 setUp 的全局接线）。
    private func makeSession(on registry: SessionRegistry) -> (Session, FakeConnection) {
        let conn = FakeConnection()
        let session = Session(connection: conn, tokenStore: tokenStore,
                              lanGuard: lanGuard, router: router, registry: registry)
        registry.add(session)
        session.start()
        return (session, conn)
    }

    /// 多会话聚合：subscribers 计数、anyActive 取 OR、minWidth 取 min。
    func testViewerStatsAggregateAcrossSessions() {
        let fresh = SessionRegistry()
        var stats: [ViewerStats] = []
        fresh.onViewersChanged = { stats.append($0) }

        let (s1, c1) = makeSession(on: fresh)
        let (s2, c2) = makeSession(on: fresh)
        for c in [c1, c2] {
            sendHello(c, ["op": "hello", "token": "goodtoken"])
        }
        c1.simulateInbound(ProtocolFrame.json(["op": "subscribe", "video": true,
                                               "active": true, "viewportW": 1080])!.encoded())
        waitUntilTrue("应统计到 1 个活跃订阅") { stats.last == ViewerStats(subscribers: 1, anyActive: true, minWidth: 1080) }

        c2.simulateInbound(ProtocolFrame.json(["op": "subscribe", "video": true,
                                               "active": false, "viewportW": 720])!.encoded())
        waitUntilTrue("聚合应取 OR/min") {
            stats.last == ViewerStats(subscribers: 2, anyActive: true, minWidth: 720)
        }

        // s1 退订 → 只剩 s2（后台）
        c1.simulateInbound(ProtocolFrame.json(["op": "subscribe", "video": false])!.encoded())
        waitUntilTrue("退订后应只剩后台订阅") {
            stats.last == ViewerStats(subscribers: 1, anyActive: false, minWidth: 720)
        }
        _ = s1; _ = s2
        fresh.onViewersChanged = nil
    }

    /// 已关闭会话不计入统计；stats 未变化不重复回调。
    func testViewerStatsExcludeClosedAndSkipNoop() {
        let fresh = SessionRegistry()
        var calls = 0
        var last: ViewerStats?
        fresh.onViewersChanged = { calls += 1; last = $0 }

        let (session, conn) = makeSession(on: fresh)
        sendHello(conn, ["op": "hello", "token": "goodtoken"])
        conn.simulateInbound(ProtocolFrame.json(["op": "subscribe", "video": true])!.encoded())
        waitUntilTrue("首次订阅应回调") { calls >= 1 && last?.subscribers == 1 }

        let before = calls
        // 未变化的事件（hello 无关订阅）不应再回调
        conn.simulateInbound(ProtocolFrame.json(["op": "ping"])!.encoded())
        let exp = expectation(description: "noop 静默")
        DispatchQueue.global().asyncAfter(deadline: .now() + 0.2) { exp.fulfill() }
        wait(for: [exp], timeout: 2)
        XCTAssertEqual(calls, before, "stats 未变不应重复回调")

        // 关闭 → 订阅归零 → 回调一次
        conn.close()
        waitUntilTrue("关闭后应回调归零") { last?.subscribers == 0 }
    }
}

// MARK: - T42 六大实机场景的单元级等价物

extension SessionTests {
    /// 接好 Runtime 同款双向接线的辅助（场景测试都基于它）。
    private func wireFullRuntime() {
        registry.onViewersChanged = { [weak capture] stats in capture?.setViewers(stats) }
        capture.onStateChange = { [weak registry] event in registry?.broadcastEvent(event) }
        capture.onFrame = { [weak registry] jpeg in registry?.broadcastVideo(jpeg, h264: false) }
    }

    private func helloAndSubscribe(_ conn: FakeConnection,
                                   extra: [String: Any] = [:]) {
        var sub: [String: Any] = ["op": "subscribe", "video": true]
        sub.merge(extra) { _, new in new }
        sendHello(conn, ["op": "hello", "token": "goodtoken"])
        conn.simulateInbound(ProtocolFrame.json(sub)!.encoded())
    }

    /// 场景2：连接后退后台（active=false）——Mock 源仍按 idleFps 定时出帧喂看门狗，
    /// 空闲超过原阈值也不得掉线（「回前台免重连」承诺的根基）。
    func testScenario2BackgroundHeartbeatKeepsSessionAlive() throws {
        wireFullRuntime()
        let (session, conn) = makeSession()
        session.idleTimeout = 0.8   // 加速看门狗（生产默认 45s）
        helloAndSubscribe(conn, extra: ["active": false])
        runOnSessionQueue(session) {}
        waitUntilTrue("后台应降帧运行") { self.capture.currentInfo().fps == self.capture.idleFps }

        // 等待 > 2× 看门狗阈值：期间心跳帧应持续外发，会话不得被掐
        let exp = expectation(description: "等待 2.5s")
        DispatchQueue.global().asyncAfter(deadline: .now() + 2.5) { exp.fulfill() }
        wait(for: [exp], timeout: 4)

        XCTAssertFalse(session.isClosed, "后台保活心跳应喂住看门狗，不掉线")
        XCTAssertEqual(session.state, .active)
        let frames = conn.sentJpegFrames()
        XCTAssertGreaterThanOrEqual(frames, 1, "后台期间应收到 1fps 心跳帧")
        capture.stop()
        conn.close()
    }

    /// T64 控制帧心跳：事件驱动捕获下静止画面无视频帧，注册表对订阅会话周期广播
    /// `heartbeat` 事件并刷新空闲看门狗——真实捕获 + 静止画面场景的保活根基。
    /// 本测试关掉捕获（无任何视频帧），只靠心跳撑过 2× 看门狗阈值。
    func testControlHeartbeatFeedsWatchdogWithoutVideoFrames() throws {
        wireFullRuntime()
        settings.captureEnabled = false        // 无帧环境：保活只能靠心跳
        registry.startHeartbeat(interval: 0.2)
        let (session, conn) = makeSession()
        session.idleTimeout = 0.8              // 加速看门狗（生产默认 45s）
        helloAndSubscribe(conn, extra: ["active": false])
        runOnSessionQueue(session) {}

        // 等待 > 2× 看门狗阈值：期间无入站、无视频帧，只有 heartbeat 外发
        let exp = expectation(description: "等待 2.5s")
        DispatchQueue.global().asyncAfter(deadline: .now() + 2.5) { exp.fulfill() }
        wait(for: [exp], timeout: 4)

        XCTAssertFalse(session.isClosed, "heartbeat 控制帧应喂住看门狗，不掉线")
        XCTAssertEqual(session.state, .active)
        XCTAssertEqual(conn.sentJpegFrames(), 0, "该场景不应有任何视频帧")
        let heartbeats = conn.sentEvents().filter { $0["op"] as? String == "heartbeat" }
        XCTAssertGreaterThanOrEqual(heartbeats.count, 3, "应持续收到 heartbeat 事件")
        conn.close()
    }

    /// T64 控制帧心跳只发给视频订阅会话：仅握手未订阅的会话不收心跳（减少空转）。
    func testControlHeartbeatSkipsNonSubscribedSessions() throws {
        wireFullRuntime()
        settings.captureEnabled = false
        registry.startHeartbeat(interval: 0.2)
        let (session, conn) = makeSession()    // 只 hello，不 subscribe
        sendHello(conn, ["op": "hello", "token": "goodtoken"])
        runOnSessionQueue(session) {}
        conn.clearSent()

        let exp = expectation(description: "等待 1s")
        DispatchQueue.global().asyncAfter(deadline: .now() + 1.0) { exp.fulfill() }
        wait(for: [exp], timeout: 3)

        let heartbeats = conn.sentEvents().filter { $0["op"] as? String == "heartbeat" }
        XCTAssertEqual(heartbeats.count, 0, "未订阅视频不应收到心跳")
        conn.close()
    }

    /// 场景4：放大是客户端本地行为（T34：不发 Mac）。协议层等价物 =
    /// 回前台重发相同 subscribe 报文必须幂等：不重复回调、不重启捕获、状态不漂移。
    func testScenario4DuplicateSubscribeIsIdempotent() {
        let fresh = SessionRegistry()
        var calls = 0
        fresh.onViewersChanged = { _ in calls += 1 }
        let (session, conn) = makeSession(on: fresh)
        helloAndSubscribe(conn, extra: ["active": false, "viewportW": 720])
        runOnSessionQueue(session) {}
        waitUntilTrue("首次订阅生效") { calls >= 1 }

        let before = calls
        // 模拟回前台/重发：报文重复到达
        conn.simulateInbound(ProtocolFrame.json(["op": "subscribe", "video": true,
                                                 "active": false, "viewportW": 720])!.encoded())
        runOnSessionQueue(session) {}
        let exp = expectation(description: "静默窗口")
        DispatchQueue.global().asyncAfter(deadline: .now() + 0.2) { exp.fulfill() }
        wait(for: [exp], timeout: 2)
        XCTAssertEqual(calls, before, "重复订阅 stats 未变不应重复回调")
        XCTAssertEqual(session.viewportWidth, 720)
        XCTAssertTrue(session.wantsVideo)
        fresh.onViewersChanged = nil
    }

    /// 场景5：后台被杀（内核发 FIN）→ 捕获自停；重启重连（新会话同 token）
    /// → 订阅后捕获自愈。断言「杀→停」与「重连→恢复」两段。
    func testScenario5KillThenReconnectRecoversCapture() throws {
        wireFullRuntime()
        let (s1, c1) = makeSession()
        s1.idleTimeout = 30
        helloAndSubscribe(c1, extra: ["active": false])
        runOnSessionQueue(s1) {}
        waitUntilTrue("后台订阅应启动捕获") { self.capture.isRunning }

        // 进程被杀：内核关闭 socket → FIN
        c1.close()
        waitUntilTrue("杀掉后捕获应自停") { !self.capture.isRunning }

        // 重启重连：新会话（同 token）
        let (s2, c2) = makeSession()
        helloAndSubscribe(c2, extra: ["active": true, "viewportW": 1080])
        runOnSessionQueue(s2) {}
        waitUntilTrue("重连订阅后捕获应自愈") { self.capture.isRunning }
        waitUntilTrue("新会话应收到帧") { c2.sentJpegFrames() >= 1 }
        XCTAssertEqual(self.capture.currentInfo().maxWidth, 1080)
        capture.stop()
        c2.close()
    }

    /// 场景6：骤断网（无 FIN）——发送积压超限后帧被丢、lastActivity 停止刷新，
    /// 空闲看门狗应掐掉僵尸会话并联动停止捕获（不留 45min 空转）。
    func testScenario6AbruptDropBacklogTriggersWatchdogAndStopsCapture() {
        wireFullRuntime()
        let (session, conn) = makeSession()
        session.idleTimeout = 0.6   // 加速看门狗
        helloAndSubscribe(conn)
        runOnSessionQueue(session) {}
        waitUntilTrue("订阅应启动捕获") { self.capture.isRunning }

        // 模拟网络骤断：对端收不走，发送积压堆积到背压上限
        conn.sendBacklog = registry.videoBacklogLimit
        let framesBefore = conn.sentJpegFrames()

        let exp = expectation(description: "等待看门狗")
        DispatchQueue.global().asyncAfter(deadline: .now() + 1.5) { exp.fulfill() }
        wait(for: [exp], timeout: 4)

        XCTAssertTrue(session.isClosed, "积压超限 → 无活跃信号 → 看门狗应掐掉僵尸会话")
        waitUntilTrue("捕获应联动停止") { !self.capture.isRunning }
        XCTAssertLessThanOrEqual(conn.sentJpegFrames(), framesBefore + 1,
                                 "积压超限后不应继续向死连接推帧")
    }
}

// MARK: - T43 设备记忆（配对签发 / 免扫码直连 / 撤销拒绝 / 老客户端兼容）

extension SessionTests {
    /// 构造带设备目录的会话（Runtime 同款装配）。
    private func makeSession(devices: DeviceDirectory) -> (Session, FakeConnection) {
        let conn = FakeConnection()
        conn.peerAddress = "192.168.1.55:5000"
        let session = Session(connection: conn, tokenStore: tokenStore,
                              lanGuard: lanGuard, router: router, registry: registry,
                              devices: devices, macModel: "MacBookPro16,1")
        registry.add(session)
        session.start()
        return (session, conn)
    }

    private func ackEvent(_ conn: FakeConnection) -> [String: Any]? {
        guard let outer = conn.sentEvents().first(where: { $0["op"] as? String == "hello-ack" }) else {
            return nil
        }
        return decryptAck(outer)
    }

    /// 场景1：扫码配对（全局令牌 + deviceId）→ ack 带专用令牌与本机型号，目录登记。
    func testPairedHelloIssuesDeviceToken() {
        let dir = InMemoryDeviceDirectory()
        let (session, conn) = makeSession(devices: dir)
        sendHello(conn, ["op": "hello", "token": "goodtoken", "deviceName": "张三的手机", "deviceId": "phone-uuid-1", "model": "Pixel 7"])
        runOnSessionQueue(session) {}

        let ack = ackEvent(conn)
        XCTAssertEqual(ack?["ok"] as? Bool, true)
        let issued = ack?["deviceToken"] as? String
        XCTAssertNotNil(issued, "配对成功应签发专用令牌")
        XCTAssertEqual(ack?["macModel"] as? String, "MacBookPro16,1")
        let d = dir.device(id: "phone-uuid-1")
        XCTAssertEqual(d?.token, issued)
        XCTAssertEqual(d?.name, "张三的手机")
        XCTAssertEqual(d?.model, "Pixel 7")
        XCTAssertEqual(d?.platform, "Android")
        XCTAssertEqual(d?.lastHost, "192.168.1.55")
        XCTAssertNotNil(d?.lastSeen, "登记应含上次连接时间")
        XCTAssertNotNil(d?.firstSeen, "登记应含首次配对时间")
        XCTAssertEqual(d?.trusted, true, "配对即恢复信任")
        XCTAssertEqual(d?.lastToken, issued, "电脑端应保存该手机的上次令牌")
        XCTAssertFalse(d!.tokenExpired(), "配对应刷新令牌生效时间（新周期）")
        conn.close()
    }

    /// T51：hello 上报 osVersion → 设备目录 platform 存真实系统版本；
    /// 直连也刷新（系统升级后再次直连，目录跟着更新）。
    func testHelloOsVersionRegisteredAndRefreshed() {
        let dir = InMemoryDeviceDirectory()
        let (session, conn) = makeSession(devices: dir)
        sendHello(conn, ["op": "hello", "token": "goodtoken", "deviceName": "李四的手机",
                         "deviceId": "phone-uuid-os", "model": "Redmi K80",
                         "osVersion": "Android 15"])
        runOnSessionQueue(session) {}
        let issued = ackEvent(conn)?["deviceToken"] as? String
        XCTAssertNotNil(issued, "配对成功应签发专用令牌")
        let d = dir.device(id: "phone-uuid-os")
        XCTAssertEqual(d?.model, "Redmi K80")
        XCTAssertEqual(d?.platform, "Android 15", "目录应保存 hello 上报的系统版本")
        conn.close()

        // 直连（持专用令牌）携带更新后的系统版本 → 刷新目录 platform
        let (session2, conn2) = makeSession(devices: dir)
        sendHello(conn2, ["op": "hello", "deviceToken": issued!, "deviceId": "phone-uuid-os",
                          "deviceName": "李四的手机", "model": "Redmi K80",
                          "osVersion": "Android 16"])
        runOnSessionQueue(session2) {}
        XCTAssertEqual(ackEvent(conn2)?["ok"] as? Bool, true, "直连应成功")
        XCTAssertEqual(dir.device(id: "phone-uuid-os")?.platform, "Android 16",
                       "直连上报的新系统版本应刷新目录")
        conn2.close()
    }

    /// 场景2：登记过的手机有历史记录可看——直连刷新 lastSeen/lastHost，firstSeen 保留。
    /// 场景3：受信任设备持专用令牌再次连接 → 免扫码直连成功。
    func testDeviceTokenReconnectWithoutPairing() throws {
        let dir = InMemoryDeviceDirectory()
        let d0 = dir.registerOrUpdate(id: "phone-uuid-2", name: "旧名", model: "Pixel 7",
                                      platform: "Android", host: "10.0.0.1")
        dir.setTrusted(id: "phone-uuid-2", trusted: true)
        let firstSeen = dir.device(id: "phone-uuid-2")?.firstSeen
        try Thread.sleep(forTimeInterval: 0.05) // 保证 lastSeen 可见推进

        let (session, conn) = makeSession(devices: dir)
        sendHello(conn, ["op": "hello", "deviceToken": d0.token, "deviceName": "新名", "deviceId": "phone-uuid-2"])
        runOnSessionQueue(session) {}

        XCTAssertEqual(ackEvent(conn)?["ok"] as? Bool, true, "受信任设备应免扫码直连成功")
        XCTAssertFalse(session.isClosed)
        XCTAssertEqual(dir.device(id: "phone-uuid-2")?.lastHost, "192.168.1.55",
                       "直连应刷新上次连接地址")
        XCTAssertEqual(dir.device(id: "phone-uuid-2")?.name, "新名")
        XCTAssertEqual(dir.device(id: "phone-uuid-2")?.firstSeen, firstSeen,
                       "历史记录的首次配对时间应保留")
        XCTAssertEqual(dir.device(id: "phone-uuid-2")?.token, d0.token, "直连不得换发令牌")
        conn.close()
    }

    /// 场景4（直连授权流，按用户推演）：
    /// 非信任+有效令牌 → 通过；令牌过期后直连（非信任）→ 拒绝；
    /// 重新扫码 → 恢复信任；受信任设备的过期令牌直连 → 通过；
    /// 单纯 deviceId（无令牌）无论信任与否都不能直连；id+错误令牌 → 拒绝。
    func testDirectConnectAuthorizationFlow() throws {
        let dir = InMemoryDeviceDirectory()

        // ① 非信任 + 有效令牌直连 → 通过
        let d0 = dir.registerOrUpdate(id: "phone-uuid-4", name: "a", model: "Pixel 7",
                                      platform: "Android", host: "10.0.0.9")
        XCTAssertEqual(d0.trusted, false, "新登记默认非信任")
        XCTAssertEqual(d0.lastToken, d0.token, "签发时保存上次令牌")
        let (session1, conn1) = makeSession(devices: dir)
        sendHello(conn1, ["op": "hello", "deviceToken": d0.token, "deviceId": "phone-uuid-4", "deviceName": "a"])
        runOnSessionQueue(session1) {}
        XCTAssertEqual(ackEvent(conn1)?["ok"] as? Bool, true,
                       "非信任设备持有效令牌应可直连")
        conn1.close()

        // ② 令牌过期（拨回 31 天前）后直连（仍非信任）→ 拒绝
        dir.renewToken(id: "phone-uuid-4", at: Date().addingTimeInterval(-9 * 3600))
        let (session2, conn2) = makeSession(devices: dir)
        sendHello(conn2, ["op": "hello", "deviceToken": d0.token, "deviceId": "phone-uuid-4", "deviceName": "a"])
        runOnSessionQueue(session2) {}
        let events2 = conn2.sentEvents()
        XCTAssertTrue(events2.contains { $0["op"] as? String == "error" },
                      "非信任设备令牌过期后直连必须被拒")
        XCTAssertNil(events2.first { $0["op"] as? String == "hello-ack" })
        XCTAssertTrue(session2.isClosed, "过期被拒应断开")
        conn2.close()

        // ③ 重新扫码配对 → 恢复信任 + 令牌续期（确定性签发不换发）
        let (session3, conn3) = makeSession(devices: dir)
        sendHello(conn3, ["op": "hello", "token": "goodtoken", "deviceName": "a", "deviceId": "phone-uuid-4", "model": "Pixel 7"])
        runOnSessionQueue(session3) {}
        XCTAssertEqual(ackEvent(conn3)?["ok"] as? Bool, true, "重新扫码应配对成功")
        let afterRePair = dir.device(id: "phone-uuid-4")
        XCTAssertEqual(afterRePair?.trusted, true, "重新扫码应恢复信任")
        XCTAssertEqual(afterRePair?.token, d0.token, "重新配对不得换发令牌")
        XCTAssertFalse(afterRePair!.tokenExpired(), "重新配对应刷新令牌生效时间")
        conn3.close()

        // ④ 设置为信任手机后，令牌过期直连 → 通过（信任豁免过期）
        dir.renewToken(id: "phone-uuid-4", at: Date().addingTimeInterval(-9 * 3600))
        XCTAssertTrue(dir.device(id: "phone-uuid-4")!.tokenExpired())
        let (session4, conn4) = makeSession(devices: dir)
        sendHello(conn4, ["op": "hello", "deviceToken": d0.token, "deviceId": "phone-uuid-4", "deviceName": "a"])
        runOnSessionQueue(session4) {}
        XCTAssertEqual(ackEvent(conn4)?["ok"] as? Bool, true,
                       "受信任设备的过期令牌仍应可直连")
        XCTAssertFalse(dir.device(id: "phone-uuid-4")!.tokenExpired(),
                       "直连成功应活跃续期")
        conn4.close()

        // ⑤ 单纯 deviceId（无令牌、无全局令牌）→ 拒绝（无论信任与否）
        let (session5, conn5) = makeSession(devices: dir)
        sendHello(conn5, ["op": "hello", "deviceId": "phone-uuid-4", "deviceName": "a"])
        runOnSessionQueue(session5) {}
        let events5 = conn5.sentEvents()
        XCTAssertNil(events5.first { $0["op"] as? String == "hello-ack" },
                     "单纯手机 id 不能直连")
        XCTAssertTrue(events5.contains { $0["op"] as? String == "error" })
        XCTAssertTrue(session5.isClosed)
        conn5.close()

        // ⑥ deviceId + 错误令牌 → 拒绝（id 与上次令牌必须成对匹配）
        let (session6, conn6) = makeSession(devices: dir)
        sendHello(conn6, ["op": "hello", "deviceId": "phone-uuid-4", "deviceToken": "deadbeef\(String(repeating: "0", count: 24))", "deviceName": "a"])
        runOnSessionQueue(session6) {}
        let events6 = conn6.sentEvents()
        XCTAssertNil(events6.first { $0["op"] as? String == "hello-ack" },
                     "id 与令牌不匹配不能直连")
        XCTAssertTrue(events6.contains { $0["op"] as? String == "error" })
        XCTAssertTrue(session6.isClosed)
        conn6.close()
    }

    /// 场景5：删除设备（撤销令牌）后用旧专用令牌 → 拒绝。
    func testRevokedDeviceTokenRejected() {
        let dir = InMemoryDeviceDirectory()
        let d = dir.registerOrUpdate(id: "phone-uuid-3", name: "a", model: "", platform: "", host: "h")
        dir.remove(id: "phone-uuid-3")

        let (session, conn) = makeSession(devices: dir)
        sendHello(conn, ["op": "hello", "deviceToken": d.token, "deviceName": "x", "deviceId": "phone-uuid-3"])
        runOnSessionQueue(session) {}

        let events = conn.sentEvents()
        XCTAssertTrue(events.contains { $0["op"] as? String == "error" },
                      "撤销后的专用令牌必须被拒")
        XCTAssertNil(events.first { $0["op"] as? String == "hello-ack" })
        XCTAssertTrue(session.isClosed, "鉴权失败应断开")
    }

    /// 场景6：老客户端 hello（仅全局令牌，无 deviceId）→ 行为不变，不签发专用令牌。
    func testLegacyHelloWithoutDeviceIdUnchanged() {
        let dir = InMemoryDeviceDirectory()
        let (session, conn) = makeSession(devices: dir)
        sendHello(conn, ["op": "hello", "token": "goodtoken", "deviceName": "旧手机"])
        runOnSessionQueue(session) {}

        let ack = ackEvent(conn)
        XCTAssertEqual(ack?["ok"] as? Bool, true)
        XCTAssertNil(ack?["deviceToken"], "老客户端不应签发专用令牌")
        XCTAssertTrue(dir.all().isEmpty, "无 deviceId 不得登记目录")
        conn.close()
    }

    /// 场景7：伪造专用令牌（无对应设备）→ 拒绝。
    func testForgedDeviceTokenRejected() {
        let dir = InMemoryDeviceDirectory()
        let (session, conn) = makeSession(devices: dir)
        sendHello(conn, ["op": "hello",
                         "deviceToken": "deadbeef000000000000000000000000",
                         "deviceName": "x",
                         "deviceId": "ghost"])
        runOnSessionQueue(session) {}

        let events = conn.sentEvents()
        XCTAssertTrue(events.contains { $0["op"] as? String == "error" },
                      "伪造专用令牌必须被拒")
        XCTAssertNil(events.first { $0["op"] as? String == "hello-ack" })
        XCTAssertTrue(session.isClosed)
        conn.close()
    }
}

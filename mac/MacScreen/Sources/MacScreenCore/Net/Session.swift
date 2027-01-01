import Foundation

/// 一个手机连接的会话：鉴权状态机 + 帧收发 + 命令分发。
/// 所有逻辑运行在 `queue`（串行队列）上。
public final class Session {
    public enum State: String {
        case awaitingHello   // 等待鉴权
        case active          // 已鉴权
        case closed
    }

    public static let protocolVersion = 1
    public static let helloTimeout: TimeInterval = 5
    /// 默认空闲超时（秒）。实例可覆写以便单测加速看门狗场景。
    public static let defaultIdleTimeout: TimeInterval = 45
    /// 空闲看门狗阈值：活跃 = 入站请求或视频帧外发或 heartbeat 控制帧外发
    /// （事件驱动捕获下静止画面无视频帧，靠注册表 heartbeat 续命）。
    public var idleTimeout: TimeInterval = Session.defaultIdleTimeout

    public let connection: Connection
    public let queue: DispatchQueue
    public private(set) var state: State = .awaitingHello
    public private(set) var deviceName = "unknown"
    /// 手机安装级 UUID（T43/T55）：hello 带来时记录，供设备目录反查与日志落盘命名。
    public private(set) var deviceId: String?
    /// T87：一次性应用 subscribe 的多个观看属性期间抑制逐属性通知。
    private var isApplyingSubscription = false
    /// 是否订阅视频帧。变化时通知注册表重算观看者统计（触发捕获门控启停）。
    public var wantsVideo = false {
        didSet {
            guard oldValue != wantsVideo, !isApplyingSubscription else { return }
            registry.viewersDidChange()
        }
    }
    /// 观看者是否前台活跃。退后台不退订：保持订阅 + Mac 端降到 idleFps 速率上限，
    /// 回前台免重连（手机熄屏深睡时 ping 被推迟，靠 Mac 端 heartbeat 控制帧喂看门狗）。
    public var isViewerActive = true {
        didSet {
            guard oldValue != isViewerActive, !isApplyingSubscription else { return }
            registry.viewersDidChange()
        }
    }
    /// 手机视口宽度提示（px）：Mac 按 min(设置 maxWidth, 视口) 缩放，省带宽与解码内存。
    public var viewportWidth: Int? {
        didSet {
            guard oldValue != viewportWidth, !isApplyingSubscription else { return }
            registry.viewersDidChange()
        }
    }
    public private(set) var isClosed = false
    public private(set) var connectedAt = Date()
    /// 是否已完成 hello 鉴权（T78 防休眠计数；锁保护供注册表跨队列读取）。
    private let authLock = NSLock()
    private var _isAuthenticated = false
    public var isAuthenticated: Bool {
        authLock.lock(); defer { authLock.unlock() }
        return _isAuthenticated
    }
    private func setAuthenticated(_ value: Bool) {
        authLock.lock()
        _isAuthenticated = value
        authLock.unlock()
    }

    /// T87：一次原子应用订阅参数并最多触发一次观看者统计通知。
    /// `wantsVideo=false` 时按既有语义复位前台活跃与视口；active/viewport 为 nil 表示保持原值。
    func applySubscription(wantsVideo: Bool, isViewerActive: Bool?, viewportWidth: Int?) {
        let newActive: Bool
        let newWidth: Int?
        if wantsVideo {
            newActive = isViewerActive ?? self.isViewerActive
            newWidth = viewportWidth ?? self.viewportWidth
        } else {
            newActive = true
            newWidth = nil
        }
        let changed = self.wantsVideo != wantsVideo
            || self.isViewerActive != newActive
            || self.viewportWidth != newWidth
        isApplyingSubscription = true
        self.wantsVideo = wantsVideo
        self.isViewerActive = newActive
        self.viewportWidth = newWidth
        isApplyingSubscription = false
        if changed { registry.viewersDidChange() }
    }

    private var decoder = FrameDecoder()
    private let tokenStore: TokenStore
    private let lanGuard: LANGuard
    private let router: CommandRouter
    private let registry: SessionRegistry
    /// 已配对设备目录（T43 设备记忆）。nil = 老行为（仅全局令牌，不签发专用令牌）。
    private let devices: DeviceDirectory?
    /// 本机型号（hello-ack 带给手机显示）。
    private let macModel: String
    /// hello-ack 时取 APK 更新信息（T46：电脑上有可下载的新版客户端时通知手机）；
    /// nil / 返回 nil = 不带字段（无 dist 产物或未开文件分享）。
    public var apkUpdateProvider: (() -> ApkUpdateAnnouncement?)?
    private var watchdog: DispatchSourceTimer?
    /// 最近活跃时刻（入站请求或视频帧外发都算）——只看屏幕不操作的会话靠视频流续命
    private var lastActivity = Date()
    /// 本次 hello 是否走加密信封（决定 hello-ack 是否封信封）。
    var helloEncrypted = false

    public init(connection: Connection,
                tokenStore: TokenStore,
                lanGuard: LANGuard,
                router: CommandRouter,
                registry: SessionRegistry,
                devices: DeviceDirectory? = nil,
                macModel: String = "") {
        self.connection = connection
        self.tokenStore = tokenStore
        self.lanGuard = lanGuard
        self.router = router
        self.registry = registry
        self.devices = devices
        self.macModel = macModel
        self.queue = DispatchQueue(label: "macscreen.session")
    }

    public func start() {
        connection.onReady = { [weak self] in self?.enforceLanPolicy() }
        connection.onReceive = { [weak self] data in self?.handleInbound(data) }
        connection.onClose = { [weak self] reason in self?.handleClosed(reason) }
        connection.start()
        scheduleHelloTimeout()
        Log.i("新连接：\(connection.peerAddress)")
    }

    // MARK: - 鉴权

    private func enforceLanPolicy() {
        queue.async { [weak self] in
            guard let self = self, self.state != .closed else { return }
            guard self.lanGuard.isAllowed(self.connection.peerAddress) else {
                Log.i("拒绝非局域网连接：\(self.connection.peerAddress)")
                self.sendEvent(ServerEvent.error(code: "forbidden", message: "仅允许局域网同网段连接", id: nil))
                self.close(afterDelay: 0.3)
                return
            }
        }
    }

    private func handleHello(_ req: Request) {
        cancelWatchdog()
        // 网段二次校验
        guard lanGuard.isAllowed(connection.peerAddress) else {
            sendEvent(ServerEvent.error(code: "forbidden", message: "仅允许局域网同网段连接", id: req.id))
            close(afterDelay: 0.3)
            return
        }
        let peerHost = Self.host(of: connection.peerAddress)

        // T43 路径 1：设备专用令牌直连（免扫码重连）。
        // 授权 = 双要素：deviceId + 上次令牌必须同时匹配目录记录；
        // 放行 = 受信任（令牌过期豁免）或 非信任但令牌未过期；
        // 非信任 + 过期 → 拒绝（须重新扫码恢复）；单纯 deviceId 无论信任与否都不能直连。
        if let dt = req.deviceToken, !dt.isEmpty, let dir = devices {
            let device: PairedDevice?
            if let did = req.deviceId, !did.isEmpty, let d = dir.device(id: did) {
                device = (d.lastToken == dt) ? d : nil   // id + 上次令牌必须成对匹配
            } else {
                device = dir.device(forToken: dt)        // 兼容：仅令牌反查
            }
            guard let device = device else {
                Log.i("直连令牌不匹配或设备已删除：\(connection.peerAddress)")
                sendEvent(ServerEvent.error(code: "auth", message: "deviceToken 无效，请重新扫码配对",
                                            id: req.id))
                close(afterDelay: 0.3)
                return
            }
            guard device.trusted || !device.tokenExpired() else {
                Log.i("非信任设备的专用令牌已过期，已拒绝：\(device.name) (\(connection.peerAddress))")
                sendEvent(ServerEvent.error(code: "auth",
                                            message: "设备令牌已过期且未被信任，请重新扫码配对",
                                            id: req.id))
                close(afterDelay: 0.3)
                return
            }
            deviceName = req.deviceName ?? device.name
            let refreshed = dir.registerOrUpdate(id: device.id, name: deviceName,
                                                 model: req.model ?? "",
                                                 platform: platform(of: req),
                                                 host: peerHost)
            dir.renewToken(id: device.id, at: Date())   // 活跃续期
            Log.i("设备直连（\(device.trusted ? "受信任" : "令牌有效")）：\(deviceName)"
                + "（\(describeDevice(req))）(\(connection.peerAddress))")
            completeHello(req, deviceToken: refreshed.token)
            return
        }

        // 路径 2/3：全局配对令牌（扫码/手动输入）或拒绝
        guard let token = req.token else {
            sendEvent(ServerEvent.error(code: "auth", message: "缺少 token", id: req.id))
            close(afterDelay: 0.3)
            return
        }
        guard token == tokenStore.token else {
            Log.i("鉴权失败：\(connection.peerAddress) token 不匹配")
            sendEvent(ServerEvent.error(code: "auth", message: "token 错误", id: req.id))
            close(afterDelay: 0.3)
            return
        }
        deviceName = req.deviceName ?? "phone"
        // T43：新客户端（带 deviceId）配对成功 → 注册并签发专用令牌；
        // 重新扫码 = 恢复信任 + 刷新令牌生效时间（新周期）
        var issued: String?
        if let dir = devices, let did = req.deviceId, !did.isEmpty {
            let d = dir.registerOrUpdate(id: did, name: deviceName,
                                         model: req.model ?? "", platform: platform(of: req),
                                         host: peerHost)
            dir.renewToken(id: did, at: Date())
            dir.setTrusted(id: did, trusted: true)
            issued = d.token
            Log.i("设备配对登记：\(deviceName)（\(describeDevice(req))，信任：是）")
        }
        completeHello(req, deviceToken: issued)
    }

    /// 统一完成 hello：置活跃态 + 看门狗 + ack/初始事件（ack 按需携带专用令牌）。
    /// hello-ack 含专用令牌，一律封加密信封（与请求同密钥）。
    private func completeHello(_ req: Request, deviceToken: String?) {
        state = .active
        setAuthenticated(true)
        registry.sessionDidAuthenticate()
        if let did = req.deviceId, !did.isEmpty { deviceId = did }
        scheduleIdleWatchdog()
        Log.i("设备已连接：\(deviceName) (\(connection.peerAddress))")
        let apk = apkUpdateProvider?()
        if let apk = apk {
            let source = apk.url.map { "GitHub \($0)" } ?? "本地分享端口 \(apk.port)"
            Log.i("下发更新提示：\(apk.versionName)（code=\(apk.versionCode)）→ \(deviceName)，来源：\(source)")
        } else {
            Log.i("未下发更新提示：无可用 APK 版本信息（\(deviceName)）")
        }
        let ack = ServerEvent.helloAck(serverName: router.serverName,
                                       protocolVersion: Self.protocolVersion,
                                       mock: router.mockMode,
                                       id: req.id,
                                       deviceToken: deviceToken,
                                       macModel: macModel.isEmpty ? nil : macModel,
                                       apkVersion: apk?.versionName,
                                       apkCode: apk?.versionCode,
                                       apkPort: apk.map { Int($0.port) },
                                       apkUrl: apk?.url)
        if helloEncrypted, let sealed = HelloCipher.seal(ack.dict, pairKey: tokenStore.pairKey) {
            sendEvent(ServerEvent(sealed))
        } else {
            sendEvent(ack)
        }
        sendEvent(ServerEvent.screenInfo(router.capture.currentInfo(), id: req.id))
        sendEvent(ServerEvent.captureState(enabled: router.capture.isRunning,
                                           permission: router.capture.permissionGranted,
                                           mock: router.capture.usingMock,
                                           id: req.id))
    }

    /// 平台/系统版本：优先 hello.osVersion 上报值（T51，如 "Android 15"），
    /// 缺失时退回由型号/名称粗分的推断（老用例/精简客户端兜底，仅记录展示用）。
    private func platform(of req: Request) -> String {
        if let os = req.osVersion, !os.isEmpty { return os }
        let s = (req.model ?? "") + " " + (req.deviceName ?? "")
        if s.lowercased().contains("iphone") || s.lowercased().contains("ipad") { return "iOS" }
        return "Android"
    }

    /// 设备描述（日志用）："Pixel 7 · Android 15"；缺失项逐个省略。
    private func describeDevice(_ req: Request) -> String {
        var parts: [String] = []
        if let m = req.model, !m.isEmpty { parts.append(m) }
        if let os = req.osVersion, !os.isEmpty { parts.append(os) }
        return parts.isEmpty ? "未知设备" : parts.joined(separator: " · ")
    }

    /// peerAddress（"host:port"）→ host 部分。
    static func host(of peer: String) -> String {
        guard let idx = peer.lastIndex(of: ":") else { return peer }
        return String(peer[..<idx])
    }

    // MARK: - 入站处理

    func handleInbound(_ data: Data) {
        queue.async { [weak self] in
            guard let self = self, !self.isClosed else { return }
            let frames = self.decoder.feed(data)
            guard !frames.isEmpty else { return }
            self.lastActivity = Date()
            for frame in frames {
                switch frame.kind {
                case .jpeg, .h264:
                    // 手机不会发视频；忽略
                    continue
                case .json:
                    // T44：握手强制加密信封（无 pairKey 无法握手；旧明文协议已移除）。
                    // 后续控制消息不含敏感字段，保持明文 JSON。
                    if self.state == .awaitingHello {
                        // T44：分步判定并记录原因（真机排查：非信封 = 旧客户端/未扫码；
                        // 解密失败 = 密钥不匹配 = 手机端保存的 k 与本机不一致，须重新扫码）
                        let raw = (try? JSONSerialization.jsonObject(with: frame.payload)) as? [String: Any]
                        guard let raw = raw, HelloCipher.isEnvelope(raw) else {
                            Log.i("握手被拒：收到未加密的明文 hello（旧版客户端？）：\(self.connection.peerAddress)")
                            self.sendEvent(ServerEvent.error(code: "auth",
                                                             message: "握手需加密信封，请升级手机端并扫码配对",
                                                             id: nil))
                            self.close(afterDelay: 0.3)
                            continue
                        }
                        guard let inner = HelloCipher.open(raw, pairKey: self.tokenStore.pairKey),
                              let innerData = try? JSONSerialization.data(withJSONObject: inner),
                              let req = Request.parse(innerData) else {
                            Log.i("握手被拒：加密信封解密失败（配对密钥不匹配，请重新扫码）：\(self.connection.peerAddress)")
                            self.sendEvent(ServerEvent.error(code: "auth",
                                                             message: "配对密钥不匹配，请在 Mac 菜单栏重新扫码配对",
                                                             id: nil))
                            self.close(afterDelay: 0.3)
                            continue
                        }
                        self.helloEncrypted = true
                        switch self.state {
                        case .awaitingHello:
                            if req.op == "hello" {
                                self.handleHello(req)
                            } else {
                                self.sendEvent(ServerEvent.error(code: "auth", message: "请先发送 hello", id: req.id))
                            }
                        default:
                            break
                        }
                        continue
                    }
                    guard let req = Request.parse(frame.payload) else {
                        self.sendEvent(ServerEvent.error(code: "bad-json", message: "无法解析 JSON", id: nil))
                        continue
                    }
                    switch self.state {
                    case .awaitingHello:
                        if req.op == "hello" {
                            self.handleHello(req)
                        } else {
                            self.sendEvent(ServerEvent.error(code: "auth", message: "请先发送 hello", id: req.id))
                        }
                    case .active:
                        let events = self.router.handle(req, session: self)
                        events.forEach { self.sendEvent($0) }
                    case .closed:
                        break
                    }
                }
            }
        }
    }

    // MARK: - 出站

    public func send(_ event: ServerEvent) {
        queue.async { [weak self] in self?.sendEvent(event) }
    }

    /// 视频帧：仅发给已订阅且背压未超限的会话（超限丢帧，保实时性）。
    /// T86：`encodedFrame` 由 SessionRegistry 统一编码一次后广播（不再逐会话重复编码）。
    func deliverVideoFrame(_ encodedFrame: Data) {
        queue.async { [weak self] in
            guard let self = self, self.state == .active, self.wantsVideo, !self.isClosed else { return }
            guard self.connection.sendBacklog < self.registry.videoBacklogLimit else { return }
            self.connection.send(encodedFrame)
            self.lastActivity = Date()
        }
    }

    /// 控制帧心跳（注册表周期触发）：事件驱动捕获下静止画面没有视频帧，
    /// 由本心跳刷新 lastActivity 喂 Mac 端空闲看门狗——深睡场景手机 ping 被
    /// 系统推迟时，这条是连接不被误杀的生命线。手机端把未知 op 安全忽略。
    func deliverHeartbeat() {
        queue.async { [weak self] in
            guard let self = self, self.state == .active, !self.isClosed else { return }
            self.lastActivity = Date()
            self.sendEvent(ServerEvent.make("heartbeat"))
        }
    }

    private func sendEvent(_ event: ServerEvent) {
        guard !isClosed, let data = event.encoded() else { return }
        connection.send(data)
    }

    // MARK: - 关闭与看门狗

    func handleClosed(_ reason: String?) {
        queue.async { [weak self] in
            guard let self = self, !self.isClosed else { return }
            self.isClosed = true
            self.state = .closed
            self.setAuthenticated(false)
            self.cancelWatchdog()
            self.registry.remove(self)
            Log.i("连接关闭：\(self.connection.peerAddress) \(reason ?? "")")
        }
    }

    /// 主动关闭（可延迟，让 error 先送达）。
    public func close(afterDelay delay: TimeInterval = 0) {
        queue.async { [weak self] in
            guard let self = self else { return }
            if !self.isClosed {
                self.isClosed = true
                self.state = .closed
                self.setAuthenticated(false)
                self.cancelWatchdog()
                self.registry.remove(self)
            }
            if delay > 0 {
                self.queue.asyncAfter(deadline: .now() + delay, execute: { self.connection.close() })
            } else {
                self.connection.close()
            }
        }
    }

    private func scheduleHelloTimeout() {
        let t = DispatchSource.makeTimerSource(queue: queue)
        t.schedule(deadline: .now() + Self.helloTimeout)
        t.setEventHandler { [weak self] in
            guard let self = self, self.state == .awaitingHello else { return }
            Log.i("鉴权超时：\(self.connection.peerAddress)")
            self.close()
        }
        watchdog = t
        t.resume()
    }

    /// 空闲看门狗：重复定时器周期检查 lastActivity。
    /// 活跃 = 有入站请求，或视频帧在外发（手机只看屏幕不操作时靠视频流续命）。
    private func scheduleIdleWatchdog() {
        let t = DispatchSource.makeTimerSource(queue: queue)
        t.schedule(deadline: .now() + idleTimeout, repeating: idleTimeout)
        t.setEventHandler { [weak self] in
            guard let self = self, self.state == .active else { return }
            guard Date().timeIntervalSince(self.lastActivity) >= self.idleTimeout else { return }
            Log.i("空闲超时断开：\(self.deviceName)")
            self.close()
        }
        watchdog = t
        t.resume()
    }

    private func cancelWatchdog() {
        watchdog?.cancel()
        watchdog = nil
    }
}

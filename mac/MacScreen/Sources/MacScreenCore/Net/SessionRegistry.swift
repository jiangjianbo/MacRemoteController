import Foundation

/// 观看者统计（注册表聚合，驱动捕获门控/降帧/分辨率）。
public struct ViewerStats: Equatable {
    /// 订阅视频的会话数（已鉴权且未关闭）。
    public var subscribers: Int
    /// 至少一个观看者前台活跃（有人真正在看画面）。
    public var anyActive: Bool
    /// 订阅者视口宽度最小值（nil = 无人上报，用 Mac 端设置）。
    public var minWidth: Int?

    public init(subscribers: Int, anyActive: Bool, minWidth: Int?) {
        self.subscribers = subscribers
        self.anyActive = anyActive
        self.minWidth = minWidth
    }
}

/// 会话注册表：集中管理在线会话，负责广播视频帧与事件。
public final class SessionRegistry {
    private let queue = DispatchQueue(label: "macscreen.registry")
    /// T86：会话列表用锁保护快照，广播视频/事件帧时不再每帧 queue.sync；
    /// 观看者/鉴权统计通知仍经受控的串行 queue 去重与排序。
    private let snapshotLock = NSLock()
    private var sessions: [Session] = []
    /// 视频背压上限：会话发送积压超过该值则丢帧。
    public var videoBacklogLimit = 3
    /// 观看者统计变化回调（供捕获控制器门控启停/降帧/缩放）。
    /// 在注册表队列上同步调用，保证顺序；内部只做幂等 refresh，开销小。
    public var onViewersChanged: ((ViewerStats) -> Void)?
    /// 已鉴权会话数变化回调（驱动防休眠，T78）。经 notifyQueue 异步串行调用，避免重入死锁。
    public var onAuthenticatedCountChanged: ((Int) -> Void)?
    private var lastStats: ViewerStats?
    private var lastAuthenticatedCount: Int?
    /// 回调转发队列：注册表队列上只做快照与去重，回调经此串行异步执行。
    /// 若直接在注册表队列上同步调回调，capture.refresh → emitState → broadcastEvent
    /// 会 queue.sync 回注册表队列，构成自死锁（e2e 曾因此整个 agent 卡死）。
    private let notifyQueue = DispatchQueue(label: "macscreen.registry.notify")

    public init() {}

    private func currentSessions() -> [Session] {
        snapshotLock.lock()
        defer { snapshotLock.unlock() }
        return sessions
    }

    public func add(_ session: Session) {
        snapshotLock.lock()
        sessions.append(session)
        snapshotLock.unlock()
        queue.async { [weak self] in
            guard let self = self else { return }
            self.notifyViewersLocked()
            self.notifyAuthenticatedLocked()
        }
    }

    public func remove(_ session: Session) {
        snapshotLock.lock()
        sessions.removeAll { $0 === session }
        snapshotLock.unlock()
        queue.async { [weak self] in
            guard let self = self else { return }
            self.notifyViewersLocked()
            self.notifyAuthenticatedLocked()
        }
    }

    /// 会话完成 hello 鉴权时由 Session 调用（驱动防休眠）。
    public func sessionDidAuthenticate() {
        queue.async { [weak self] in self?.notifyAuthenticatedLocked() }
    }

    /// T87：测试断言批量订阅只请求一次统计通知（调用次数，非去重后的回调次数）。
    private(set) var viewersDidChangeRequests = 0

    /// 订阅状态可能变化（手机发 subscribe / 退后台 / 上报视口）时由 Session 调用。
    func viewersDidChange() {
        snapshotLock.lock()
        viewersDidChangeRequests += 1
        snapshotLock.unlock()
        queue.async { [weak self] in self?.notifyViewersLocked() }
    }

    /// 仅在注册表队列上调用。已鉴权会话数变化时异步回调（去重）。
    private func notifyAuthenticatedLocked() {
        let count = currentSessions().filter { $0.isAuthenticated }.count
        guard count != lastAuthenticatedCount else { return }
        lastAuthenticatedCount = count
        notifyQueue.async { [weak self] in self?.onAuthenticatedCountChanged?(count) }
    }

    /// 当前已鉴权会话数（防休眠状态同步用）。
    public func authenticatedCount() -> Int {
        currentSessions().filter { $0.isAuthenticated }.count
    }

    /// 仅在注册表队列上调用（避免重入死锁）。
    private func notifyViewersLocked() {
        let subs = currentSessions().filter { !$0.isClosed && $0.wantsVideo }
        let stats = ViewerStats(
            subscribers: subs.count,
            anyActive: subs.contains { $0.isViewerActive },
            minWidth: subs.compactMap { $0.viewportWidth }.min())
        guard stats != lastStats else { return }
        lastStats = stats
        notifyQueue.async { [weak self] in self?.onViewersChanged?(stats) }
    }

    public func count() -> Int {
        currentSessions().filter { !$0.isClosed }.count
    }

    /// 广播视频帧（订阅了视频且无积压的会话）。h264=true 发 0x03 帧，否则 JPEG 0x02。
    /// T86：只在这里编码一次协议帧，所有订阅会话共享同一份字节。
    public func broadcastVideo(_ data: Data, h264: Bool) {
        let snapshot = currentSessions()
        guard !snapshot.isEmpty else { return }
        let encoded = (h264 ? ProtocolFrame.h264(data) : ProtocolFrame.jpeg(data)).encoded()
        for session in snapshot {
            session.deliverVideoFrame(encoded)
        }
    }

    // MARK: 控制帧心跳

    private var heartbeatTimer: DispatchSourceTimer?

    /// 启动控制帧心跳：对仍订阅视频的会话每 interval 秒发一次 `heartbeat` 事件
    /// 并刷新其空闲看门狗。事件驱动捕获后静止画面不再产生视频帧，退后台/深睡场景
    /// （手机 ping 被系统推迟）下这是连接保活的唯一续命来源。
    public func startHeartbeat(interval: TimeInterval = 15) {
        guard heartbeatTimer == nil else { return }
        let t = DispatchSource.makeTimerSource(queue: queue)
        t.schedule(deadline: .now() + interval, repeating: interval)
        t.setEventHandler { [weak self] in
            guard let self = self else { return }
            for session in self.currentSessions() where session.wantsVideo && !session.isClosed {
                session.deliverHeartbeat()
            }
        }
        heartbeatTimer = t
        t.resume()
    }

    /// 广播 JSON 事件（如 capture-state）。
    public func broadcastEvent(_ event: ServerEvent) {
        for session in currentSessions() {
            session.send(event)
        }
    }
}

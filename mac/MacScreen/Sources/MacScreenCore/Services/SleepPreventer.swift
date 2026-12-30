import Foundation
import IOKit.pwr_mgt

/// 电源断言后端（IOKit 可注入替换，单测用 Mock）。
public protocol PowerAssertionProvider: AnyObject {
    /// 创建电源断言，成功返回断言 ID。
    func createAssertion(name: String, type: String) -> UInt32?
    func releaseAssertion(_ id: UInt32)
    /// 声明本机用户活动（刷新空闲计时器）。
    func declareUserActivity()
}

/// 真实实现：IOKit IOPMAssertion。
public final class IOKitPowerAssertionProvider: PowerAssertionProvider {
    public init() {}

    public func createAssertion(name: String, type: String) -> UInt32? {
        var id: IOPMAssertionID = 0
        let result = IOPMAssertionCreateWithName(
            type as CFString,
            IOPMAssertionLevel(kIOPMAssertionLevelOn),
            name as CFString,
            &id)
        return result == kIOReturnSuccess ? id : nil
    }

    public func releaseAssertion(_ id: UInt32) {
        IOPMAssertionRelease(id)
    }

    public func declareUserActivity() {
        var id: IOPMAssertionID = 0
        _ = IOPMAssertionDeclareUserActivity(
            "MacScreen remote control" as CFString,
            kIOPMUserActiveLocal,
            &id)
    }
}

/// 防休眠控制器（T78）：已鉴权手机连接期间以及全部断开后 n 分钟（默认 30）
/// 持有电源断言，阻止空闲休眠/显示器休眠（避免空闲锁屏/屏保导致远控失效）；
/// 持有期间周期性声明用户活动刷新空闲计时器。无法阻止用户主动锁屏。
public final class SleepPreventer {
    public static let defaultMinutes = 30
    public static let assertionName = "MacScreen remote control"
    public static let displayAssertionType = kIOPMAssertionTypePreventUserIdleDisplaySleep as String
    public static let systemAssertionType = kIOPMAssertionTypePreventUserIdleSystemSleep as String
    /// 持有断言期间刷新用户活动的间隔（秒）。
    public static let activityInterval: TimeInterval = 30

    private let settings: SettingsStore
    private let provider: PowerAssertionProvider
    private let now: () -> Date
    private let queue = DispatchQueue(label: "macscreen.sleep")
    private let lock = NSLock()

    private var connectedCount = 0
    private var assertionIDs: [UInt32] = []
    private var expiry: Date?
    private var expiryTimer: DispatchSourceTimer?
    private var activityTimer: DispatchSourceTimer?

    public init(settings: SettingsStore,
                provider: PowerAssertionProvider = IOKitPowerAssertionProvider(),
                now: @escaping () -> Date = Date.init) {
        self.settings = settings
        self.provider = provider
        self.now = now
    }

    /// 当前是否持有电源断言（正在防休眠）。
    public var isPreventingSleep: Bool {
        lock.lock(); defer { lock.unlock() }
        return !assertionIDs.isEmpty
    }

    /// 已鉴权会话数变化（由 SessionRegistry 回调推送）。
    public func setConnectedCount(_ count: Int) {
        lock.lock(); defer { lock.unlock() }
        connectedCount = max(0, count)
        evaluateLocked(now())
    }

    /// 设置（开关/断开后分钟数）变化后重新评估。
    public func settingsChanged() {
        lock.lock(); defer { lock.unlock() }
        if !settings.preventSleepEnabled {
            releaseLocked()
            return
        }
        if connectedCount == 0 && !assertionIDs.isEmpty {
            // 重新按新时长从当前时刻计时
            expiry = nil
        }
        evaluateLocked(now())
    }

    /// 供定时器与单测触发到期检查。
    public func evaluateNow() {
        lock.lock(); defer { lock.unlock() }
        evaluateLocked(now())
    }

    /// 进程退出时强制释放（不保留断开后保持时段）。
    public func stop() {
        lock.lock(); defer { lock.unlock() }
        connectedCount = 0
        releaseLocked()
    }

    // MARK: - 状态机（须持锁调用）

    private func evaluateLocked(_ current: Date) {
        guard settings.preventSleepEnabled else {
            releaseLocked()
            return
        }
        if connectedCount > 0 {
            cancelExpiryTimerLocked()
            expiry = nil
            acquireLocked()
            return
        }
        guard !assertionIDs.isEmpty else { return }
        let minutes = max(0, settings.sleepPreventMinutes)
        if minutes == 0 {
            releaseLocked()
            return
        }
        if expiry == nil {
            let deadline = current.addingTimeInterval(TimeInterval(minutes * 60))
            expiry = deadline
            scheduleExpiryLocked(deadline: deadline, current: current)
        } else if let deadline = expiry, current >= deadline {
            releaseLocked()
        }
    }

    private func acquireLocked() {
        guard assertionIDs.isEmpty else { return }
        for type in [Self.displayAssertionType, Self.systemAssertionType] {
            if let id = provider.createAssertion(name: Self.assertionName, type: type) {
                assertionIDs.append(id)
            } else {
                Log.i("电源断言创建失败：\(type)")
            }
        }
        guard !assertionIDs.isEmpty else { return }
        provider.declareUserActivity()
        startActivityTimerLocked()
        Log.i("已开启防休眠（阻止空闲休眠/锁屏），断开后保持 \(settings.sleepPreventMinutes) 分钟")
    }

    private func releaseLocked() {
        cancelExpiryTimerLocked()
        stopActivityTimerLocked()
        expiry = nil
        guard !assertionIDs.isEmpty else { return }
        for id in assertionIDs {
            provider.releaseAssertion(id)
        }
        assertionIDs.removeAll()
        Log.i("已释放防休眠电源断言")
    }

    private func scheduleExpiryLocked(deadline: Date, current: Date) {
        cancelExpiryTimerLocked()
        let delay = max(0.05, deadline.timeIntervalSince(current))
        let timer = DispatchSource.makeTimerSource(queue: queue)
        timer.schedule(deadline: .now() + delay)
        timer.setEventHandler { [weak self] in self?.evaluateNow() }
        expiryTimer = timer
        timer.resume()
    }

    private func cancelExpiryTimerLocked() {
        expiryTimer?.setEventHandler {}
        expiryTimer?.cancel()
        expiryTimer = nil
    }

    private func startActivityTimerLocked() {
        guard activityTimer == nil else { return }
        let timer = DispatchSource.makeTimerSource(queue: queue)
        timer.schedule(deadline: .now() + Self.activityInterval,
                       repeating: Self.activityInterval)
        timer.setEventHandler { [weak self] in
            guard let self = self else { return }
            self.lock.lock()
            let holding = !self.assertionIDs.isEmpty
            self.lock.unlock()
            if holding { self.provider.declareUserActivity() }
        }
        activityTimer = timer
        timer.resume()
    }

    private func stopActivityTimerLocked() {
        activityTimer?.setEventHandler {}
        activityTimer?.cancel()
        activityTimer = nil
    }
}

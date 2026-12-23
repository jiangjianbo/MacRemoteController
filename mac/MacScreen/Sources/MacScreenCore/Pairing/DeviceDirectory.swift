import Foundation

// MARK: - 已配对设备模型（T43：双向记忆）

/// 一台配对过的手机客户端记录。
/// - id：手机端安装级稳定 UUID（hello.deviceId 上报），目录主键
/// - token：该设备专用访问令牌（32 hex）；删除记录 = 撤销令牌，设备须重新扫码
/// - lastToken：上次令牌（直连双要素之一：手机必须同时上报 deviceId 与令牌，
///   两者都与目录记录匹配才可能直连，单纯一个手机 id 无论信任与否都不能直连）
/// - tokenIssuedAt：上次令牌生效时间（重新扫码/直连成功后续期；有效期 8 小时）
/// - trusted：信任标记（参与鉴权：非信任设备的令牌过期后直连被拒，须重新扫码
///   恢复信任；受信任设备的令牌过期不影响直连）
public struct PairedDevice: Codable, Equatable {
    /// 专用令牌有效期（非信任设备的直连窗口）。
    public static let tokenTTL: TimeInterval = 8 * 3600

    public var id: String
    public var name: String
    public var model: String
    public var platform: String
    public var token: String
    public var lastToken: String
    public var tokenIssuedAt: Date
    public var trusted: Bool
    public var firstSeen: Date
    public var lastSeen: Date
    public var lastHost: String

    public init(id: String, name: String, model: String = "", platform: String = "",
                token: String, trusted: Bool = false,
                firstSeen: Date = Date(), lastSeen: Date = Date(), lastHost: String = "",
                lastToken: String? = nil, tokenIssuedAt: Date? = nil) {
        self.id = id
        self.name = name
        self.model = model
        self.platform = platform
        self.token = token
        self.lastToken = lastToken ?? token
        self.tokenIssuedAt = tokenIssuedAt ?? firstSeen
        self.trusted = trusted
        self.firstSeen = firstSeen
        self.lastSeen = lastSeen
        self.lastHost = lastHost
    }

    /// 上次令牌是否已过期（纯函数，now/ttl 可注入便于测试）。
    public func tokenExpired(now: Date = Date(),
                             ttl: TimeInterval = PairedDevice.tokenTTL) -> Bool {
        now.timeIntervalSince(tokenIssuedAt) > ttl
    }

    /// 老版本数据兼容：无 lastToken/tokenIssuedAt 字段时回退
    /// （lastToken=token，令牌生效时间取 firstSeen）。
    private enum CodingKeys: String, CodingKey {
        case id, name, model, platform, token, lastToken, tokenIssuedAt
        case trusted, firstSeen, lastSeen, lastHost
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(String.self, forKey: .id)
        name = try c.decode(String.self, forKey: .name)
        model = try c.decode(String.self, forKey: .model)
        platform = try c.decode(String.self, forKey: .platform)
        token = try c.decode(String.self, forKey: .token)
        trusted = try c.decode(Bool.self, forKey: .trusted)
        firstSeen = try c.decode(Date.self, forKey: .firstSeen)
        lastSeen = try c.decode(Date.self, forKey: .lastSeen)
        lastHost = try c.decode(String.self, forKey: .lastHost)
        lastToken = try c.decodeIfPresent(String.self, forKey: .lastToken) ?? token
        tokenIssuedAt = try c.decodeIfPresent(Date.self, forKey: .tokenIssuedAt) ?? firstSeen
    }
}

/// 已配对设备目录（协议抽象，UserDefaults 实现 + 内存 Mock）。
/// 所有方法线程安全（内部串行队列）；返回值快照不可变。
public protocol DeviceDirectory: AnyObject {
    /// 全部设备（按 lastSeen 降序）。
    func all() -> [PairedDevice]
    /// 按专用令牌查找（hello.deviceToken 直连路径）。
    func device(forToken token: String) -> PairedDevice?
    /// 按 id 查找。
    func device(id: String) -> PairedDevice?
    /// 注册或更新：已存在则刷新 name/model/lastSeen/lastHost（token/trusted/firstSeen 保留），
    /// 不存在则签发新专用令牌。返回该设备（含最终 token）。
    @discardableResult
    func registerOrUpdate(id: String, name: String, model: String,
                          platform: String, host: String) -> PairedDevice
    /// 删除（撤销专用令牌，设备须重新扫码配对）。
    @discardableResult
    func remove(id: String) -> Bool
    /// 设置信任标记。
    func setTrusted(id: String, trusted: Bool)
    /// 刷新上次令牌生效时间（重新扫码配对/直连成功后续期；at 供测试拨时间）。
    /// 返回刷新后的设备快照，id 不存在返回 nil。
    @discardableResult
    func renewToken(id: String, at: Date) -> PairedDevice?
}

// MARK: - UserDefaults 实现（系统内置持久化）

public final class UserDefaultsDeviceDirectory: DeviceDirectory {
    private let defaults: UserDefaults
    private let key: String
    private let queue = DispatchQueue(label: "macscreen.devices")

    public init(defaults: UserDefaults = .standard, key: String = "macscreen.pairedDevices") {
        self.defaults = defaults
        self.key = key
    }

    private func loadLocked() -> [PairedDevice] {
        guard let data = defaults.data(forKey: key) else { return [] }
        return (try? JSONDecoder().decode([PairedDevice].self, from: data)) ?? []
    }

    private func saveLocked(_ devices: [PairedDevice]) {
        if let data = try? JSONEncoder().encode(devices) {
            defaults.set(data, forKey: key)
        }
    }

    public func all() -> [PairedDevice] {
        queue.sync {
            loadLocked().sorted { $0.lastSeen > $1.lastSeen }
        }
    }

    public func device(forToken token: String) -> PairedDevice? {
        queue.sync { loadLocked().first { $0.token == token } }
    }

    public func device(id: String) -> PairedDevice? {
        queue.sync { loadLocked().first { $0.id == id } }
    }

    @discardableResult
    public func registerOrUpdate(id: String, name: String, model: String,
                                 platform: String, host: String) -> PairedDevice {
        queue.sync {
            var devices = loadLocked()
            let now = Date()
            if let idx = devices.firstIndex(where: { $0.id == id }) {
                devices[idx].name = name.isEmpty ? devices[idx].name : name
                devices[idx].model = model.isEmpty ? devices[idx].model : model
                devices[idx].platform = platform.isEmpty ? devices[idx].platform : platform
                devices[idx].lastSeen = now
                devices[idx].lastHost = host
                let d = devices[idx]
                saveLocked(devices)
                return d
            }
            let d = PairedDevice(id: id, name: name, model: model, platform: platform,
                                 token: TokenGenerator.newToken(),
                                 firstSeen: now, lastSeen: now, lastHost: host)
            devices.append(d)
            saveLocked(devices)
            return d
        }
    }

    @discardableResult
    public func remove(id: String) -> Bool {
        queue.sync {
            var devices = loadLocked()
            guard let idx = devices.firstIndex(where: { $0.id == id }) else { return false }
            devices.remove(at: idx)
            saveLocked(devices)
            return true
        }
    }

    public func setTrusted(id: String, trusted: Bool) {
        queue.sync {
            var devices = loadLocked()
            guard let idx = devices.firstIndex(where: { $0.id == id }) else { return }
            devices[idx].trusted = trusted
            saveLocked(devices)
        }
    }

    @discardableResult
    public func renewToken(id: String, at: Date) -> PairedDevice? {
        queue.sync {
            var devices = loadLocked()
            guard let idx = devices.firstIndex(where: { $0.id == id }) else { return nil }
            devices[idx].lastToken = devices[idx].token
            devices[idx].tokenIssuedAt = at
            let d = devices[idx]
            saveLocked(devices)
            return d
        }
    }
}

// MARK: - 内存实现（测试）

public final class InMemoryDeviceDirectory: DeviceDirectory {
    private let queue = DispatchQueue(label: "macscreen.devices.mock")
    private var devices: [PairedDevice] = []

    public init() {}

    public func all() -> [PairedDevice] {
        queue.sync { devices.sorted { $0.lastSeen > $1.lastSeen } }
    }

    public func device(forToken token: String) -> PairedDevice? {
        queue.sync { devices.first { $0.token == token } }
    }

    public func device(id: String) -> PairedDevice? {
        queue.sync { devices.first { $0.id == id } }
    }

    @discardableResult
    public func registerOrUpdate(id: String, name: String, model: String,
                                 platform: String, host: String) -> PairedDevice {
        queue.sync {
            let now = Date()
            if let idx = devices.firstIndex(where: { $0.id == id }) {
                devices[idx].name = name.isEmpty ? devices[idx].name : name
                devices[idx].model = model.isEmpty ? devices[idx].model : model
                devices[idx].platform = platform.isEmpty ? devices[idx].platform : platform
                devices[idx].lastSeen = now
                devices[idx].lastHost = host
                return devices[idx]
            }
            let d = PairedDevice(id: id, name: name, model: model, platform: platform,
                                 token: TokenGenerator.newToken(),
                                 firstSeen: now, lastSeen: now, lastHost: host)
            devices.append(d)
            return d
        }
    }

    @discardableResult
    public func remove(id: String) -> Bool {
        queue.sync {
            guard let idx = devices.firstIndex(where: { $0.id == id }) else { return false }
            devices.remove(at: idx)
            return true
        }
    }

    public func setTrusted(id: String, trusted: Bool) {
        queue.sync {
            guard let idx = devices.firstIndex(where: { $0.id == id }) else { return }
            devices[idx].trusted = trusted
        }
    }

    @discardableResult
    public func renewToken(id: String, at: Date) -> PairedDevice? {
        queue.sync {
            guard let idx = devices.firstIndex(where: { $0.id == id }) else { return nil }
            devices[idx].lastToken = devices[idx].token
            devices[idx].tokenIssuedAt = at
            return devices[idx]
        }
    }
}

// MARK: - 本机型号（hello-ack 带给手机显示）

public enum MacModelReader {
    /// sysctl hw.model（如 "MacBookPro16,1"）；失败返回空串。
    public static func model() -> String {
        var size = 0
        sysctlbyname("hw.model", nil, &size, nil, 0)
        guard size > 0 else { return "" }
        var buf = [CChar](repeating: 0, count: size)
        sysctlbyname("hw.model", &buf, &size, nil, 0)
        return String(cString: buf)
    }
}

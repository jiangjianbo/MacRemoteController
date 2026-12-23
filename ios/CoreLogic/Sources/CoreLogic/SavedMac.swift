import Foundation

/// 已连接电脑记录（T43 手机端设备记忆）。纯 Foundation，与 Android SavedMac / Mac 端
/// PairedDevice 语义对齐；存储由 SavedMacStore 完成（UserDefaults 注入，可测）。
public struct SavedMac: Equatable {
    public let host: String
    public let port: Int
    public let name: String
    public let deviceToken: String
    public var macModel: String
    public var lastSeenMs: Double   // epoch 毫秒

    public init(host: String, port: Int, name: String,
                deviceToken: String, macModel: String = "", lastSeenMs: Double = 0) {
        self.host = host
        self.port = port
        self.name = name
        self.deviceToken = deviceToken
        self.macModel = macModel
        self.lastSeenMs = lastSeenMs
    }

    /// 与 Android/Mac 端一致的字段名（JSON 数组编解码）。
    func dictionary() -> [String: Any] {
        ["host": host, "port": port, "name": name,
         "deviceToken": deviceToken, "macModel": macModel, "lastSeenMs": lastSeenMs]
    }

    static func from(_ dict: [String: Any]) -> SavedMac? {
        guard let host = dict["host"] as? String, !host.isEmpty,
              let port = dict["port"] as? Int,
              let deviceToken = dict["deviceToken"] as? String else { return nil }
        return SavedMac(host: host, port: port,
                        name: dict["name"] as? String ?? "",
                        deviceToken: deviceToken,
                        macModel: dict["macModel"] as? String ?? "",
                        lastSeenMs: dict["lastSeenMs"] as? Double ?? 0)
    }

    /// 列表 → JSON Data（按 lastSeenMs 降序）。失败（理论上不会）返回 nil。
    public static func listToData(_ items: [SavedMac]) -> Data? {
        let sorted = items.sorted { $0.lastSeenMs > $1.lastSeenMs }
        let arr = sorted.map { $0.dictionary() }
        return try? JSONSerialization.data(withJSONObject: arr)
    }

    /// JSON Data → 列表（坏元素跳过；非法 Data 返回空表）。
    public static func listFromData(_ data: Data?) -> [SavedMac] {
        guard let data = data,
              let arr = (try? JSONSerialization.jsonObject(with: data)) as? [[String: Any]]
        else { return [] }
        return arr.compactMap { from($0) }
    }
}

/// 已连电脑列表存储（UserDefaults 持久化；注入 UserDefaults 便于单测）。
public final class SavedMacStore {
    private let d: UserDefaults
    private let key: String

    public init(defaults: UserDefaults, key: String = "savedMacs") {
        self.d = defaults
        self.key = key
    }

    public func all() -> [SavedMac] {
        SavedMac.listFromData(d.data(forKey: key))
    }

    /// 保存/更新：按 host+port 去重（不存在则新增，存在则替换）。
    public func save(_ record: SavedMac) {
        let rest = all().filter { $0.host != record.host || $0.port != record.port }
        persist(rest + [record])
    }

    /// 删除记录（撤销专用令牌 = 设备须重新扫码）。
    public func remove(host: String, port: Int) {
        persist(all().filter { $0.host != host || $0.port != port })
    }

    private func persist(_ items: [SavedMac]) {
        if let data = SavedMac.listToData(items) {
            d.set(data, forKey: key)
        }
    }
}

import Foundation

/// 手机日志落盘（T55 调试）：接收手机端 `upload-log` 上报的批量文本并按设备落盘。
/// 协议注入（可 Mock），路由层只面向本协议。
public protocol PhoneLogStore: AnyObject {
    /// 追加一批日志；实现方负责时间戳/设备前缀、目录创建与轮转。
    func append(deviceName: String, deviceId: String?, text: String)
}

/// 内存实现：单元测试断言路由行为用。
public final class InMemoryPhoneLogStore: PhoneLogStore {
    public struct Entry {
        public let deviceName: String
        public let deviceId: String?
        public let text: String
    }
    public private(set) var entries: [Entry] = []
    public init() {}
    public func append(deviceName: String, deviceId: String?, text: String) {
        entries.append(Entry(deviceName: deviceName, deviceId: deviceId, text: text))
    }
}

/// 文件实现：`<dir>/<清洗后设备名>-<deviceId 前 8 位>.log` 追加写入；
/// 追加后预计超过 maxBytes 时把现文件轮转为 `.log.old`（覆盖旧轮转件）。
public final class FilePhoneLogStore: PhoneLogStore {
    public let directory: URL
    public let maxBytes: Int
    private let now: () -> Date
    private let formatter: DateFormatter
    private let queue = DispatchQueue(label: "macscreen.phone-log-store")

    public init(directory: URL, maxBytes: Int = 1_048_576, now: @escaping () -> Date = Date.init) {
        self.directory = directory
        self.maxBytes = maxBytes
        self.now = now
        formatter = DateFormatter()
        formatter.dateFormat = "yyyy-MM-dd HH:mm:ss"
    }

    /// 落盘文件名：设备名清洗（保留字母数字/中日韩，其余转下划线），同名不同机用 deviceId 前 8 位区分。
    static func fileName(deviceName: String, deviceId: String?) -> String {
        let allowed = CharacterSet.alphanumerics.union(CharacterSet(charactersIn: "-_ "))
        var base = deviceName
            .components(separatedBy: allowed.inverted)
            .joined(separator: "_")
            .trimmingCharacters(in: CharacterSet(charactersIn: "_ "))
            .replacingOccurrences(of: " ", with: "_")
        if base.isEmpty { base = "phone" }
        base = String(base.prefix(40))
        if let did = deviceId?.nonEmpty {
            base += "-" + String(did.prefix(8))
        }
        return base + ".log"
    }

    /// 一批日志的首行加时间戳与设备标，其余行原样续排；\r\n 归一为 \n。
    static func stampedLine(deviceName: String, at date: Date, text: String,
                            formatter: DateFormatter) -> String {
        let body = text
            .replacingOccurrences(of: "\r\n", with: "\n")
            .replacingOccurrences(of: "\r", with: "\n")
            .trimmingCharacters(in: .whitespacesAndNewlines)
        return "[\(formatter.string(from: date))][\(deviceName)] \(body)"
    }

    public func append(deviceName: String, deviceId: String?, text: String) {
        queue.sync {
            try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            let file = directory.appendingPathComponent(
                Self.fileName(deviceName: deviceName, deviceId: deviceId))
            let line = Self.stampedLine(deviceName: deviceName, at: now(), text: text,
                                        formatter: formatter) + "\n"
            guard let data = line.data(using: .utf8) else { return }
            // 轮转：现文件加本批超过上限 → 挪为 .old（覆盖旧轮转件）再写新文件
            if let attrs = try? FileManager.default.attributesOfItem(atPath: file.path),
               let size = attrs[.size] as? Int, size + data.count > maxBytes {
                let old = file.deletingPathExtension().appendingPathExtension("log.old")
                try? FileManager.default.removeItem(at: old)
                try? FileManager.default.moveItem(at: file, to: old)
            }
            if FileManager.default.fileExists(atPath: file.path),
               let fh = FileHandle(forWritingAtPath: file.path) {
                defer { try? fh.close() }
                fh.seekToEndOfFile()
                fh.write(data)
            } else {
                try? data.write(to: file, options: .atomic)
            }
        }
    }
}

private extension String {
    var nonEmpty: String? { isEmpty ? nil : self }
}

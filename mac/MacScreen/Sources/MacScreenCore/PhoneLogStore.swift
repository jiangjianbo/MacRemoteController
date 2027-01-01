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
/// T87：复用目录创建结果与按设备打开的文件句柄/已写字节数，不再每批检查路径、
/// 打开/关闭文件；仍按批同步写入，调用返回后内容立即可见。轮转前关闭旧句柄。
public final class FilePhoneLogStore: PhoneLogStore {
    public let directory: URL
    public let maxBytes: Int
    private let now: () -> Date
    private let formatter: DateFormatter
    private let queue = DispatchQueue(label: "macscreen.phone-log-store")
    private var directoryReady = false
    private var handles: [String: FileHandle] = [:]
    private var writtenBytes: [String: Int] = [:]

    public init(directory: URL, maxBytes: Int = 1_048_576, now: @escaping () -> Date = Date.init) {
        self.directory = directory
        self.maxBytes = maxBytes
        self.now = now
        formatter = DateFormatter()
        formatter.dateFormat = "yyyy-MM-dd HH:mm:ss"
    }

    deinit {
        for handle in handles.values { try? handle.close() }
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

    private func closeHandle(_ name: String) {
        if let h = handles.removeValue(forKey: name) {
            try? h.close()
        }
        writtenBytes.removeValue(forKey: name)
    }

    private func currentSize(name: String, path: String) -> Int {
        if let known = writtenBytes[name] { return known }
        if let attrs = try? FileManager.default.attributesOfItem(atPath: path),
           let size = attrs[.size] as? Int {
            return size
        }
        return 0
    }

    private func openHandle(name: String, path: String) -> FileHandle? {
        if let h = handles[name] { return h }
        if !FileManager.default.fileExists(atPath: path) {
            FileManager.default.createFile(atPath: path, contents: nil)
        }
        guard let h = FileHandle(forWritingAtPath: path) else { return nil }
        h.seekToEndOfFile()
        handles[name] = h
        return h
    }

    public func append(deviceName: String, deviceId: String?, text: String) {
        queue.sync {
            if !directoryReady {
                try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
                directoryReady = FileManager.default.fileExists(atPath: directory.path)
            }
            let name = Self.fileName(deviceName: deviceName, deviceId: deviceId)
            let file = directory.appendingPathComponent(name)
            let line = Self.stampedLine(deviceName: deviceName, at: now(), text: text,
                                        formatter: formatter) + "\n"
            guard let data = line.data(using: .utf8) else { return }
            // 轮转：现文件加本批超过上限 → 关旧句柄、挪为 .old（覆盖旧轮转件）再写新文件
            var size = currentSize(name: name, path: file.path)
            if size + data.count > maxBytes && FileManager.default.fileExists(atPath: file.path) {
                closeHandle(name)
                let old = file.deletingPathExtension().appendingPathExtension("log.old")
                try? FileManager.default.removeItem(at: old)
                try? FileManager.default.moveItem(at: file, to: old)
                size = 0
            }
            if let fh = openHandle(name: name, path: file.path) {
                fh.write(data)
                writtenBytes[name] = size + data.count
            } else {
                try? data.write(to: file, options: .atomic)
                writtenBytes[name] = data.count
            }
        }
    }
}

private extension String {
    var nonEmpty: String? { isEmpty ? nil : self }
}

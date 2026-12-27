import Foundation

/// 扫码配对 URI 解析：`macscreen://connect?host=<ip>&port=<port>&token=<hex32>&name=<服务器名>`。
/// 与 Mac 端 ConnectionInfo.qrContent / Android PairingUri 兼容（RFC3986 百分号转义）。
public enum PairingUri {
    public static let prefix = "macscreen://connect?"

    public struct Info: Equatable {
        public let host: String
        public let port: Int
        public let token: String
        public let name: String
        /// T44 握手加密密钥（64 hex，QR 带外下发）。
        public let pairKey: String

        public init(host: String, port: Int, token: String, name: String,
                    pairKey: String = "") {
            self.host = host; self.port = port; self.token = token
            self.name = name; self.pairKey = pairKey
        }
    }

    public static func parse(_ content: String) -> Info? {
        guard content.hasPrefix(prefix) else { return nil }
        let query = String(content.dropFirst(prefix.count))
        var fields: [String: String] = [:]
        for pair in query.split(separator: "&") {
            let kv = pair.split(separator: "=", maxSplits: 1, omittingEmptySubsequences: false)
            guard kv.count == 2 else { continue }
            fields[String(kv[0])] = percentDecode(String(kv[1]))
        }
        guard let host = fields["host"], !host.isEmpty,
              let portStr = fields["port"], let port = Int(portStr), port > 0,
              let token = fields["token"], !token.isEmpty else { return nil }
        return Info(host: host, port: port, token: token,
                    name: fields["name"] ?? "Mac", pairKey: fields["k"] ?? "")
    }

    /// 百分号解码；`+` 按表单语义解为空格（与 Android URLDecoder 一致）。
    static func percentDecode(_ s: String) -> String {
        var bytes: [UInt8] = []
        let chars = Array(s.utf8)
        var i = 0
        while i < chars.count {
            let c = chars[i]
            if c == UInt8(ascii: "+") {
                bytes.append(UInt8(ascii: " "))
                i += 1
            } else if c == UInt8(ascii: "%"), i + 2 < chars.count,
                      let hi = hexDigit(chars[i + 1]), let lo = hexDigit(chars[i + 2]) {
                bytes.append(hi << 4 | lo)
                i += 3
            } else {
                bytes.append(c)
                i += 1
            }
        }
        return String(decoding: bytes, as: UTF8.self)
    }

    static func hexDigit(_ b: UInt8) -> UInt8? {
        switch b {
        case UInt8(ascii: "0")...UInt8(ascii: "9"): return b - UInt8(ascii: "0")
        case UInt8(ascii: "a")...UInt8(ascii: "f"): return b - UInt8(ascii: "a") + 10
        case UInt8(ascii: "A")...UInt8(ascii: "F"): return b - UInt8(ascii: "A") + 10
        default: return nil
        }
    }
}

/// 手机 → Mac 请求构造（与 Android Requests / Mac 端 Request.parse 字段逐一对齐，不带 id）。
public enum Requests {
    /// hello 握手（T43 设备记忆）：token 为扫码配对的全局令牌（首次配对）；
    /// deviceId 为安装级 UUID，deviceToken 为配对签发的专用令牌（免扫码直连），
    /// model 为手机型号，osVersion 为系统版本（如 "iOS 17.4"，T51 握手上报，Mac 列表展示）。
    public static func hello(token: String? = nil, deviceName: String,
                             deviceId: String? = nil, deviceToken: String? = nil,
                             model: String? = nil, osVersion: String? = nil) -> [String: Any] {
        var dict: [String: Any] = ["op": "hello", "deviceName": deviceName]
        if let t = token, !t.isEmpty { dict["token"] = t }
        if let d = deviceId, !d.isEmpty { dict["deviceId"] = d }
        if let dt = deviceToken, !dt.isEmpty { dict["deviceToken"] = dt }
        if let m = model, !m.isEmpty { dict["model"] = m }
        if let os = osVersion, !os.isEmpty { dict["osVersion"] = os }
        return dict
    }

    public static func ping() -> [String: Any] { ["op": "ping"] }

    public static func getStatus() -> [String: Any] { ["op": "get-status"] }

    /// 订阅视频帧。active=false = 退后台保订阅降帧（回前台免重连）；
    /// viewportW = 手机视口宽度 px，Mac 按 min(设置 maxWidth, 视口) 缩放。
    public static func subscribe(video: Bool, active: Bool = true,
                                 viewportW: Int? = nil) -> [String: Any] {
        var dict: [String: Any] = ["op": "subscribe", "video": video]
        if !active { dict["active"] = false }
        if let w = viewportW, w > 0 { dict["viewportW"] = w }
        return dict
    }

    public static func setCapture(enabled: Bool? = nil, fps: Int? = nil,
                                  quality: Double? = nil, maxWidth: Int? = nil) -> [String: Any] {
        var dict: [String: Any] = ["op": "set-capture"]
        if let enabled = enabled { dict["enabled"] = enabled }
        if let fps = fps { dict["fps"] = fps }
        if let quality = quality { dict["quality"] = quality }
        if let maxWidth = maxWidth { dict["maxWidth"] = maxWidth }
        return dict
    }

    public static func listWindows() -> [String: Any] { ["op": "list-windows"] }

    public static func activateWindow(_ windowId: Int) -> [String: Any] {
        ["op": "activate-window", "windowId": windowId]
    }

    public static func mouse(action: String, nx: Double, ny: Double) -> [String: Any] {
        ["op": "mouse", "action": action, "x": nx, "y": ny]
    }

    public static func scroll(dx: Double, dy: Double) -> [String: Any] {
        ["op": "scroll", "dx": dx, "dy": dy]
    }

    public static func typeText(_ text: String, submit: Bool = false) -> [String: Any] {
        var dict: [String: Any] = ["op": "type-text", "text": text]
        if submit { dict["submit"] = true }
        return dict
    }

    public static func pressKey(_ key: String, modifiers: [String] = []) -> [String: Any] {
        var dict: [String: Any] = ["op": "press-key", "key": key]
        if !modifiers.isEmpty { dict["modifiers"] = modifiers }
        return dict
    }
}

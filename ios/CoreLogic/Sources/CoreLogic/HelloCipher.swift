import Foundation
import CryptoKit
import Security

// MARK: - T44 握手加密（hello / hello-ack 信封）

/// 配对密钥随二维码下发（QR 为带外信道，密钥不走网络）：
/// macscreen://connect?host=..&port=..&token=..&name=..&k=<64 hex>
/// hello 一律信封（强加密，无明文回退——尚未发布无兼容包袱）；Mac 端 awaitingHello
/// 只收信封，解密失败按鉴权失败处理（明文 error + 断开）；hello-ack（含专用令牌）
/// 同样封信封；握手后的控制消息不含敏感字段，保持明文 JSON。
public enum HelloCipher {
    /// 信封协议版本。
    static let envelopeVersion = "v1"

    /// 生成 32 字节配对密钥（64 hex；与配对令牌同生命周期，随 QR 下发）。
    public static func randomPairKey() -> String {
        var bytes = [UInt8](repeating: 0, count: 32)
        let status = SecRandomCopyBytes(kSecRandomDefault, bytes.count, &bytes)
        if status != errSecSuccess {
            for i in 0..<bytes.count { bytes[i] = UInt8(arc4random_uniform(256)) }
        }
        return bytes.map { String(format: "%02x", $0) }.joined()
    }

    /// 64 hex → 32 字节；非法输入返回 nil。
    public static func keyData(_ hex: String) -> Data? {
        let chars = Array(hex.lowercased())
        guard chars.count == 64 else { return nil }
        var bytes = [UInt8](repeating: 0, count: 32)
        for i in 0..<32 {
            guard let hi = hexDigit(chars[i * 2]), let lo = hexDigit(chars[i * 2 + 1]) else {
                return nil
            }
            bytes[i] = (hi << 4) | lo
        }
        return Data(bytes)
    }

    static func hexDigit(_ c: Character) -> UInt8? {
        switch c {
        case "0"..."9": return c.asciiValue! - UInt8(ascii: "0")
        case "a"..."f": return c.asciiValue! - UInt8(ascii: "a") + 10
        default: return nil
        }
    }

    /// 确定性加密（直接加密给定 JSON 字符串；三端互操作测试向量基准——
    /// dict 序列化的 key 顺序三端不同，跨端比对必须以同一字符串为输入）。
    public static func sealJSONString(_ json: String, pairKey: String,
                                      nonceHex: String) -> [String: Any]? {
        let chars = Array(nonceHex.lowercased())
        guard chars.count == 24 else { return nil }
        var nonce = [UInt8](repeating: 0, count: 12)
        for i in 0..<12 {
            guard let hi = hexDigit(chars[i * 2]), let lo = hexDigit(chars[i * 2 + 1]) else {
                return nil
            }
            nonce[i] = (hi << 4) | lo
        }
        guard let key = keyData(pairKey),
              let box = try? AES.GCM.seal(Data(json.utf8), using: SymmetricKey(data: key),
                                          nonce: AES.GCM.Nonce(data: Data(nonce))) else { return nil }
        var envelope: [String: Any] = [
            "enc": envelopeVersion,
            "data": box.combined!.base64EncodedString(),
        ]
        envelope["op"] = "hello"
        return envelope
    }

    /// 确定性加密（指定 24 hex nonce；仅供跨实现互操作测试向量，生产路径用 seal）。
    public static func sealWithNonce(_ payload: [String: Any], pairKey: String,
                                     nonceHex: String) -> [String: Any]? {
        guard let key = keyData(pairKey),
              JSONSerialization.isValidJSONObject(payload),
              let json = try? JSONSerialization.data(withJSONObject: payload) else { return nil }
        let chars = Array(nonceHex.lowercased())
        guard chars.count == 24 else { return nil }
        var nonce = [UInt8](repeating: 0, count: 12)
        for i in 0..<12 {
            guard let hi = hexDigit(chars[i * 2]), let lo = hexDigit(chars[i * 2 + 1]) else {
                return nil
            }
            nonce[i] = (hi << 4) | lo
        }
        guard let box = try? AES.GCM.seal(json, using: SymmetricKey(data: key),
                                          nonce: AES.GCM.Nonce(data: Data(nonce))) else { return nil }
        var envelope: [String: Any] = [
            "enc": envelopeVersion,
            "data": box.combined!.base64EncodedString(),
        ]
        envelope["op"] = (payload["op"] as? String) ?? "hello"
        return envelope
    }

    /// 是否为加密信封。
    public static func isEnvelope(_ dict: [String: Any]) -> Bool {
        dict["enc"] as? String == envelopeVersion && dict["data"] is String
    }

    /// 加密：内层 payload → 信封（外层保留 op，便于路由与日志）。
    public static func seal(_ payload: [String: Any], pairKey: String) -> [String: Any]? {
        guard let key = keyData(pairKey),
              JSONSerialization.isValidJSONObject(payload),
              let json = try? JSONSerialization.data(withJSONObject: payload) else { return nil }
        guard let combined = try? AES.GCM.seal(json, using: SymmetricKey(data: key)).combined else {
            return nil
        }
        var envelope: [String: Any] = [
            "enc": envelopeVersion,
            "data": combined.base64EncodedString(),
        ]
        envelope["op"] = (payload["op"] as? String) ?? "hello"
        return envelope
    }

    /// 解密：信封 → 内层 payload。版本/格式/密钥/标签任一不符返回 nil（调用方按鉴权失败处理）。
    public static func open(_ envelope: [String: Any], pairKey: String) -> [String: Any]? {
        guard envelope["enc"] as? String == envelopeVersion,
              let b64 = envelope["data"] as? String,
              let combined = Data(base64Encoded: b64),
              let key = keyData(pairKey) else { return nil }
        guard let box = try? AES.GCM.SealedBox(combined: combined),
              let json = try? AES.GCM.open(box, using: SymmetricKey(data: key)),
              let obj = try? JSONSerialization.jsonObject(with: json),
              let dict = obj as? [String: Any] else { return nil }
        return dict
    }
}

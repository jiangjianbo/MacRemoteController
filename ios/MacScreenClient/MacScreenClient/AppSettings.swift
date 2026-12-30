import Foundation
import UIKit

/// 用户设置（UserDefaults），字段与 Android AppSettings 对齐。
/// e2e/自动化可用 simctl launch 传 `-autoConnectHost ...` 注入（UserDefaults 参数注册机制）。
final class AppSettings: ObservableObject {
    static let shared = AppSettings()
    private let d = UserDefaults.standard

    @Published var host: String { didSet { d.set(host, forKey: "host") } }
    @Published var port: Int { didSet { d.set(port, forKey: "port") } }
    @Published var token: String { didSet { d.set(token, forKey: "token") } }
    /// 握手加密密钥（T44：QR 带外下发；无密钥无法连接）
    @Published var pairKey: String { didSet { d.set(pairKey, forKey: "pairKey") } }
    @Published var deviceName: String { didSet { d.set(deviceName, forKey: "deviceName") } }
    /// "local" | "cloud"
    @Published var voiceEngine: String { didSet { d.set(voiceEngine, forKey: "voiceEngine") } }
    @Published var cloudUrl: String { didSet { d.set(cloudUrl, forKey: "cloudUrl") } }
    @Published var cloudKey: String { didSet { d.set(cloudKey, forKey: "cloudKey") } }
    @Published var cloudModel: String { didSet { d.set(cloudModel, forKey: "cloudModel") } }
    /// "openai" | "raw"
    @Published var cloudStyle: String { didSet { d.set(cloudStyle, forKey: "cloudStyle") } }
    /// 发送文本后是否自动回车
    @Published var voiceSubmit: Bool { didSet { d.set(voiceSubmit, forKey: "voiceSubmit") } }

    private init() {
        host = d.string(forKey: "host") ?? ""
        // T79：旧版本默认端口 9700 一次性迁移到新默认 6607（用户显式改过的其它端口保留）。
        if !d.bool(forKey: "portMigrated6607") {
            if let savedPort = d.object(forKey: "port") as? Int, savedPort == 9700 {
                d.set(6607, forKey: "port")
            }
            d.set(true, forKey: "portMigrated6607")
        }
        port = d.object(forKey: "port") as? Int ?? 6607
        token = d.string(forKey: "token") ?? ""
        pairKey = d.string(forKey: "pairKey") ?? ""
        deviceName = d.string(forKey: "deviceName") ?? UIDeviceNameProvider.name
        voiceEngine = d.string(forKey: "voiceEngine") ?? "local"
        cloudUrl = d.string(forKey: "cloudUrl") ?? ""
        cloudKey = d.string(forKey: "cloudKey") ?? ""
        cloudModel = d.string(forKey: "cloudModel") ?? "whisper-1"
        cloudStyle = d.string(forKey: "cloudStyle") ?? "openai"
        voiceSubmit = d.bool(forKey: "voiceSubmit")
    }

    /// 与 Android cloudTranscriberConfig 一致：固定 language=zh、responseField=text。
    var cloudConfig: CloudTranscriberConfig {
        CloudTranscriberConfig(url: cloudUrl, apiKey: cloudKey, model: cloudModel,
                               style: cloudStyle, language: "zh", responseField: "text")
    }
}

enum UIDeviceNameProvider {
    static let name: String = {
        // iPhone 设备名（设置>通用>关于本机>名称）；模拟器上为 "iPhone 13" 等
        UIDevice.current.name
    }()
}

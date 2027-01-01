import Foundation
import CoreGraphics

/// 启动配置（命令行解析，纯逻辑可测）。
public struct LaunchConfig {
    public var daemon = false
    public var portOverride: UInt16? = nil
    public var mockCapture = false
    public var mockInput = false
    public var mockFallbackIfDenied = true
    public var noBonjour = false
    public var noFileShare = false
    public var infoFile: String? = nil
    public var logFile: String? = nil

    public init() {}

    /// T83：未指定 --log-file 时的默认日志路径（Finder 双击/launchd 也持久落盘，
    /// 菜单栏「打开日志目录」与手机日志目录均据此定位）。
    public static func defaultLogPath(homeDirectory: String = FileManager.default.homeDirectoryForCurrentUser.path) -> String {
        (homeDirectory as NSString).appendingPathComponent("Library/Logs/LAN-Mac-Controller/agent.log")
    }

    /// 解析命令行参数。支持：--daemon --port N --mock-capture --mock-input
    /// --no-mock-fallback --no-bonjour --no-fileshare --info-file PATH --log-file PATH --help
    public static func parse(_ args: [String]) -> LaunchConfig {
        var config = LaunchConfig()
        var iterator = args.makeIterator()
        while let arg = iterator.next() {
            switch arg {
            case "--daemon": config.daemon = true
            case "--mock-capture": config.mockCapture = true
            case "--mock-input": config.mockInput = true
            case "--no-mock-fallback": config.mockFallbackIfDenied = false
            case "--no-bonjour": config.noBonjour = true
            case "--no-fileshare": config.noFileShare = true
            case "--port":
                if let value = iterator.next(), let port = UInt16(value) { config.portOverride = port }
            case "--info-file":
                config.infoFile = iterator.next()
            case "--log-file":
                config.logFile = iterator.next()
            case "--help", "-h":
                print("""
                MacScreenAgent 用法:
                  --daemon            后台模式（无 UI，配合 launchd/脚本）
                  --port N            覆盖监听端口
                  --mock-capture      使用 Mock 视频源（测试/无权限）
                  --mock-input        使用 Mock 输入注入（记录动作并在应答中回带 echo）
                  --no-mock-fallback  无权限时不降级 Mock
                  --no-bonjour        不广播 Bonjour
                  --no-fileshare      关闭手机扫码下载（HTTP 文件分享）服务
                  --info-file PATH    启动后写连接信息 JSON
                  --log-file PATH     日志文件
                """)
                exit(0)
            default:
                break
            }
        }
        return config
    }
}

/// 运行时装配与生命周期。
public final class AgentRuntime {
    public let config: LaunchConfig
    public let settings: SettingsStore
    public let tokenStore: TokenStore
    public let registry: SessionRegistry
    public let lanGuard: LANGuard
    public let windowService: WindowService
    public let injector: InputInjector
    public let capture: CaptureController
    public let router: CommandRouter
    public let server: AgentServer
    /// 手机扫码下载服务（HTTP，端口 = 主端口 + 1）；--no-fileshare 时为 nil。
    /// 在 start() 中按实际绑定端口创建（debug 端口浮动后保持一致）。
    public private(set) var fileShare: FileShareServer?
    public let loginItem: LoginItemManager
    /// 已配对设备目录（T43 设备记忆：列表/删除/信任）。
    public let devices: DeviceDirectory
    /// 构建形态（T79/T80）：debug 浮动端口 + 本地更新源；release 固定端口 + GitHub 更新源。
    public let flavor: BuildFlavor
    /// 防休眠控制器（T78）：连接期间与断开后 n 分钟持有电源断言。
    public let sleepPreventer: SleepPreventer
    /// release 更新源（GitHub 最新 Release，带缓存）；debug 为 nil（走本地文件分享）。
    public let githubUpdateSource: GitHubUpdateSource?

    public init(config: LaunchConfig = LaunchConfig(),
                settings: SettingsStore = UserDefaultsSettingsStore(),
                tokenStore: TokenStore = UserDefaultsTokenStore(),
                flavor: BuildFlavor = .current,
                powerProvider: PowerAssertionProvider = IOKitPowerAssertionProvider(),
                updateFetcher: UpdateDataFetching = URLSessionUpdateFetcher()) {
        self.config = config
        self.settings = settings
        self.tokenStore = tokenStore
        self.flavor = flavor
        if let port = config.portOverride { settings.port = port }

        self.registry = SessionRegistry()
        self.lanGuard = LANGuard()
        self.windowService = CGWindowService()
        self.injector = config.mockInput ? MockInputInjector() : CGEventInjector()
        self.capture = CaptureController(settings: settings, config: config)
        // T55 手机日志落盘：与 agent 日志同目录下的 phone-logs/（无 --log-file 时退仓库 logs/）
        let logsDir = config.logFile.map { URL(fileURLWithPath: ($0 as NSString).deletingLastPathComponent) }
            ?? URL(fileURLWithPath: "logs")
        self.router = CommandRouter(windowService: windowService,
                                    injector: injector,
                                    capture: capture,
                                    settings: settings,
                                    serverName: settings.serverName,
                                    echoInputs: config.mockInput,
                                    phoneLogStore: FilePhoneLogStore(
                                        directory: logsDir.appendingPathComponent("phone-logs", isDirectory: true)))
        self.devices = UserDefaultsDeviceDirectory()
        self.server = AgentServer(port: settings.port,
                                  serverName: settings.serverName,
                                  lanGuard: lanGuard,
                                  tokenStore: tokenStore,
                                  router: router,
                                  registry: registry,
                                  enableBonjour: !config.noBonjour,
                                  devices: devices,
                                  macModel: MacModelReader.model(),
                                  allowPortFloating: flavor.allowsPortFloating)
        self.fileShare = nil
        self.loginItem = LoginItemManager(executablePath: Bundle.main.executableURL?.path)
        // T78：防休眠控制器；已鉴权会话数由注册表异步推送（未鉴权连接不计入）
        let preventer = SleepPreventer(settings: settings, provider: powerProvider)
        self.sleepPreventer = preventer
        self.registry.onAuthenticatedCountChanged = { [weak preventer] count in
            preventer?.setConnectedCount(count)
        }
        // T80：release 从 GitHub 最新 Release 获取 APK 更新信息（后台刷新 + 缓存）
        if flavor.usesGitHubUpdateSource {
            self.githubUpdateSource = GitHubUpdateSource(
                client: GitHubUpdateClient(fetcher: updateFetcher))
        } else {
            self.githubUpdateSource = nil
        }
        // T46：hello-ack 携带 APK 更新信息（分享的是构建产物 APK 且 sidecar 版本文件齐全时才有）
        self.server.apkUpdateProvider = { [weak self] in self?.apkUpdateAnnouncement() }
        router.clientsProvider = { [weak registry] in registry?.count() ?? 0 }
        capture.onStateChange = { [weak registry] event in registry?.broadcastEvent(event) }
        capture.onFrame = { [weak registry, weak capture] data in
            guard let registry = registry else { return }
            // Mock 源产 JPEG（0x02），真实捕获产 H.264 硬编访问单元（0x03）
            registry.broadcastVideo(data, h264: !(capture?.usingMock ?? false))
        }
        // 按观看者统计门控捕获：有人看才抓屏编码；全退后台降 idleFps；
        // 按手机视口缩放分辨率。无人观看时 CPU 归零。
        registry.onViewersChanged = { [weak capture] stats in
            capture?.setViewers(stats)
        }
        // 控制帧心跳：静止画面无视频帧时仍保活连接（喂空闲看门狗）
        registry.startHeartbeat()
    }

    public func start() {
        do {
            try server.start()
        } catch {
            Log.e("服务器启动失败：\(error)")
            exit(2)
        }
        // 同步初始已鉴权会话数（通常为 0；防休眠状态机从干净态开始）
        sleepPreventer.setConnectedCount(registry.authenticatedCount())
        // T79：文件分享端口 = 实际主端口 + 1（主端口浮动后随之调整）
        let actualPort = server.boundPort > 0 ? server.boundPort : settings.port
        if !config.noFileShare {
            let sharePort: UInt16 = actualPort == UInt16.max ? actualPort - 1 : actualPort + 1
            let fs = FileShareServer(port: sharePort, lanGuard: lanGuard)
            fileShare = fs
            // 默认分享构建产物 APK（debug：可执行文件同目录优先；找不到则留空，待菜单栏手动选择文件）
            if fs.currentFile == nil,
               let url = FileShareServer.resolveDefaultShareFile(executablePath: Bundle.main.executableURL?.path),
               fs.setFile(url) != nil {
                Log.i("文件分享默认：\(url.lastPathComponent)")
            }
            // 辅助服务：失败不阻断主服务
            do {
                try fs.start()
                if let file = fs.currentFile {
                    if let info = fs.apkVersionInfo {
                        Log.i("本地分享 APK 版本：\(info.versionName)（code=\(info.versionCode)），"
                            + "文件：\(file.path)，分享端口 \(fs.boundPort)")
                    } else {
                        Log.e("本地分享 APK 缺少 apk-version.json（\(FileShareServer.sidecarURL(forApk: file).path)），手机端不会收到更新提示")
                    }
                } else {
                    Log.i("文件分享未找到默认 APK（可在菜单栏「手机扫码下载 APK…」选择文件）")
                }
            } catch {
                Log.e("文件分享服务启动失败（不影响投屏）：\(error)")
            }
        }
        // release 构建：启动即触发 GitHub 更新源后台刷新（缓存供 hello-ack 使用）；
        // debug 构建不检查 GitHub（仅本地文件分享源）
        if let source = githubUpdateSource {
            _ = source.announcement()
        } else {
            Log.i("更新源：本地文件分享（debug 构建不检查 GitHub）")
        }
        writeInfoFile()
        Log.i("MacScreen Agent 已启动（pid=\(ProcessInfo.processInfo.processIdentifier)，"
            + "port=\(actualPort)，mockCapture=\(config.mockCapture)，mockInput=\(config.mockInput)）")
    }

    // MARK: - 文件分享辅助（菜单栏用）

    /// 设置分享文件。成功返回大小，失败返回 nil。
    @discardableResult
    public func setShareFile(_ url: URL) -> UInt64? {
        guard let fs = fileShare else { return nil }
        return fs.setFile(url)
    }

    /// 解析并设置默认分享产物（dist APK / Android 构建输出）。找不到返回 nil。
    @discardableResult
    public func resolveAndSetDefaultShareFile() -> URL? {
        guard let fs = fileShare, fs.currentFile == nil,
              let url = FileShareServer.resolveDefaultShareFile(executablePath: Bundle.main.executableURL?.path),
              fs.setFile(url) != nil else { return nil }
        return url
    }

    /// 扫码内容（http://局域网IP:端口/file）；未分享文件或服务不可用时为 nil。
    public var shareURLString: String? {
        guard let fs = fileShare, fs.boundPort > 0, fs.currentFile != nil else { return nil }
        let host = lanHosts.first ?? "127.0.0.1"
        return "http://\(host):\(fs.boundPort)\(FileShareServer.path)"
    }

    /// T46/T80：手机端 APK 更新通知内容（hello-ack 下发）。
    /// release 优先 GitHub 最新 Release（apkUrl）；GitHub 暂无可用结果（如旧 Release 缺
    /// sidecar/网络失败）时回退本地文件分享（apkPort），保证本地构建产物仍可分发。
    /// debug 直接走本地文件分享（apkPort，需 sidecar）。
    public func apkUpdateAnnouncement() -> ApkUpdateAnnouncement? {
        if flavor.usesGitHubUpdateSource {
            if let remote = githubUpdateSource?.announcement() { return remote }
            if let local = localShareAnnouncement() {
                Log.i("GitHub 更新源暂无结果，回退本地分享 APK：\(local.versionName)（code=\(local.versionCode)）")
                return local
            }
            return nil
        }
        return localShareAnnouncement()
    }

    private func localShareAnnouncement() -> ApkUpdateAnnouncement? {
        guard let fs = fileShare, fs.boundPort > 0, fs.currentFile != nil,
              let info = fs.apkVersionInfo else { return nil }
        return ApkUpdateAnnouncement(versionName: info.versionName,
                                     versionCode: info.versionCode,
                                     port: fs.boundPort)
    }

    /// T78：菜单栏开关防休眠。
    public func setPreventSleepEnabled(_ enabled: Bool) {
        settings.preventSleepEnabled = enabled
        sleepPreventer.settingsChanged()
    }

    /// T78：菜单栏修改断开后保持防休眠时长（分钟）。
    public func setSleepPreventMinutes(_ minutes: Int) {
        settings.sleepPreventMinutes = minutes
        sleepPreventer.settingsChanged()
    }

    public func stop() {
        sleepPreventer.stop()
        capture.stop()
        server.stop()
        fileShare?.stop()
    }

    /// 局域网 IP 列表。
    public var lanHosts: [String] {
        LANGuard.localIPv4Addresses()
    }

    /// 主机名。
    public var hostName: String {
        Host.current().localizedName ?? settings.serverName
    }

    /// 连接信息（选第一个非回环 IPv4；都无则用 127.0.0.1）。端口用实际绑定端口。
    public func connectionInfo() -> ConnectionInfo {
        let host = lanHosts.first ?? "127.0.0.1"
        let port = server.boundPort > 0 ? server.boundPort : settings.port
        return ConnectionInfo(host: host, port: port,
                              token: tokenStore.token, name: hostName,
                              pairKey: tokenStore.pairKey)
    }

    /// 写连接信息 JSON（供脚本与 PhoneSimulator / 用户查看）。
    public func writeInfoFile() {
        guard let path = config.infoFile else { return }
        let actualPort = server.boundPort > 0 ? server.boundPort : settings.port
        var info: [String: Any] = [
            "pid": ProcessInfo.processInfo.processIdentifier,
            "port": Int(actualPort),
            "token": tokenStore.token,
            "pairKey": tokenStore.pairKey,
            "name": hostName,
            "hosts": lanHosts,
            "mockCapture": config.mockCapture,
            "mockInput": config.mockInput,
        ]
        if let share = shareURLString {
            info["shareUrl"] = share
            info["shareFile"] = fileShare?.currentFile?.lastPathComponent
        }
        guard let data = try? JSONSerialization.data(withJSONObject: info, options: [.prettyPrinted]) else { return }
        let dir = (path as NSString).deletingLastPathComponent
        try? FileManager.default.createDirectory(atPath: dir, withIntermediateDirectories: true)
        try? data.write(to: URL(fileURLWithPath: path))
    }
}

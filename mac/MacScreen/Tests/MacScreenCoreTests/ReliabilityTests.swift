import XCTest
import CFNetwork
@testable import MacScreenCore

// MARK: - T78 防休眠（SleepPreventer）

/// 记录电源断言调用的 Mock（单测不触碰真实 IOKit 电源状态）。
final class MockPowerAssertionProvider: PowerAssertionProvider {
    private let lock = NSLock()
    private var nextID: UInt32 = 1
    private(set) var created: [(id: UInt32, name: String, type: String)] = []
    private(set) var released: [UInt32] = []
    private(set) var activityCount = 0
    var failCreate = false

    func createAssertion(name: String, type: String) -> UInt32? {
        lock.lock(); defer { lock.unlock() }
        if failCreate { return nil }
        let id = nextID
        nextID += 1
        created.append((id, name, type))
        return id
    }

    func releaseAssertion(_ id: UInt32) {
        lock.lock(); defer { lock.unlock() }
        released.append(id)
    }

    func declareUserActivity() {
        lock.lock(); defer { lock.unlock() }
        activityCount += 1
    }
}

final class SleepPreventerTests: XCTestCase {
    private var settings: InMemorySettingsStore!
    private var provider: MockPowerAssertionProvider!
    private var now = Date(timeIntervalSince1970: 1_000_000)
    private var preventer: SleepPreventer!

    override func setUp() {
        super.setUp()
        settings = InMemorySettingsStore()
        provider = MockPowerAssertionProvider()
        now = Date(timeIntervalSince1970: 1_000_000)
        preventer = SleepPreventer(settings: settings, provider: provider, now: { [unowned self] in self.now })
    }

    override func tearDown() {
        preventer.stop()
        super.tearDown()
    }

    func testConnectAcquiresDisplayAndSystemAssertions() {
        preventer.setConnectedCount(1)
        XCTAssertTrue(preventer.isPreventingSleep)
        XCTAssertEqual(provider.created.count, 2, "应同时持有显示器与系统两类空闲休眠断言")
        XCTAssertEqual(Set(provider.created.map { $0.type }),
                       Set([SleepPreventer.displayAssertionType, SleepPreventer.systemAssertionType]))
        XCTAssertTrue(provider.created.allSatisfy { $0.name == SleepPreventer.assertionName })
        XCTAssertEqual(provider.activityCount, 1, "获取断言后立即声明一次用户活动")
    }

    func testDuplicateConnectDoesNotRecreateAssertions() {
        preventer.setConnectedCount(1)
        preventer.setConnectedCount(2)
        preventer.setConnectedCount(1)
        XCTAssertEqual(provider.created.count, 2, "已持有断言时重复连接不应重复创建")
    }

    func testDisconnectRetainsForDefault30MinutesThenReleases() {
        preventer.setConnectedCount(1)
        preventer.setConnectedCount(0)
        XCTAssertTrue(preventer.isPreventingSleep, "断开后默认保持 30 分钟")
        now = now.addingTimeInterval(29 * 60)
        preventer.evaluateNow()
        XCTAssertTrue(preventer.isPreventingSleep)
        now = now.addingTimeInterval(61)
        preventer.evaluateNow()
        XCTAssertFalse(preventer.isPreventingSleep)
        XCTAssertEqual(provider.released.count, 2)
    }

    func testReconnectBeforeExpiryCancelsReleaseAndRestartsOnNextDisconnect() {
        preventer.setConnectedCount(1)
        preventer.setConnectedCount(0)
        now = now.addingTimeInterval(20 * 60)
        preventer.setConnectedCount(1)       // 重连：取消到期
        now = now.addingTimeInterval(20 * 60)
        preventer.evaluateNow()
        XCTAssertTrue(preventer.isPreventingSleep, "重连后原到期时刻不应释放")
        XCTAssertTrue(provider.released.isEmpty)

        preventer.setConnectedCount(0)       // 再次断开：从此刻重新计 30 分钟
        now = now.addingTimeInterval(29 * 60)
        preventer.evaluateNow()
        XCTAssertTrue(preventer.isPreventingSleep)
        now = now.addingTimeInterval(2 * 60)
        preventer.evaluateNow()
        XCTAssertFalse(preventer.isPreventingSleep)
    }

    func testToggleOffReleasesImmediately() {
        preventer.setConnectedCount(1)
        settings.preventSleepEnabled = false
        preventer.settingsChanged()
        XCTAssertFalse(preventer.isPreventingSleep)
        XCTAssertEqual(provider.released.count, 2)
    }

    func testDisabledDoesNotAcquire() {
        settings.preventSleepEnabled = false
        preventer.setConnectedCount(1)
        XCTAssertFalse(preventer.isPreventingSleep)
        XCTAssertTrue(provider.created.isEmpty)
    }

    func testZeroMinutesReleasesOnDisconnect() {
        settings.sleepPreventMinutes = 0
        preventer.setConnectedCount(1)
        XCTAssertTrue(preventer.isPreventingSleep)
        preventer.setConnectedCount(0)
        XCTAssertFalse(preventer.isPreventingSleep)
        XCTAssertEqual(provider.released.count, 2)
    }

    func testCustomRetentionMinutes() {
        settings.sleepPreventMinutes = 5
        preventer.setConnectedCount(1)
        preventer.setConnectedCount(0)
        now = now.addingTimeInterval(4 * 60)
        preventer.evaluateNow()
        XCTAssertTrue(preventer.isPreventingSleep)
        now = now.addingTimeInterval(2 * 60)
        preventer.evaluateNow()
        XCTAssertFalse(preventer.isPreventingSleep)
    }

    func testStopReleasesImmediately() {
        preventer.setConnectedCount(1)
        preventer.stop()
        XCTAssertFalse(preventer.isPreventingSleep)
        XCTAssertEqual(provider.released.count, 2)
    }

    func testCreateFailureDegradesGracefully() {
        provider.failCreate = true
        preventer.setConnectedCount(1)
        XCTAssertFalse(preventer.isPreventingSleep)
        XCTAssertTrue(provider.created.isEmpty)
        preventer.setConnectedCount(0)
        preventer.stop()
    }
}

// MARK: - T80 更新源（GitHub Release 解析 / 缓存）

final class MockUpdateFetcher: UpdateDataFetching {
    private let lock = NSLock()
    private(set) var calls: [URL] = []
    var responses: [String: Data] = [:]

    func fetch(_ url: URL) -> Data? {
        lock.lock(); defer { lock.unlock() }
        calls.append(url)
        return responses[url.absoluteString]
    }

    func callCount() -> Int {
        lock.lock(); defer { lock.unlock() }
        return calls.count
    }
}

final class UpdateSourceTests: XCTestCase {
    private let releaseURL = "https://api.github.com/repos/jiangjianbo/MacRemoteController/releases/latest"
    private let sidecarURL = "https://github.com/jiangjianbo/MacRemoteController/releases/download/v0.1/apk-version.json"
    private let apkURL = "https://github.com/jiangjianbo/MacRemoteController/releases/download/v0.1/LAN-Mac-Controller-v0.1-debug.apk"

    private func releaseJSON(version: String = "v0.1", includeAPK: Bool = true,
                             includeSidecar: Bool = true) -> Data {
        var assets: [[String: Any]] = []
        if includeSidecar {
            assets.append(["name": "apk-version.json", "browser_download_url": sidecarURL])
        }
        if includeAPK {
            assets.append(["name": "LAN-Mac-Controller-v0.1-debug.apk",
                           "browser_download_url": apkURL])
        }
        assets.append(["name": "LAN-Mac-Controller-v0.1-macos.zip",
                       "browser_download_url": "https://example.com/mac.zip"])
        let obj: [String: Any] = [
            "tag_name": version,
            "html_url": "https://github.com/jiangjianbo/MacRemoteController/releases/tag/\(version)",
            "assets": assets,
        ]
        return try! JSONSerialization.data(withJSONObject: obj)
    }

    private var sidecarData: Data {
        Data(#"{"versionName":"1.22-t80","versionCode":25}"#.utf8)
    }

    func testParseReleaseAndPickAssets() throws {
        let info = try XCTUnwrap(GitHubReleaseParser.parseRelease(releaseJSON()))
        XCTAssertEqual(info.tagName, "v0.1")
        XCTAssertEqual(GitHubReleaseParser.sidecarAsset(in: info)?.name, "apk-version.json")
        XCTAssertEqual(GitHubReleaseParser.apkAsset(in: info)?.downloadURL, apkURL)
        XCTAssertTrue(GitHubReleaseParser.isDownloadableURL(apkURL))
        XCTAssertFalse(GitHubReleaseParser.isDownloadableURL("ftp://example.com/a.apk"))
        XCTAssertFalse(GitHubReleaseParser.isDownloadableURL("/relative/a.apk"))
        XCTAssertNil(GitHubReleaseParser.parseRelease(Data("not-json".utf8)))
        XCTAssertNil(GitHubReleaseParser.parseRelease(Data(#"{"assets":[]}"#.utf8)),
                     "缺 tag_name 应返回 nil")
    }

    func testGitHubUpdateClientBuildsAnnouncementWithURL() throws {
        let fetcher = MockUpdateFetcher()
        fetcher.responses[releaseURL] = releaseJSON()
        fetcher.responses[sidecarURL] = sidecarData
        let client = GitHubUpdateClient(fetcher: fetcher, latestReleaseURL: URL(string: releaseURL)!)
        let announcement = try XCTUnwrap(client.fetchLatest())
        XCTAssertEqual(announcement.versionName, "1.22-t80")
        XCTAssertEqual(announcement.versionCode, 25)
        XCTAssertEqual(announcement.port, 0, "release 来源不下发 apkPort")
        XCTAssertEqual(announcement.url, apkURL)
        XCTAssertEqual(fetcher.callCount(), 2)
    }

    func testGitHubUpdateClientReturnsNilOnMissingAssetsOrBadSidecar() {
        let fetcher = MockUpdateFetcher()
        fetcher.responses[releaseURL] = releaseJSON(includeAPK: false)
        fetcher.responses[sidecarURL] = sidecarData
        let client = GitHubUpdateClient(fetcher: fetcher, latestReleaseURL: URL(string: releaseURL)!)
        XCTAssertNil(client.fetchLatest(), "缺 APK 资产应优雅降级")

        let fetcher2 = MockUpdateFetcher()
        fetcher2.responses[releaseURL] = releaseJSON()
        fetcher2.responses[sidecarURL] = Data("bad".utf8)
        let client2 = GitHubUpdateClient(fetcher: fetcher2, latestReleaseURL: URL(string: releaseURL)!)
        XCTAssertNil(client2.fetchLatest(), "sidecar 非法应优雅降级")

        let empty = MockUpdateFetcher()
        let client3 = GitHubUpdateClient(fetcher: empty, latestReleaseURL: URL(string: releaseURL)!)
        XCTAssertNil(client3.fetchLatest(), "网络失败应优雅降级")
    }

    func testGitHubUpdateSourceCachesAndRefreshesAfterTTL() {
        let fetcher = MockUpdateFetcher()
        fetcher.responses[releaseURL] = releaseJSON()
        fetcher.responses[sidecarURL] = sidecarData
        let client = GitHubUpdateClient(fetcher: fetcher, latestReleaseURL: URL(string: releaseURL)!)
        var clock = Date(timeIntervalSince1970: 2_000_000)
        let source = GitHubUpdateSource(client: client, now: { clock }, cacheTTL: 600)

        let first = source.refreshNow()
        XCTAssertEqual(first?.versionCode, 25)
        XCTAssertEqual(fetcher.callCount(), 2)

        // TTL 内读取缓存：不再发起请求
        XCTAssertEqual(source.announcement()?.versionCode, 25)
        XCTAssertEqual(fetcher.callCount(), 2)

        // 过期后读取旧缓存并后台刷新
        fetcher.responses[sidecarURL] = Data(#"{"versionName":"1.23-t81","versionCode":26}"#.utf8)
        clock = clock.addingTimeInterval(601)
        XCTAssertEqual(source.announcement()?.versionCode, 25, "过期时先返回旧缓存")
        let deadline = Date().addingTimeInterval(2)
        while source.announcement()?.versionCode != 26 && Date() < deadline {
            Thread.sleep(forTimeInterval: 0.02)
        }
        XCTAssertEqual(source.announcement()?.versionCode, 26, "后台刷新后应更新缓存")
        XCTAssertEqual(fetcher.callCount(), 4)
    }
}

// MARK: - T85 GitHub 更新检查代理与 debug 行为

final class UpdateProxyTests: XCTestCase {
    private let httpsURL = URL(string: "https://api.github.com/repos/jiangjianbo/MacRemoteController/releases/latest")!
    private let httpURL = URL(string: "http://example.com/release.json")!

    func testPrefersHttpsProxyForHttpsTarget() {
        let env = ["HTTPS_PROXY": "http://127.0.0.1:7890", "http_proxy": "127.0.0.1:8888"]
        guard case .proxy(let endpoint) = UpdateProxyResolver.resolve(for: httpsURL, environment: env) else {
            return XCTFail("应优先命中 HTTPS_PROXY")
        }
        XCTAssertEqual(endpoint.kind, UpdateProxyEndpoint.Kind.http)
        XCTAssertEqual(endpoint.host, "127.0.0.1")
        XCTAssertEqual(endpoint.port, 7890)
        XCTAssertEqual(endpoint.sourceName, "HTTPS_PROXY")
    }

    func testFallsBackToHttpProxyAndAllProxy() throws {
        let env1 = ["http_proxy": "http://10.0.0.2:8080"]
        guard case .proxy(let ep1) = UpdateProxyResolver.resolve(for: httpsURL, environment: env1) else {
            return XCTFail("仅设置 http_proxy 时也应作为 https 目标代理")
        }
        XCTAssertEqual(ep1.host, "10.0.0.2")
        XCTAssertEqual(ep1.port, 8080)
        XCTAssertEqual(ep1.sourceName, "http_proxy")

        let env2 = ["ALL_PROXY": "socks5://127.0.0.1:1080"]
        guard case .proxy(let ep2) = UpdateProxyResolver.resolve(for: httpsURL, environment: env2) else {
            return XCTFail("all_proxy 应被识别")
        }
        XCTAssertEqual(ep2.kind, .socks5)
        XCTAssertEqual(ep2.port, 1080)
    }

    func testNoProxyVariablesMeansDirect() {
        XCTAssertEqual(UpdateProxyResolver.resolve(for: httpsURL, environment: [:]), .direct)
        XCTAssertEqual(UpdateProxyResolver.resolve(for: httpsURL, environment: ["http_proxy": "  "]), .direct)
    }

    func testNoProxyBypassesProxy() {
        let env = ["https_proxy": "http://127.0.0.1:7890", "NO_PROXY": "localhost,.example-six.example,github.com"]
        XCTAssertEqual(UpdateProxyResolver.resolve(for: httpsURL, environment: env),
                       .bypassedByNoProxy("github.com"))
        let envSub = ["https_proxy": "http://127.0.0.1:7890", "no_proxy": ".github.com"]
        XCTAssertEqual(UpdateProxyResolver.resolve(for: httpsURL, environment: envSub),
                       .bypassedByNoProxy(".github.com"))
        let envPort = ["https_proxy": "http://127.0.0.1:7890", "no_proxy": "api.github.com:8443"]
        guard case .proxy = UpdateProxyResolver.resolve(for: httpsURL, environment: envPort) else {
            return XCTFail("no_proxy 带不同端口不应命中")
        }
    }

    func testInvalidProxyValueIgnored() {
        XCTAssertEqual(UpdateProxyResolver.resolve(for: httpsURL, environment: ["https_proxy": "ftp://127.0.0.1:21"]),
                       .invalid(name: "https_proxy"))
        XCTAssertEqual(UpdateProxyResolver.resolve(for: httpsURL, environment: ["https_proxy": "http://"]),
                       .invalid(name: "https_proxy"))
    }

    func testBareHostPortDefaultsToHttpProxy() throws {
        let ep = try XCTUnwrap(UpdateProxyResolver.parse("127.0.0.1:7890", sourceName: "https_proxy"))
        XCTAssertEqual(ep.kind, .http)
        XCTAssertEqual(ep.host, "127.0.0.1")
        XCTAssertEqual(ep.port, 7890)
        XCTAssertEqual(ep.scheme, "http")
        XCTAssertEqual(ep.connectionProxyDictionary[kCFNetworkProxiesHTTPSProxy as String] as? String, "127.0.0.1")
        XCTAssertEqual(ep.connectionProxyDictionary[kCFNetworkProxiesHTTPSPort as String] as? Int, 7890)
    }

    func testDebugFlavorDoesNotUseGitHubUpdateSource() {
        XCTAssertFalse(BuildFlavor.debug.usesGitHubUpdateSource, "debug 构建不得检查 GitHub")
        XCTAssertTrue(BuildFlavor.release.usesGitHubUpdateSource)
    }
}

// MARK: - T79 固定端口 / debug 浮动端口

final class AgentServerPortTests: XCTestCase {
    private func makeServer(port: UInt16, allowPortFloating: Bool) -> AgentServer {
        let settings = InMemorySettingsStore()
        settings.captureEnabled = false
        let capture = CaptureController(settings: settings, config: LaunchConfig())
        let router = CommandRouter(windowService: MockWindowService(),
                                   injector: MockInputInjector(),
                                   capture: capture,
                                   settings: settings,
                                   serverName: "PortTest")
        return AgentServer(port: port,
                           serverName: "PortTest",
                           lanGuard: LANGuard(),
                           tokenStore: InMemoryTokenStore(token: "tok"),
                           router: router,
                           registry: SessionRegistry(),
                           enableBonjour: false,
                           allowPortFloating: allowPortFloating)
    }

    func testStrictPortFailsOnConflictWhileDebugFloats() throws {
        let first = makeServer(port: 0, allowPortFloating: false)
        try first.start()
        defer { first.stop() }
        let occupied = first.boundPort
        XCTAssertGreaterThan(occupied, 0, "启动后应记录实际绑定端口")

        // release：固定端口冲突必须失败，且不留下半启动状态
        let strict = makeServer(port: occupied, allowPortFloating: false)
        XCTAssertThrowsError(try strict.start(), "固定端口被占时应抛出错误")
        XCTAssertEqual(strict.boundPort, 0)

        // debug：端口冲突自动浮动到系统分配端口
        let floating = makeServer(port: occupied, allowPortFloating: true)
        try floating.start()
        defer { floating.stop() }
        XCTAssertGreaterThan(floating.boundPort, 0)
        XCTAssertNotEqual(floating.boundPort, occupied, "debug 冲突后应浮动到其它端口")
    }

    func testStopResetsBoundPort() throws {
        let server = makeServer(port: 0, allowPortFloating: false)
        try server.start()
        XCTAssertGreaterThan(server.boundPort, 0)
        server.stop()
        XCTAssertEqual(server.boundPort, 0)
    }
}

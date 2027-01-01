import Foundation
import CFNetwork

/// 构建形态（T79/T80）：debug 允许端口冲突自动浮动、更新源为本地文件分享；
/// release 固定使用默认/配置端口、更新源为 GitHub 最新 Release。
public enum BuildFlavor: Equatable {
    case debug
    case release

    public static var current: BuildFlavor {
        #if DEBUG
        return .debug
        #else
        return .release
        #endif
    }

    /// debug 构建端口冲突时是否允许自动浮动到系统分配端口。
    public var allowsPortFloating: Bool { self == .debug }
    /// 是否使用 GitHub 最新 Release 作为 APK 更新源（release）。
    public var usesGitHubUpdateSource: Bool { self == .release }
}

/// GitHub Release 资产（name + 浏览器下载直链）。
public struct GitHubReleaseAsset: Equatable {
    public let name: String
    public let downloadURL: String

    public init(name: String, downloadURL: String) {
        self.name = name
        self.downloadURL = downloadURL
    }
}

/// GitHub latest release API 解析结果（只取本端关心的字段）。
public struct GitHubReleaseInfo: Equatable {
    public let tagName: String
    public let htmlURL: String?
    public let assets: [GitHubReleaseAsset]

    public init(tagName: String, htmlURL: String? = nil, assets: [GitHubReleaseAsset]) {
        self.tagName = tagName
        self.htmlURL = htmlURL
        self.assets = assets
    }
}

/// GitHub Release 相关纯函数（Mac 与 iOS CoreLogic 语义对齐，可单测）。
public enum GitHubReleaseParser {
    public static let repo = "jiangjianbo/MacRemoteController"
    public static let latestReleaseURL = URL(string: "https://api.github.com/repos/\(repo)/releases/latest")!
    public static let releasesPageURL = URL(string: "https://github.com/\(repo)/releases")!
    public static let sidecarAssetName = "apk-version.json"

    /// 解析 latest release JSON：`tag_name` 必填；`assets` 逐项取 name + browser_download_url。
    public static func parseRelease(_ data: Data) -> GitHubReleaseInfo? {
        guard let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let tag = obj["tag_name"] as? String, !tag.isEmpty else { return nil }
        let rawAssets = obj["assets"] as? [[String: Any]] ?? []
        let assets: [GitHubReleaseAsset] = rawAssets.compactMap { item in
            guard let name = item["name"] as? String, !name.isEmpty,
                  let url = item["browser_download_url"] as? String, !url.isEmpty else { return nil }
            return GitHubReleaseAsset(name: name, downloadURL: url)
        }
        return GitHubReleaseInfo(tagName: tag,
                                 htmlURL: obj["html_url"] as? String,
                                 assets: assets)
    }

    /// 版本 sidecar 资产（`apk-version.json`）。
    public static func sidecarAsset(in release: GitHubReleaseInfo) -> GitHubReleaseAsset? {
        release.assets.first { $0.name.lowercased() == sidecarAssetName }
    }

    /// APK 资产：优先名字含 LAN-Mac-Controller 的 .apk，否则第一个 .apk。
    public static func apkAsset(in release: GitHubReleaseInfo) -> GitHubReleaseAsset? {
        let apks = release.assets.filter { $0.name.lowercased().hasSuffix(".apk") }
        return apks.first { $0.name.lowercased().contains("lan-mac-controller") } ?? apks.first
    }

    /// 绝对 http(s) 下载地址校验。
    public static func isDownloadableURL(_ string: String) -> Bool {
        guard let url = URL(string: string), let scheme = url.scheme?.lowercased(),
              scheme == "http" || scheme == "https", url.host?.isEmpty == false else { return false }
        return true
    }
}

/// T85：GitHub 更新检查使用的代理端点（来自 http_proxy/https_proxy/all_proxy 等环境变量）。
public struct UpdateProxyEndpoint: Equatable {
    public enum Kind: Equatable {
        case http
        case socks5
    }

    public let kind: Kind
    public let host: String
    public let port: Int
    /// 来源环境变量名（如 HTTPS_PROXY），用于日志定位。
    public let sourceName: String
    /// 规范化 scheme（http/https/socks5），仅用于展示与日志。
    public let scheme: String

    public init(kind: Kind, host: String, port: Int, sourceName: String, scheme: String) {
        self.kind = kind
        self.host = host
        self.port = port
        self.sourceName = sourceName
        self.scheme = scheme
    }

    /// 日志展示（不含凭据）。
    public var display: String { "\(scheme)://\(host):\(port)（来自 \(sourceName)）" }

    /// URLSession 代理字典：http/https 走 HTTP 代理隧道，socks5 走 SOCKS。
    var connectionProxyDictionary: [AnyHashable: Any] {
        switch kind {
        case .http:
            return [
                kCFNetworkProxiesHTTPEnable as String: 1,
                kCFNetworkProxiesHTTPProxy as String: host,
                kCFNetworkProxiesHTTPPort as String: port,
                kCFNetworkProxiesHTTPSEnable as String: 1,
                kCFNetworkProxiesHTTPSProxy as String: host,
                kCFNetworkProxiesHTTPSPort as String: port,
            ]
        case .socks5:
            return [
                kCFNetworkProxiesSOCKSEnable as String: 1,
                kCFNetworkProxiesSOCKSProxy as String: host,
                kCFNetworkProxiesSOCKSPort as String: port,
            ]
        }
    }
}

/// 代理环境变量解析结果（纯逻辑，可单测）。
public enum UpdateProxyResolution: Equatable {
    /// 未设置任何代理环境变量：直连。
    case direct
    /// 选出可用的代理。
    case proxy(UpdateProxyEndpoint)
    /// 目标命中 no_proxy/NO_PROXY：直连。
    case bypassedByNoProxy(String)
    /// 代理变量有值但格式非法或协议不支持：忽略并直连。
    case invalid(name: String)
}

/// T85：GitHub 更新检查代理解析。
/// 优先级（https 目标）：https_proxy > HTTPS_PROXY > https-proxy > HTTPS-PROXY
/// > http_proxy > HTTP_PROXY > http-proxy > HTTP-PROXY > all_proxy > ALL_PROXY > all-proxy > ALL-PROXY；
/// http 目标把 http_* 提到前面。有代理值时优先走代理；命中 no_proxy 或未设置时直连。
public enum UpdateProxyResolver {
    public static let httpsFirstNames: [String] = [
        "https_proxy", "HTTPS_PROXY", "https-proxy", "HTTPS-PROXY",
        "http_proxy", "HTTP_PROXY", "http-proxy", "HTTP-PROXY",
        "all_proxy", "ALL_PROXY", "all-proxy", "ALL-PROXY",
    ]
    public static let httpFirstNames: [String] = [
        "http_proxy", "HTTP_PROXY", "http-proxy", "HTTP-PROXY",
        "https_proxy", "HTTPS_PROXY", "https-proxy", "HTTPS-PROXY",
        "all_proxy", "ALL_PROXY", "all-proxy", "ALL-PROXY",
    ]

    public static func resolve(for url: URL,
                               environment: [String: String] = ProcessInfo.processInfo.environment) -> UpdateProxyResolution {
        let isHTTPS = url.scheme?.lowercased() == "https"
        let names = isHTTPS ? httpsFirstNames : httpFirstNames
        var picked: (name: String, value: String)?
        for name in names {
            if let raw = environment[name]?.trimmingCharacters(in: .whitespacesAndNewlines), !raw.isEmpty {
                picked = (name, raw)
                break
            }
        }
        guard let proxy = picked else { return .direct }
        let noProxyKeys = ["no_proxy", "NO_PROXY", "no-proxy", "NO-PROXY"]
        if let noProxy = noProxyKeys.compactMap({ environment[$0] }).first(where: { !$0.isEmpty }),
           let matched = noProxyMatch(noProxy, url: url) {
            return .bypassedByNoProxy(matched)
        }
        guard let endpoint = parse(proxy.value, sourceName: proxy.name) else {
            return .invalid(name: proxy.name)
        }
        return .proxy(endpoint)
    }

    /// 解析代理地址：支持 http://host:port、host:port、socks5://host:port；非法返回 nil。
    public static func parse(_ raw: String, sourceName: String = "proxy") -> UpdateProxyEndpoint? {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }
        let withScheme = trimmed.contains("://") ? trimmed : "http://" + trimmed
        guard let comps = URLComponents(string: withScheme),
              let host = comps.host, !host.isEmpty else { return nil }
        let scheme = (comps.scheme ?? "http").lowercased()
        let kind: UpdateProxyEndpoint.Kind
        let defaultPort: Int
        let normalizedScheme: String
        switch scheme {
        case "http":
            kind = .http; defaultPort = 80; normalizedScheme = "http"
        case "https":
            // 对 URLSession 而言 https 代理仍按 HTTP 代理隧道配置
            kind = .http; defaultPort = 443; normalizedScheme = "https"
        case "socks", "socks5", "socks5h":
            kind = .socks5; defaultPort = 1080; normalizedScheme = "socks5"
        default:
            return nil
        }
        let port = comps.port ?? defaultPort
        guard port > 0 && port <= 65535 else { return nil }
        return UpdateProxyEndpoint(kind: kind, host: host, port: port,
                                   sourceName: sourceName, scheme: normalizedScheme)
    }

    /// no_proxy 匹配：支持 *、host、.domain、*.domain、host:port 与 IPv6 字面量。
    public static func noProxyMatch(_ noProxy: String, url: URL) -> String? {
        guard let host = url.host?.lowercased(), !host.isEmpty else { return nil }
        let targetHost = host.trimmingCharacters(in: CharacterSet(charactersIn: "[]"))
        let defaultPort = url.scheme?.lowercased() == "https" ? 443 : 80
        let targetPort = url.port ?? defaultPort
        let separators = CharacterSet(charactersIn: ",; ")
        let entries = noProxy.components(separatedBy: separators)
        for rawEntry in entries {
            var entry = rawEntry.trimmingCharacters(in: .whitespacesAndNewlines)
            if entry.isEmpty { continue }
            if entry == "*" { return entry }
            if let schemeRange = entry.range(of: "://") {
                entry = String(entry[schemeRange.upperBound...])
            }
            if let slash = entry.firstIndex(of: "/") {
                entry = String(entry[..<slash])
            }
            var hostPart = entry
            var entryPort: Int?
            if entry.hasPrefix("[") {
                guard let close = entry.firstIndex(of: "]") else { continue }
                hostPart = String(entry[entry.index(after: entry.startIndex)..<close])
                let rest = entry[entry.index(after: close)...]
                if rest.hasPrefix(":") {
                    guard let p = Int(rest.dropFirst()) else { continue }
                    entryPort = p
                } else if !rest.isEmpty {
                    continue
                }
            } else if entry.filter({ $0 == ":" }).count == 1,
                      let colon = entry.lastIndex(of: ":") {
                let portPart = String(entry[entry.index(after: colon)...])
                guard let p = Int(portPart) else { continue }
                entryPort = p
                hostPart = String(entry[..<colon])
            }
            if let ep = entryPort, ep != targetPort { continue }
            var pattern = hostPart.lowercased()
            if pattern.hasPrefix("*.") {
                pattern = String(pattern.dropFirst(2))
            } else {
                pattern = pattern.trimmingCharacters(in: CharacterSet(charactersIn: "."))
            }
            guard !pattern.isEmpty else { continue }
            if targetHost == pattern || targetHost.hasSuffix("." + pattern) {
                return rawEntry.trimmingCharacters(in: .whitespacesAndNewlines)
            }
        }
        return nil
    }
}

/// HTTP 数据获取抽象（测试注入 Mock；生产用 URLSession）。
public protocol UpdateDataFetching {
    func fetch(_ url: URL) -> Data?
}

/// 真实实现：URLSession 同步拉取（后台队列调用，带超时与 GitHub Accept 头）。
/// T85：优先使用环境变量代理（https_proxy/http_proxy/all_proxy 等），代理失败自动回退直连；
/// 所有网络/HTTP/超时异常仅记录日志并返回 nil，不抛出、不影响主业务。
public final class URLSessionUpdateFetcher: UpdateDataFetching {
    private let timeout: TimeInterval
    private let environment: [String: String]

    public init(timeout: TimeInterval = 10,
                environment: [String: String] = ProcessInfo.processInfo.environment) {
        self.timeout = timeout
        self.environment = environment
    }

    public func fetch(_ url: URL) -> Data? {
        switch UpdateProxyResolver.resolve(for: url, environment: environment) {
        case .proxy(let endpoint):
            Log.i("GitHub 请求使用代理 \(endpoint.display)：\(url.absoluteString)")
            if let data = performRequest(url, proxy: endpoint) { return data }
            Log.e("经代理请求失败，回退直连：\(url.absoluteString)")
            return performRequest(url, proxy: nil)
        case .bypassedByNoProxy(let entry):
            Log.i("GitHub 请求命中 no_proxy（\(entry)），直连：\(url.absoluteString)")
            return performRequest(url, proxy: nil)
        case .invalid(let name):
            Log.e("代理环境变量 \(name) 格式无效，忽略并直连：\(url.absoluteString)")
            return performRequest(url, proxy: nil)
        case .direct:
            return performRequest(url, proxy: nil)
        }
    }

    private func performRequest(_ url: URL, proxy: UpdateProxyEndpoint?) -> Data? {
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = timeout
        config.timeoutIntervalForResource = timeout
        config.requestCachePolicy = .reloadIgnoringLocalCacheData
        // 直连时置空字典（不走系统代理）；命中环境代理时显式配置
        config.connectionProxyDictionary = proxy?.connectionProxyDictionary ?? [:]
        let session = URLSession(configuration: config)
        defer { session.finishTasksAndInvalidate() }
        var request = URLRequest(url: url)
        request.timeoutInterval = timeout
        request.setValue("MacScreenAgent", forHTTPHeaderField: "User-Agent")
        request.setValue("application/vnd.github+json", forHTTPHeaderField: "Accept")
        let sem = DispatchSemaphore(value: 0)
        let lock = NSLock()
        var result: Data?
        var errorText: String?
        let task = session.dataTask(with: request) { data, response, error in
            lock.lock()
            if let error = error {
                errorText = error.localizedDescription
            } else if let http = response as? HTTPURLResponse,
                      !(200...299).contains(http.statusCode) {
                errorText = "HTTP \(http.statusCode)"
            } else if let data = data {
                result = data
            } else {
                errorText = "空响应"
            }
            lock.unlock()
            sem.signal()
        }
        task.resume()
        if sem.wait(timeout: .now() + timeout + 1) == .timedOut {
            task.cancel()
            Log.e("GitHub 请求超时（\(proxy?.display ?? "直连")，\(String(format: "%.1f", timeout))s）：\(url.absoluteString)")
            return nil
        }
        lock.lock(); defer { lock.unlock() }
        if let errorText = errorText {
            Log.e("GitHub 请求失败（\(proxy?.display ?? "直连")）：\(url.absoluteString) — \(errorText)")
            return nil
        }
        return result
    }
}

/// 从 GitHub 最新 Release 解析 APK 更新信息（T80 release Mac）。
public final class GitHubUpdateClient {
    private let fetcher: UpdateDataFetching
    private let latestReleaseURL: URL

    public init(fetcher: UpdateDataFetching = URLSessionUpdateFetcher(),
                latestReleaseURL: URL = GitHubReleaseParser.latestReleaseURL) {
        self.fetcher = fetcher
        self.latestReleaseURL = latestReleaseURL
    }

    /// 同步拉取最新 Release + sidecar 版本文件；任一步缺失/非法返回 nil（优雅降级）。
    public func fetchLatest() -> ApkUpdateAnnouncement? {
        Log.i("检查 GitHub 最新 Release：\(latestReleaseURL.absoluteString)")
        guard let releaseData = fetcher.fetch(latestReleaseURL) else {
            Log.e("GitHub 更新检查失败：无法获取 latest Release（网络/API 失败）")
            return nil
        }
        guard let release = GitHubReleaseParser.parseRelease(releaseData) else {
            Log.e("GitHub 更新检查失败：latest Release JSON 解析失败")
            return nil
        }
        guard let sidecar = GitHubReleaseParser.sidecarAsset(in: release) else {
            Log.e("GitHub Release \(release.tagName) 缺少 \(GitHubReleaseParser.sidecarAssetName) 资产，无法获知 APK 版本")
            return nil
        }
        guard let apk = GitHubReleaseParser.apkAsset(in: release) else {
            Log.e("GitHub Release \(release.tagName) 缺少 APK 资产")
            return nil
        }
        guard GitHubReleaseParser.isDownloadableURL(sidecar.downloadURL),
              GitHubReleaseParser.isDownloadableURL(apk.downloadURL),
              let sidecarURL = URL(string: sidecar.downloadURL) else {
            Log.e("GitHub Release \(release.tagName) 资产下载地址非法")
            return nil
        }
        guard let sidecarData = fetcher.fetch(sidecarURL) else {
            Log.e("GitHub 更新检查失败：无法获取 \(sidecar.name)")
            return nil
        }
        guard let info = FileShareServer.parseApkVersionInfo(sidecarData) else {
            Log.e("GitHub 更新检查失败：\(sidecar.name) 内容非法")
            return nil
        }
        Log.i("GitHub 最新 Release \(release.tagName)：APK \(info.versionName)（code=\(info.versionCode)）")
        return ApkUpdateAnnouncement(versionName: info.versionName,
                                     versionCode: info.versionCode,
                                     port: 0,
                                     url: apk.downloadURL)
    }
}

/// 带缓存的 GitHub 更新源：hello-ack 读取缓存并触发后台刷新，默认 10 分钟刷新一次。
public final class GitHubUpdateSource {
    public static let defaultCacheTTL: TimeInterval = 600

    private let client: GitHubUpdateClient
    private let now: () -> Date
    private let cacheTTL: TimeInterval
    private let queue = DispatchQueue(label: "macscreen.githubupdate")
    private let lock = NSLock()

    private var cached: ApkUpdateAnnouncement?
    private var lastAttempt: Date?
    private var refreshing = false

    public init(client: GitHubUpdateClient = GitHubUpdateClient(),
                now: @escaping () -> Date = Date.init,
                cacheTTL: TimeInterval = GitHubUpdateSource.defaultCacheTTL) {
        self.client = client
        self.now = now
        self.cacheTTL = cacheTTL
    }

    /// 返回当前缓存（可能为 nil），缓存过期时在后台异步刷新；不阻塞调用方。
    public func announcement() -> ApkUpdateAnnouncement? {
        lock.lock()
        let current = now()
        let stale = lastAttempt == nil || current.timeIntervalSince(lastAttempt!) >= cacheTTL
        if stale && !refreshing {
            refreshing = true
            lock.unlock()
            queue.async { [weak self] in self?.performRefresh() }
        } else {
            lock.unlock()
        }
        lock.lock()
        let result = cached
        lock.unlock()
        return result
    }

    /// 同步刷新（测试/需要立即结果的场景），更新缓存并返回结果。
    @discardableResult
    public func refreshNow() -> ApkUpdateAnnouncement? {
        lock.lock()
        refreshing = true
        lock.unlock()
        return performRefresh()
    }

    @discardableResult
    private func performRefresh() -> ApkUpdateAnnouncement? {
        let result = client.fetchLatest()
        lock.lock()
        cached = result
        lastAttempt = now()
        refreshing = false
        lock.unlock()
        if let result = result {
            Log.i("GitHub 更新源缓存已更新：\(result.versionName)（code=\(result.versionCode)）")
        } else {
            Log.e("GitHub 更新源本次未取得可用更新信息")
        }
        return result
    }
}

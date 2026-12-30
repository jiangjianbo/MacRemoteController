import Foundation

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

/// HTTP 数据获取抽象（测试注入 Mock；生产用 URLSession）。
public protocol UpdateDataFetching {
    func fetch(_ url: URL) -> Data?
}

/// 真实实现：URLSession 同步拉取（后台队列调用，带超时与 GitHub Accept 头）。
public final class URLSessionUpdateFetcher: UpdateDataFetching {
    private let timeout: TimeInterval

    public init(timeout: TimeInterval = 10) {
        self.timeout = timeout
    }

    public func fetch(_ url: URL) -> Data? {
        var request = URLRequest(url: url)
        request.timeoutInterval = timeout
        request.setValue("MacScreenAgent", forHTTPHeaderField: "User-Agent")
        request.setValue("application/vnd.github+json", forHTTPHeaderField: "Accept")
        let sem = DispatchSemaphore(value: 0)
        let lock = NSLock()
        var result: Data?
        let task = URLSession.shared.dataTask(with: request) { data, response, _ in
            lock.lock()
            if let http = response as? HTTPURLResponse,
               !(200...299).contains(http.statusCode) {
                result = nil
            } else {
                result = data
            }
            lock.unlock()
            sem.signal()
        }
        task.resume()
        if sem.wait(timeout: .now() + timeout + 1) == .timedOut {
            task.cancel()
            return nil
        }
        lock.lock(); defer { lock.unlock() }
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
        guard let releaseData = fetcher.fetch(latestReleaseURL),
              let release = GitHubReleaseParser.parseRelease(releaseData),
              let sidecar = GitHubReleaseParser.sidecarAsset(in: release),
              let apk = GitHubReleaseParser.apkAsset(in: release),
              GitHubReleaseParser.isDownloadableURL(sidecar.downloadURL),
              GitHubReleaseParser.isDownloadableURL(apk.downloadURL),
              let sidecarURL = URL(string: sidecar.downloadURL),
              let sidecarData = fetcher.fetch(sidecarURL),
              let info = FileShareServer.parseApkVersionInfo(sidecarData) else {
            return nil
        }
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
            Log.i("GitHub 最新 Release APK：\(result.versionName)（code=\(result.versionCode)）")
        } else {
            Log.i("GitHub 最新 Release 查询失败或无可用 APK 资产")
        }
        return result
    }
}

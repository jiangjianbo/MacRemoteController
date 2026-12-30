import Foundation

/// GitHub 最新 Release 的更新信息（iOS 独立检查更新，T80）。
public struct AppUpdateInfo: Equatable {
    /// release tag 版本号（如 "v0.2"）。
    public let version: String
    /// Release 页面地址（点击横幅打开）。
    public let htmlURL: String

    public init(version: String, htmlURL: String) {
        self.version = version
        self.htmlURL = htmlURL
    }
}

/// 更新检查纯逻辑（可单测）：解析 GitHub latest release JSON、语义版本比较。
public enum AppUpdateLogic {
    public static let repo = "jiangjianbo/MacRemoteController"
    public static let latestReleaseURL = URL(string: "https://api.github.com/repos/\(repo)/releases/latest")!
    public static let releasesPageURL = URL(string: "https://github.com/\(repo)/releases")!

    /// 解析 latest release JSON：`tag_name` 必填；`html_url` 缺失时回退 Release 列表页。
    public static func parseLatestRelease(_ data: Data) -> AppUpdateInfo? {
        guard let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let tag = obj["tag_name"] as? String,
              !tag.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return nil }
        let html = (obj["html_url"] as? String).flatMap { $0.isEmpty ? nil : $0 }
            ?? releasesPageURL.absoluteString
        return AppUpdateInfo(version: tag, htmlURL: html)
    }

    /// 版本号比较：去掉前导 v/V 与预发布后缀，按点分数字段逐段比较（缺段补 0）。
    /// 返回 -1（lhs 旧）/ 0（相等）/ 1（lhs 新）。
    public static func compareVersions(_ lhs: String, _ rhs: String) -> Int {
        let a = numericComponents(lhs)
        let b = numericComponents(rhs)
        let n = max(a.count, b.count)
        for i in 0..<n {
            let x = i < a.count ? a[i] : 0
            let y = i < b.count ? b[i] : 0
            if x < y { return -1 }
            if x > y { return 1 }
        }
        return 0
    }

    /// 最新版本是否比当前版本新。
    public static func isNewer(_ latest: String, than current: String) -> Bool {
        compareVersions(latest, current) > 0
    }

    /// 纯逻辑判定：release 数据有效且版本比当前新时返回更新信息，否则 nil。
    public static func update(fromReleaseData data: Data, currentVersion: String) -> AppUpdateInfo? {
        guard let info = parseLatestRelease(data),
              isNewer(info.version, than: currentVersion) else { return nil }
        return info
    }

    private static func numericComponents(_ version: String) -> [Int] {
        var s = version.trimmingCharacters(in: .whitespacesAndNewlines)
        if s.hasPrefix("v") || s.hasPrefix("V") { s.removeFirst() }
        if let cut = s.firstIndex(where: { $0 == "-" || $0 == "+" }) {
            s = String(s[..<cut])
        }
        return s.split(separator: ".").map { part in
            let digits = part.prefix { $0.isNumber }
            return Int(digits) ?? 0
        }
    }
}

/// 拉取 Release JSON 的网络抽象（单测注入 Mock）。
public protocol ReleaseFetching {
    func fetch(_ url: URL, completion: @escaping (Data?) -> Void)
}

/// 真实实现：URLSession 拉取 GitHub latest release（带超时与 Accept 头）。
public final class URLSessionReleaseFetcher: ReleaseFetching {
    public init() {}

    public func fetch(_ url: URL, completion: @escaping (Data?) -> Void) {
        var request = URLRequest(url: url)
        request.timeoutInterval = 10
        request.setValue("MacScreenClient", forHTTPHeaderField: "User-Agent")
        request.setValue("application/vnd.github+json", forHTTPHeaderField: "Accept")
        URLSession.shared.dataTask(with: request) { data, response, _ in
            if let http = response as? HTTPURLResponse,
               !(200...299).contains(http.statusCode) {
                completion(nil)
            } else {
                completion(data)
            }
        }.resume()
    }
}

/// 更新检查器：拉取 latest release → 比较版本 → 主线程回调更新信息（无更新/失败返回 nil）。
public final class AppUpdateChecker {
    private let fetcher: ReleaseFetching
    private let latestReleaseURL: URL

    public init(fetcher: ReleaseFetching = URLSessionReleaseFetcher(),
                latestReleaseURL: URL = AppUpdateLogic.latestReleaseURL) {
        self.fetcher = fetcher
        self.latestReleaseURL = latestReleaseURL
    }

    public func check(currentVersion: String, completion: @escaping (AppUpdateInfo?) -> Void) {
        fetcher.fetch(latestReleaseURL) { data in
            let info = data.flatMap {
                AppUpdateLogic.update(fromReleaseData: $0, currentVersion: currentVersion)
            }
            DispatchQueue.main.async { completion(info) }
        }
    }
}

import XCTest
@testable import CoreLogic

final class UpdateCheckTests: XCTestCase {
    func testCompareVersions() {
        XCTAssertEqual(AppUpdateLogic.compareVersions("1.0", "1.0"), 0)
        XCTAssertEqual(AppUpdateLogic.compareVersions("v1.0", "1.0"), 0)
        XCTAssertEqual(AppUpdateLogic.compareVersions("0.1", "1.0"), -1)
        XCTAssertEqual(AppUpdateLogic.compareVersions("v0.2", "0.1"), 1)
        XCTAssertEqual(AppUpdateLogic.compareVersions("1.10", "1.2"), 1, "按数字段比较而非字符串")
        XCTAssertEqual(AppUpdateLogic.compareVersions("1.2.0", "1.2"), 0, "缺段补 0")
        XCTAssertEqual(AppUpdateLogic.compareVersions("v2.0-beta", "1.9"), 1)
        XCTAssertEqual(AppUpdateLogic.compareVersions("V1.2", "1.1.9"), 1)
    }

    func testParseLatestRelease() throws {
        let json = #"{"tag_name":"v0.2","html_url":"https://github.com/jiangjianbo/MacRemoteController/releases/tag/v0.2"}"#
        let info = try XCTUnwrap(AppUpdateLogic.parseLatestRelease(Data(json.utf8)))
        XCTAssertEqual(info.version, "v0.2")
        XCTAssertEqual(info.htmlURL, "https://github.com/jiangjianbo/MacRemoteController/releases/tag/v0.2")

        let noHTML = #"{"tag_name":"v0.2"}"#
        XCTAssertEqual(AppUpdateLogic.parseLatestRelease(Data(noHTML.utf8))?.htmlURL,
                       AppUpdateLogic.releasesPageURL.absoluteString)
        XCTAssertNil(AppUpdateLogic.parseLatestRelease(Data("not-json".utf8)))
        XCTAssertNil(AppUpdateLogic.parseLatestRelease(Data(#"{"assets":[]}"#.utf8)))
        XCTAssertNil(AppUpdateLogic.parseLatestRelease(Data(#"{"tag_name":""}"#.utf8)))
    }

    func testUpdateOnlyWhenNewer() {
        let newer = Data(#"{"tag_name":"v1.1","html_url":"https://example.com/r"}"#.utf8)
        XCTAssertEqual(AppUpdateLogic.update(fromReleaseData: newer, currentVersion: "1.0")?.version, "v1.1")
        XCTAssertNil(AppUpdateLogic.update(fromReleaseData: newer, currentVersion: "1.1"))
        XCTAssertNil(AppUpdateLogic.update(fromReleaseData: newer, currentVersion: "1.2"))
        let old = Data(#"{"tag_name":"v0.1"}"#.utf8)
        XCTAssertNil(AppUpdateLogic.update(fromReleaseData: old, currentVersion: "1.0"))
    }

    func testCheckerWithMockFetcher() {
        final class MockFetcher: ReleaseFetching {
            var requested: URL?
            var data: Data?
            func fetch(_ url: URL, completion: @escaping (Data?) -> Void) {
                requested = url
                completion(data)
            }
        }
        let fetcher = MockFetcher()
        fetcher.data = Data(#"{"tag_name":"v2.0","html_url":"https://example.com/rel"}"#.utf8)
        let checker = AppUpdateChecker(fetcher: fetcher)
        let exp = expectation(description: "update")
        var result: AppUpdateInfo?
        checker.check(currentVersion: "1.0") { info in
            result = info
            exp.fulfill()
        }
        wait(for: [exp], timeout: 2)
        XCTAssertEqual(result?.version, "v2.0")
        XCTAssertEqual(result?.htmlURL, "https://example.com/rel")
        XCTAssertEqual(fetcher.requested, AppUpdateLogic.latestReleaseURL)

        // 网络失败 / 无数据 → nil
        fetcher.data = nil
        let exp2 = expectation(description: "nil")
        var result2: AppUpdateInfo? = AppUpdateInfo(version: "stale", htmlURL: "x")
        checker.check(currentVersion: "1.0") { info in
            result2 = info
            exp2.fulfill()
        }
        wait(for: [exp2], timeout: 2)
        XCTAssertNil(result2)
    }
}

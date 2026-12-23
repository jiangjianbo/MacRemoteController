import XCTest
@testable import MacScreenCore

/// T43 设备记忆：注册/签发专用令牌/撤销/信任/持久化。
final class DeviceDirectoryTests: XCTestCase {
    func testRegisterIssuesStableToken() {
        let dir = InMemoryDeviceDirectory()
        let d1 = dir.registerOrUpdate(id: "phone-1", name: "张三的手机", model: "Pixel 7",
                                      platform: "Android", host: "192.168.1.55")
        XCTAssertFalse(d1.token.isEmpty, "新设备应签发专用令牌")
        XCTAssertEqual(d1.name, "张三的手机")
        XCTAssertEqual(d1.model, "Pixel 7")

        // 重连更新：token/trusted/firstSeen 保留，lastSeen/lastHost 刷新
        dir.setTrusted(id: "phone-1", trusted: true)
        sleep(0) // 同毫秒内 firstSeen/lastSeen 可比
        let d2 = dir.registerOrUpdate(id: "phone-1", name: "改名了", model: "Pixel 7",
                                      platform: "Android", host: "192.168.1.66")
        XCTAssertEqual(d2.token, d1.token, "重连不得换发令牌")
        XCTAssertTrue(d2.trusted, "信任标记应保留")
        XCTAssertEqual(d2.name, "改名了")
        XCTAssertEqual(d2.lastHost, "192.168.1.66")
        XCTAssertEqual(dir.all().count, 1)
    }

    func testLookupByTokenAndRemove() {
        let dir = InMemoryDeviceDirectory()
        let d = dir.registerOrUpdate(id: "p1", name: "a", model: "", platform: "", host: "h")
        XCTAssertEqual(dir.device(forToken: d.token)?.id, "p1")
        XCTAssertEqual(dir.device(id: "p1")?.id, "p1")
        XCTAssertNil(dir.device(forToken: "不存在"))

        XCTAssertTrue(dir.remove(id: "p1"))
        XCTAssertNil(dir.device(forToken: d.token), "删除即撤销令牌")
        XCTAssertFalse(dir.remove(id: "p1"), "重复删除返回 false")
    }

    func testUserDefaultsPersistenceRoundTrip() throws {
        let suite = "devdir-\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suite)!
        defer { defaults.removePersistentDomain(forName: suite) }
        let dir = UserDefaultsDeviceDirectory(defaults: defaults)
        let d = dir.registerOrUpdate(id: "p1", name: "李四的 iPhone", model: "iPhone15,3",
                                     platform: "iOS", host: "192.168.1.7")
        dir.setTrusted(id: "p1", trusted: true)

        // 用同一 suite 重建实例（模拟 Mac 重启）
        let dir2 = UserDefaultsDeviceDirectory(defaults: defaults)
        let loaded = dir2.device(id: "p1")
        XCTAssertNotNil(loaded)
        XCTAssertEqual(loaded?.token, d.token)
        XCTAssertEqual(loaded?.name, "李四的 iPhone")
        XCTAssertEqual(loaded?.model, "iPhone15,3")
        XCTAssertEqual(loaded?.trusted, true)
        XCTAssertEqual(loaded?.lastHost, "192.168.1.7")
    }

    func testMacModelReaderReturnsSomething() {
        // 本机必然有 hw.model；仅验证不崩溃非空（CI macos runner 同样有值）
        XCTAssertFalse(MacModelReader.model().isEmpty)
    }

    /// T43 令牌时效：tokenExpired 边界 + renewToken 续期 + 双实现行为一致。
    func testTokenExpiryAndRenew() {
        func makeFreshDefaults() -> UserDefaults {
            let suite = "devdir-exp-\(UUID().uuidString)"
            let d = UserDefaults(suiteName: suite)!
            return d
        }
        let now = Date()
        let d = PairedDevice(id: "d1", name: "n", token: "tok", firstSeen: now, lastSeen: now)
        XCTAssertFalse(d.tokenExpired(now: now.addingTimeInterval(7 * 3600)), "TTL(8h) 内未过期")
        XCTAssertTrue(d.tokenExpired(now: now.addingTimeInterval(9 * 3600)), "TTL(8h) 外过期")
        XCTAssertEqual(d.tokenExpired(now: now), false, "签发时刻未过期")

        let dirs: [DeviceDirectory] = [InMemoryDeviceDirectory(),
                                       UserDefaultsDeviceDirectory(defaults: makeFreshDefaults())]
        for dir in dirs {
            dir.registerOrUpdate(id: "d2", name: "n", model: "", platform: "", host: "h")
            let stale = dir.renewToken(id: "d2", at: now.addingTimeInterval(-9 * 3600))
            XCTAssertEqual(stale?.lastToken, stale?.token, "续期保存上次令牌")
            XCTAssertTrue(stale!.tokenExpired(now: now), "拨回历史时间应过期")

            let fresh = dir.renewToken(id: "d2", at: now)
            XCTAssertFalse(fresh!.tokenExpired(now: now), "续期后重新生效")
            XCTAssertNil(dir.renewToken(id: "ghost", at: now), "未知 id 返回 nil")
        }
    }

    /// T43 老数据兼容：缺 lastToken/tokenIssuedAt 的旧 JSON 解码回退（lastToken=token，生效时间=firstSeen）。
    func testDecodingLegacyPairedDeviceJSON() throws {
        let legacy = """
        [{"id":"d3","name":"n","model":"","platform":"","token":"tok-legacy",
          "trusted":true,"firstSeen":1000000000,"lastSeen":1000000001,"lastHost":"h"}]
        """
        let data = legacy.data(using: .utf8)!
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .secondsSince1970
        let devices = try decoder.decode([PairedDevice].self, from: data)
        XCTAssertEqual(devices.count, 1)
        XCTAssertEqual(devices[0].lastToken, "tok-legacy", "老数据 lastToken 回退为 token")
        XCTAssertEqual(devices[0].tokenIssuedAt, devices[0].firstSeen, "生效时间回退为首次配对时间")
    }

    /// T44 三端互操作向量（CryptoKit 参考实现生成；Android/iOS 同断言）。
    func testCrossImplementationVector() {
        let json = #"{"op":"hello","token":"x","deviceId":"d1"}"#
        let key = String(repeating: "a", count: 64)
        let nonce = String(repeating: "0", count: 24)
        let combined = "AAAAAAAAAAAAAAAAyo9qRI6HDUt27imRwUtkzKojyH2e/lvkXb175LpkGXqhWwolSwiX+qFQoj9IP9brzZ+UQ498HTiLvQ=="

        // 解密方向：能解开向量密文
        let envelope: [String: Any] = ["op": "hello", "enc": "v1", "data": combined]
        let inner = HelloCipher.open(envelope, pairKey: key)
        XCTAssertEqual(inner?["token"] as? String, "x")
        XCTAssertEqual(inner?["deviceId"] as? String, "d1")

        // 加密方向：同字符串同 nonce 输出一致
        let sealed = HelloCipher.sealJSONString(String(json), pairKey: key, nonceHex: nonce)!
        XCTAssertEqual(sealed["data"] as? String, combined)
    }
}

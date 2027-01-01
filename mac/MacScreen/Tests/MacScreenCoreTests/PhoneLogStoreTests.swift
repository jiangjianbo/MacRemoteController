import XCTest
@testable import MacScreenCore

final class PhoneLogStoreTests: XCTestCase {
    var settings: InMemorySettingsStore!
    var windows: MockWindowService!
    var injector: MockInputInjector!
    var capture: CaptureController!
    var store: InMemoryPhoneLogStore!
    var router: CommandRouter!

    override func setUp() {
        super.setUp()
        settings = InMemorySettingsStore()
        settings.captureEnabled = false
        windows = MockWindowService()
        injector = MockInputInjector()
        capture = CaptureController(settings: settings, config: LaunchConfig())
        store = InMemoryPhoneLogStore()
        router = CommandRouter(windowService: windows, injector: injector, capture: capture,
                               settings: settings, serverName: "TestMac", echoInputs: true,
                               phoneLogStore: store)
    }

    private func req(_ op: String, _ extra: [String: Any] = [:], id: Int = 1) -> Request {
        var dict: [String: Any] = ["op": op, "id": id]
        for (k, v) in extra { dict[k] = v }
        return Request(dict: dict)!
    }

    /// 走真实握手（T44 信封）构造已鉴权会话，使 session.deviceName/deviceId 就位。
    private func activeSession(deviceName: String = "红米 K80",
                               deviceId: String? = "abcdef1234567890") -> Session {
        let tokenStore = InMemoryTokenStore(token: "goodtoken")
        let conn = FakeConnection()
        conn.peerAddress = "192.168.1.55:5000"
        let s = Session(connection: conn,
                        tokenStore: tokenStore,
                        lanGuard: LANGuard(provider: { LocalInterfaces(
                            v4: [IPv4Subnet(address: "192.168.1.10", prefix: 24)!],
                            v6Prefixes: []) }),
                        router: router,
                        registry: SessionRegistry())
        s.start()
        var hello: [String: Any] = ["op": "hello", "token": "goodtoken", "deviceName": deviceName]
        if let did = deviceId { hello["deviceId"] = did }
        let envelope = HelloCipher.seal(hello, pairKey: tokenStore.pairKey)!
        conn.simulateInbound(ProtocolFrame.json(envelope)!.encoded())
        let exp = expectation(description: "hello")
        s.queue.async { exp.fulfill() }
        wait(for: [exp], timeout: 2)
        return s
    }

    // MARK: 路由

    func testUploadLogRoutesToStoreAndEchoesBytes() {
        let events = router.handle(req("upload-log", ["text": "line1\nline2"]),
                                   session: activeSession())
        XCTAssertEqual(events.first?.dict["op"] as? String, "ok")
        XCTAssertEqual(events.first?.dict["action"] as? String, "upload-log")
        XCTAssertEqual((events.first?.dict["echo"] as? [String: Any])?["bytes"] as? Int,
                       "line1\nline2".utf8.count)
        XCTAssertEqual(store.entries.count, 1)
        XCTAssertEqual(store.entries[0].deviceName, "红米 K80")
        XCTAssertEqual(store.entries[0].deviceId, "abcdef1234567890")
        XCTAssertEqual(store.entries[0].text, "line1\nline2")
    }

    func testUploadLogWithoutTextIsBadRequest() {
        let events = router.handle(req("upload-log"), session: activeSession())
        XCTAssertEqual(events.first?.dict["code"] as? String, "bad-request")
        XCTAssertTrue(store.entries.isEmpty)
    }

    func testUploadLogOversizedBatchRejected() {
        let big = String(repeating: "x", count: CommandRouter.maxUploadLogBytes + 1)
        let events = router.handle(req("upload-log", ["text": big]), session: activeSession())
        XCTAssertEqual(events.first?.dict["code"] as? String, "bad-request")
        XCTAssertTrue(store.entries.isEmpty)
    }

    func testUploadLogWithoutStoreDisabled() {
        let bare = CommandRouter(windowService: windows, injector: injector, capture: capture,
                                 settings: settings, serverName: "TestMac")
        let events = bare.handle(req("upload-log", ["text": "x"]), session: activeSession())
        XCTAssertEqual(events.first?.dict["code"] as? String, "log-upload-disabled")
    }

    // MARK: 文件落盘

    func testFileNameSanitizesAndSuffixesDeviceId() {
        XCTAssertEqual(FilePhoneLogStore.fileName(deviceName: "红米 K80", deviceId: "abcdef1234567890"),
                       "红米_K80-abcdef12.log")
        XCTAssertEqual(FilePhoneLogStore.fileName(deviceName: "a/b:c", deviceId: nil), "a_b_c.log")
        XCTAssertEqual(FilePhoneLogStore.fileName(deviceName: "///", deviceId: nil), "phone.log")
    }

    func testStampedLineNormalizesNewlinesAndStampsHead() {
        let f = DateFormatter()
        f.dateFormat = "yyyy-MM-dd HH:mm:ss"
        let date = Date(timeIntervalSince1970: 0)
        let line = FilePhoneLogStore.stampedLine(deviceName: "P", at: date, text: "a\r\nb\r", formatter: f)
        XCTAssertTrue(line.hasPrefix("[\(f.string(from: date))][P] a\nb"), "首行带戳+换行归一；实际：\(line)")
    }

    func testFileStoreAppendsStampedBatches() throws {
        let dir = FileManager.default.temporaryDirectory
            .appendingPathComponent("phone-log-tests-\(UUID().uuidString)", isDirectory: true)
        defer { try? FileManager.default.removeItem(at: dir) }
        let f = DateFormatter()
        f.dateFormat = "yyyy-MM-dd HH:mm:ss"
        var fixed = Date(timeIntervalSince1970: 0)
        let fsStore = FilePhoneLogStore(directory: dir, now: { fixed })
        fsStore.append(deviceName: "P1", deviceId: "dev-11111111", text: "first")
        fixed = Date(timeIntervalSince1970: 60)
        fsStore.append(deviceName: "P1", deviceId: "dev-11111111", text: "second\nthird")

        let file = dir.appendingPathComponent("P1-dev-1111.log")
        let content = try String(contentsOf: file, encoding: .utf8)
        XCTAssertTrue(content.contains("[\(f.string(from: Date(timeIntervalSince1970: 0)))][P1] first"), "实际：\(content)")
        XCTAssertTrue(content.contains("[\(f.string(from: Date(timeIntervalSince1970: 60)))][P1] second\nthird"), "实际：\(content)")
        // 同目录不同设备各落各的文件
        fsStore.append(deviceName: "P2", deviceId: "dev-22222222", text: "other")
        XCTAssertTrue(FileManager.default.fileExists(atPath: dir.appendingPathComponent("P2-dev-2222.log").path))
    }

    func testFileStoreRotatesOverLimit() throws {
        let dir = FileManager.default.temporaryDirectory
            .appendingPathComponent("phone-log-tests-\(UUID().uuidString)", isDirectory: true)
        defer { try? FileManager.default.removeItem(at: dir) }
        let fsStore = FilePhoneLogStore(directory: dir, maxBytes: 64)
        fsStore.append(deviceName: "P", deviceId: nil, text: String(repeating: "a", count: 40))
        fsStore.append(deviceName: "P", deviceId: nil, text: String(repeating: "b", count: 40))

        let file = dir.appendingPathComponent("P.log")
        let old = dir.appendingPathComponent("P.log.old")
        XCTAssertTrue(FileManager.default.fileExists(atPath: old.path), "超限后应轮转出 .old")
        let newContent = try String(contentsOf: file, encoding: .utf8)
        XCTAssertTrue(newContent.contains("bbbb"), "新文件应是第二批内容；实际：\(newContent)")
        XCTAssertFalse(newContent.contains("aaaa"), "旧内容应已挪走；实际：\(newContent)")
    }

    /// T87：复用句柄跨轮转：连续多批写入、两轮轮转都能正确关闭旧句柄并重建新文件。
    func testFileStoreReopenAfterRepeatedRotations() throws {
        let dir = FileManager.default.temporaryDirectory
            .appendingPathComponent("phone-log-tests-\(UUID().uuidString)", isDirectory: true)
        defer { try? FileManager.default.removeItem(at: dir) }
        let fsStore = FilePhoneLogStore(directory: dir, maxBytes: 70)
        // 单批约 33B：a+b=66 不轮转，+c=99 超限轮转；d 写入新文件，+e 再次轮转
        fsStore.append(deviceName: "P", deviceId: nil, text: "batch-a")
        fsStore.append(deviceName: "P", deviceId: nil, text: "batch-b")
        let file = dir.appendingPathComponent("P.log")
        XCTAssertTrue(try String(contentsOf: file, encoding: .utf8).contains("batch-a"))
        fsStore.append(deviceName: "P", deviceId: nil, text: "batch-c")
        let old1 = dir.appendingPathComponent("P.log.old")
        let afterFirstRotate = try String(contentsOf: file, encoding: .utf8)
        XCTAssertTrue(afterFirstRotate.contains("batch-c"))
        XCTAssertFalse(afterFirstRotate.contains("batch-a"))
        XCTAssertTrue(try String(contentsOf: old1, encoding: .utf8).contains("batch-a"))

        fsStore.append(deviceName: "P", deviceId: nil, text: "batch-d")
        fsStore.append(deviceName: "P", deviceId: nil, text: "batch-e")
        let afterSecondRotate = try String(contentsOf: file, encoding: .utf8)
        XCTAssertTrue(afterSecondRotate.contains("batch-e"), "第二轮轮转后应重开新文件继续写")
        XCTAssertFalse(afterSecondRotate.contains("batch-c"))
        let old2 = try String(contentsOf: old1, encoding: .utf8)
        XCTAssertTrue(old2.contains("batch-c") && old2.contains("batch-d"), "轮转件应覆盖为最近一轮内容；实际：\(old2)")
        XCTAssertFalse(old2.contains("batch-a"))
    }

    /// T87：目录已有同名日志时按磁盘现有大小判断是否轮转（缓存未命中走文件属性）。
    func testFileStoreCountsPreexistingFileSize() throws {
        let dir = FileManager.default.temporaryDirectory
            .appendingPathComponent("phone-log-tests-\(UUID().uuidString)", isDirectory: true)
        defer { try? FileManager.default.removeItem(at: dir) }
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let file = dir.appendingPathComponent("P.log")
        try String(repeating: "x", count: 100).write(to: file, atomically: true, encoding: .utf8)

        let fsStore = FilePhoneLogStore(directory: dir, maxBytes: 120)
        fsStore.append(deviceName: "P", deviceId: nil, text: "new-batch")
        let old = dir.appendingPathComponent("P.log.old")
        XCTAssertTrue(FileManager.default.fileExists(atPath: old.path), "旧文件 100B + 新批超限应轮转")
        let content = try String(contentsOf: file, encoding: .utf8)
        XCTAssertTrue(content.contains("new-batch"))
        XCTAssertFalse(content.contains("xxxx"))
    }
}

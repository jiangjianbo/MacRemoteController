import XCTest
@testable import MacScreenCore

/// T87：统一日志异步落盘、时间格式复用、flush 顺序与 setup 切换文件语义。
final class LogTests: XCTestCase {
    private var dir: URL!

    override func setUp() {
        super.setUp()
        dir = FileManager.default.temporaryDirectory
            .appendingPathComponent("macscreen-log-tests-\(UUID().uuidString)", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
    }

    override func tearDown() {
        try? FileManager.default.removeItem(at: dir)
        dir = nil
        super.tearDown()
    }

    func testAsyncWritesFormattedAndOrderedAfterFlush() throws {
        let log = Log()
        let file = dir.appendingPathComponent("agent.log")
        log.setup(file: file.path)
        log.info("first")
        log.error("second")
        log.debug("third")
        // 队列异步执行：flush 之前可能尚未落盘，flush 之后必须完整按序可见
        log.flush()

        let content = try String(contentsOf: file, encoding: .utf8)
        let lines = content.split(separator: "\n").map(String.init)
        XCTAssertEqual(lines.count, 3)
        let pattern = #"^\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d{3} \[(INFO|ERROR|DEBUG)\] .+$"#
        for line in lines {
            XCTAssertNotNil(line.range(of: pattern, options: .regularExpression), "格式不对：\(line)")
        }
        XCTAssertTrue(lines[0].hasSuffix("[INFO] first"))
        XCTAssertTrue(lines[1].hasSuffix("[ERROR] second"))
        XCTAssertTrue(lines[2].hasSuffix("[DEBUG] third"))
    }

    func testSetupSwitchesFilesAfterDrainingQueuedWritesAndAppends() throws {
        let log = Log()
        let f1 = dir.appendingPathComponent("a.log")
        let f2 = dir.appendingPathComponent("b.log")
        try "existing-line\n".write(to: f1, atomically: true, encoding: .utf8)

        log.setup(file: f1.path)
        log.info("one")
        // setup 同步屏障：先前排队的 one 必须先落到 a.log，然后才切到 b.log
        log.setup(file: f2.path)
        log.info("two")
        log.flush()

        let c1 = try String(contentsOf: f1, encoding: .utf8)
        let c2 = try String(contentsOf: f2, encoding: .utf8)
        XCTAssertTrue(c1.contains("existing-line"), "append 模式不得覆写旧日志")
        XCTAssertTrue(c1.contains("[INFO] one"))
        XCTAssertFalse(c1.contains("[INFO] two"))
        XCTAssertTrue(c2.contains("[INFO] two"))
        XCTAssertFalse(c2.contains("[INFO] one"))
    }

    func testConcurrentWritesAllLandedWithoutLoss() throws {
        let log = Log()
        let file = dir.appendingPathComponent("concurrent.log")
        log.setup(file: file.path)
        DispatchQueue.concurrentPerform(iterations: 100) { i in
            log.info("msg-\(i)")
        }
        log.flush()
        let content = try String(contentsOf: file, encoding: .utf8)
        let lines = content.split(separator: "\n").map(String.init)
        XCTAssertEqual(lines.count, 100)
        for i in 0..<100 {
            XCTAssertTrue(content.contains("[INFO] msg-\(i)\n"), "缺少 msg-\(i)")
        }
    }
}

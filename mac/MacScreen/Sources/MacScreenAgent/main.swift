import Foundation
import AppKit
import MacScreenCore

// MARK: - 菜单栏控制器（UI 模式：菜单栏常驻，无 Dock 图标）

public final class MenuBarController: NSObject, NSApplicationDelegate, NSMenuDelegate {
    let runtime: AgentRuntime
    var statusItem: NSStatusItem?
    var qrWindow: NSWindow?
    var shareWindow: NSWindow?
    var captureToggleItem: NSMenuItem?
    var loginToggleItem: NSMenuItem?
    var statusLineItem: NSMenuItem?
    var preventSleepToggleItem: NSMenuItem?
    var sleepDurationMenu: NSMenu?
    let sleepDurationOptions = [0, 5, 15, 30, 60, 120]

    public init(runtime: AgentRuntime) {
        self.runtime = runtime
        super.init()
    }

    public func applicationDidFinishLaunching(_ notification: Notification) {
        NSApp.setActivationPolicy(.accessory) // 菜单栏应用：后台常驻
        runtime.start()
        buildMenu()
        Log.i("UI 模式启动完成")
    }

    public func applicationShouldTerminateAfterLastWindowClosed(_ sender: NSApplication) -> Bool {
        false
    }

    // MARK: 菜单

    func buildMenu() {
        let item = NSStatusBar.system.statusItem(withLength: NSStatusItem.variableLength)
        item.button?.title = "🖥"
        let menu = NSMenu()
        menu.delegate = self
        menu.addItem(withTitle: "LAN-Mac-Controller 投屏服务", action: nil, keyEquivalent: "")
        let statusLine = NSMenuItem(title: "状态：运行中", action: nil, keyEquivalent: "")
        statusLine.isEnabled = false
        menu.addItem(statusLine)
        statusLineItem = statusLine
        menu.addItem(.separator())

        menu.addItem(self.menuItem("配对二维码…", action: #selector(showQRWindow)))
        menu.addItem(self.menuItem("手机扫码下载 APK…", action: #selector(showDownloadQR)))
        menu.addItem(self.menuItem("配对设备…", action: #selector(showDevices)))
        captureToggleItem = menuItem(captureToggleTitle(), action: #selector(toggleCapture))
        menu.addItem(captureToggleItem!)
        loginToggleItem = menuItem(loginToggleTitle(), action: #selector(toggleLoginItem))
        menu.addItem(loginToggleItem!)
        // T78：防休眠开关 + 断开后保持时长子菜单
        preventSleepToggleItem = menuItem("连接时防止 Mac 休眠", action: #selector(togglePreventSleep))
        menu.addItem(preventSleepToggleItem!)
        let durationRoot = NSMenuItem(title: "断开后保持防休眠", action: nil, keyEquivalent: "")
        let durationMenu = NSMenu(title: "断开后保持防休眠")
        for minutes in sleepDurationOptions {
            let item = NSMenuItem(title: sleepDurationTitle(minutes),
                                  action: #selector(selectSleepDuration(_:)),
                                  keyEquivalent: "")
            item.target = self
            item.representedObject = minutes
            durationMenu.addItem(item)
        }
        durationRoot.submenu = durationMenu
        sleepDurationMenu = durationMenu
        menu.addItem(durationRoot)
        menu.addItem(.separator())
        menu.addItem(menuItem("打开日志目录", action: #selector(openLogs)))
        menu.addItem(menuItem("退出", action: #selector(quit)))
        item.menu = menu
        statusItem = item
    }

    func menuItem(_ title: String, action: Selector) -> NSMenuItem {
        let item = NSMenuItem(title: title, action: action, keyEquivalent: "")
        item.target = self
        return item
    }

    public func menuNeedsUpdate(_ menu: NSMenu) {
        statusLineItem?.title = "状态：运行中，已连接 \(runtime.registry.count()) 台设备"
        captureToggleItem?.title = captureToggleTitle()
        loginToggleItem?.title = loginToggleTitle()
        let sleepOn = runtime.settings.preventSleepEnabled
        preventSleepToggleItem?.state = sleepOn ? .on : .off
        preventSleepToggleItem?.title = "连接时防止 Mac 休眠" + (sleepOn ? "（已开启）" : "（已关闭）")
        let currentMinutes = runtime.settings.sleepPreventMinutes
        sleepDurationMenu?.items.forEach { item in
            let minutes = item.representedObject as? Int ?? -1
            item.state = (minutes == currentMinutes) ? .on : .off
            item.isEnabled = sleepOn
        }
    }

    func sleepDurationTitle(_ minutes: Int) -> String {
        minutes <= 0 ? "立即释放" : "\(minutes) 分钟"
    }

    func captureToggleTitle() -> String {
        runtime.settings.captureEnabled ? "暂停投屏" : "继续投屏"
    }

    func loginToggleTitle() -> String {
        runtime.loginItem.isEnabled() ? "关闭开机启动" : "开机自动启动"
    }

    // MARK: 动作

    @objc func toggleCapture() {
        runtime.settings.captureEnabled.toggle()
        // 统一走订阅者门控重算：暂停则立即停；继续则仅当有订阅者时恢复
        runtime.capture.refresh()
    }

    @objc func togglePreventSleep() {
        runtime.setPreventSleepEnabled(!runtime.settings.preventSleepEnabled)
        Log.i("防休眠开关 → \(runtime.settings.preventSleepEnabled ? "开" : "关")")
    }

    @objc func selectSleepDuration(_ sender: NSMenuItem) {
        guard let minutes = sender.representedObject as? Int else { return }
        runtime.setSleepPreventMinutes(minutes)
        Log.i("断开后保持防休眠 → \(minutes) 分钟")
    }

    @objc func toggleLoginItem() {
        do {
            if runtime.loginItem.isEnabled() {
                runtime.loginItem.disable()
                runtime.settings.loginItemEnabled = false
            } else {
                try runtime.loginItem.enable()
                runtime.settings.loginItemEnabled = true
            }
        } catch {
            Log.e("开机启动设置失败：\(error)")
        }
    }

    @objc func openLogs() {
        let dir: String
        if let path = Log.shared.path, !path.isEmpty {
            dir = (path as NSString).deletingLastPathComponent
        } else if let configPath = runtime.config.logFile, !configPath.isEmpty {
            dir = (configPath as NSString).deletingLastPathComponent
        } else {
            dir = (FileManager.default.homeDirectoryForCurrentUser.path as NSString)
                .appendingPathComponent("Library/Logs/LAN-Mac-Controller")
        }
        NSWorkspace.shared.open(URL(fileURLWithPath: dir))
    }

    @objc func quit() {
        runtime.stop()
        NSApp.terminate(nil)
    }

    // MARK: 配对二维码窗口

    @objc func showQRWindow() {
        let info = runtime.connectionInfo()
        guard let qrCG = QRCodeService.qrImage(content: info.qrContent, sizePx: 320) else {
            Log.e("二维码生成失败")
            return
        }
        let window = qrWindow ?? makeQRWindow()
        qrWindow = window

        let imageView = window.contentView?.subviews.compactMap { $0 as? NSImageView }.first
        let textField = window.contentView?.subviews.compactMap { $0 as? NSTextField }.first
        imageView?.image = NSImage(cgImage: qrCG, size: NSSize(width: 320, height: 320))
        textField?.stringValue = """
        用手机 App 扫码配对，或手动输入：
        地址 \(info.host):\(info.port)  令牌 \(info.token)
        """
        window.center()
        window.makeKeyAndOrderFront(nil)
        NSApp.activate(ignoringOtherApps: true)
    }

    func makeQRWindow() -> NSWindow {
        let window = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 380, height: 460),
                              styleMask: [.titled, .closable],
                              backing: .buffered, defer: false)
        window.title = "LAN-Mac-Controller 配对"
        let container = NSView(frame: NSRect(x: 0, y: 0, width: 380, height: 460))

        let imageView = NSImageView(frame: NSRect(x: 30, y: 120, width: 320, height: 320))
        imageView.imageScaling = .scaleProportionallyUpOrDown
        let label = NSTextField(wrappingLabelWithString: "")
        label.frame = NSRect(x: 20, y: 16, width: 340, height: 96)
        label.alignment = .center
        label.isEditable = false
        container.addSubview(imageView)
        container.addSubview(label)
        window.contentView = container
        window.isReleasedWhenClosed = false
        return window
    }

    // MARK: 配对设备列表（T43 设备记忆：查看/删除/信任）

    private var devicesWindow: NSWindow?
    private var devicesTableView: NSTableView?
    private var trustedHeaderItem: NSMenuItem?

    @objc func showDevices() {
        let window = devicesWindow ?? makeDevicesWindow()
        devicesWindow = window
        reloadDevicesTable()
        window.center()
        window.makeKeyAndOrderFront(nil)
        NSApp.activate(ignoringOtherApps: true)
    }

    private func makeDevicesWindow() -> NSWindow {
        let window = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 620, height: 380),
                              styleMask: [.titled, .closable],
                              backing: .buffered, defer: false)
        window.title = "配对设备"
        let container = NSView(frame: NSRect(x: 0, y: 0, width: 620, height: 380))

        // 说明行
        let hint = NSTextField(wrappingLabelWithString:"")
        hint.frame = NSRect(x: 20, y: 330, width: 580, height: 36)
        hint.isEditable = false
        hint.stringValue = "扫码配对成功的手机会记录在这里。删除后该手机需重新扫码才能连接；"
            + "信任标记用于标识常用设备。"
        container.addSubview(hint)

        // 设备表
        let table = NSTableView()
        table.headerView = NSTableHeaderView(frame: NSRect(x: 0, y: 0, width: 580, height: 24))
        let colDevice = NSTableColumn(identifier: NSUserInterfaceItemIdentifier("device"))
        colDevice.title = "设备"
        colDevice.width = 240
        let colLast = NSTableColumn(identifier: NSUserInterfaceItemIdentifier("last"))
        colLast.title = "上次连接"
        colLast.width = 250
        let colTrust = NSTableColumn(identifier: NSUserInterfaceItemIdentifier("trust"))
        colTrust.title = "信任"
        colTrust.width = 80
        table.addTableColumn(colDevice)
        table.addTableColumn(colLast)
        table.addTableColumn(colTrust)
        table.usesAlternatingRowBackgroundColors = true
        table.allowsColumnReordering = false
        table.rowHeight = 28
        let scroll = NSScrollView(frame: NSRect(x: 20, y: 88, width: 580, height: 236))
        scroll.hasVerticalScroller = true
        scroll.documentView = table
        container.addSubview(scroll)

        // 操作按钮
        let trustBtn = NSButton(title: "信任/取消信任", target: self, action: #selector(toggleDeviceTrust))
        trustBtn.frame = NSRect(x: 20, y: 36, width: 140, height: 32)
        let deleteBtn = NSButton(title: "删除", target: self, action: #selector(deleteDevice))
        deleteBtn.frame = NSRect(x: 170, y: 36, width: 100, height: 32)
        let refreshBtn = NSButton(title: "刷新", target: self, action: #selector(reloadDevicesTable))
        refreshBtn.frame = NSRect(x: 500, y: 36, width: 100, height: 32)
        container.addSubview(trustBtn)
        container.addSubview(deleteBtn)
        container.addSubview(refreshBtn)

        table.dataSource = self
        table.delegate = self
        devicesTableView = table
        window.contentView = container
        window.isReleasedWhenClosed = false
        return window
    }

    /// 当前目录快照（表数据源与按钮操作共用同一份，避免竞态错位）。
    private var devicesSnapshot: [PairedDevice] = []

    @objc func reloadDevicesTable() {
        devicesSnapshot = runtime.devices.all()
        devicesTableView?.reloadData()
    }

    private var selectedDevice: PairedDevice? {
        guard let table = devicesTableView, table.selectedRow >= 0,
              table.selectedRow < devicesSnapshot.count else { return nil }
        return devicesSnapshot[table.selectedRow]
    }

    @objc func toggleDeviceTrust() {
        guard let d = selectedDevice else { return }
        runtime.devices.setTrusted(id: d.id, trusted: !d.trusted)
        Log.i("设备 \(d.name) 信任标记 → \(!d.trusted)")
        reloadDevicesTable()
    }

    @objc func deleteDevice() {
        guard let d = selectedDevice else { return }
        let alert = NSAlert()
        alert.messageText = "删除设备 \(d.name)？"
        alert.informativeText = "删除后该手机的专用令牌被撤销，需重新扫码配对才能连接。"
        alert.addButton(withTitle: "删除")
        alert.addButton(withTitle: "取消")
        if alert.runModal() == .alertFirstButtonReturn {
            runtime.devices.remove(id: d.id)
            Log.i("已删除配对设备：\(d.name)（令牌已撤销）")
            reloadDevicesTable()
        }
    }

    // MARK: 手机扫码下载（HTTP 文件分享）

    @objc func showDownloadQR() {
        // 未设置文件时先尝试默认构建产物 APK；找不到则打开空状态窗口，由用户手动选文件
        if runtime.fileShare?.currentFile == nil {
            runtime.resolveAndSetDefaultShareFile()
        }
        showShareWindow()
    }

    @objc func chooseShareFile() {
        let panel = NSOpenPanel()
        panel.canChooseFiles = true
        panel.canChooseDirectories = false
        panel.allowsMultipleSelection = false
        panel.message = "选择要分享给手机的文件（任意类型，手机扫码后浏览器下载）"
        guard panel.runModal() == .OK, let url = panel.url else { return }
        guard runtime.setShareFile(url) != nil else {
            let alert = NSAlert()
            alert.messageText = "无法分享该文件"
            alert.informativeText = "文件不可读或不存在：\(url.path)"
            alert.runModal()
            return
        }
        showShareWindow()
    }

    private func showShareWindow() {
        let window = shareWindow ?? makeShareWindow()
        shareWindow = window
        let imageView = window.contentView?.subviews.compactMap { $0 as? NSImageView }.first
        let textField = window.contentView?.subviews.compactMap { $0 as? NSTextField }.first
        if let shareURL = runtime.shareURLString,
           let file = runtime.fileShare?.currentFile {
            let sizeText = ByteCountFormatter.string(
                fromByteCount: Int64(runtime.fileShare?.currentFileSize ?? 0), countStyle: .file)
            let modifiedText = FileShareServer.modificationText(for: file)
            if let qrCG = QRCodeService.qrImage(content: shareURL, sizePx: 320) {
                imageView?.image = NSImage(cgImage: qrCG, size: NSSize(width: 320, height: 320))
            } else {
                Log.e("二维码生成失败")
            }
            textField?.stringValue = """
            \(file.lastPathComponent)（\(sizeText)）
            最后修改：\(modifiedText)
            手机扫码后浏览器将开始下载：
            \(shareURL)
            注意：同网段设备均可下载该文件。
            """
        } else {
            imageView?.image = nil
            textField?.stringValue = """
            尚未选择要分享的文件。
            点下方「选择文件…」选择任意文件（如构建好的 APK），
            选择后这里会显示下载二维码。
            """
        }
        window.center()
        window.makeKeyAndOrderFront(nil)
        NSApp.activate(ignoringOtherApps: true)
    }

    private func makeShareWindow() -> NSWindow {
        let window = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 380, height: 560),
                              styleMask: [.titled, .closable],
                              backing: .buffered, defer: false)
        window.title = "手机下载"
        let container = NSView(frame: NSRect(x: 0, y: 0, width: 380, height: 560))
        let imageView = NSImageView(frame: NSRect(x: 30, y: 210, width: 320, height: 320))
        imageView.imageScaling = .scaleProportionallyUpOrDown
        let label = NSTextField(wrappingLabelWithString: "")
        label.frame = NSRect(x: 20, y: 76, width: 340, height: 126)
        label.alignment = .center
        label.isEditable = false
        let chooseButton = NSButton(title: "选择文件…", target: self, action: #selector(chooseShareFile))
        chooseButton.bezelStyle = .rounded
        chooseButton.frame = NSRect(x: 115, y: 24, width: 150, height: 36)
        container.addSubview(imageView)
        container.addSubview(label)
        container.addSubview(chooseButton)
        window.contentView = container
        window.isReleasedWhenClosed = false
        return window
    }
}

// MARK: - 设备表数据源/代理（T43）

extension MenuBarController: NSTableViewDataSource, NSTableViewDelegate {
    public func numberOfRows(in tableView: NSTableView) -> Int { devicesSnapshot.count }

    public func tableView(_ tableView: NSTableView, viewFor tableColumn: NSTableColumn?, row: Int) -> NSView? {
        guard row < devicesSnapshot.count else { return nil }
        let d = devicesSnapshot[row]
        let cell = tableView.makeView(withIdentifier: NSUserInterfaceItemIdentifier("cell"),
                                      owner: nil) as? NSTextField
            ?? NSTextField(labelWithString: "")
        cell.identifier = NSUserInterfaceItemIdentifier("cell")
        cell.lineBreakMode = .byTruncatingTail
        switch tableColumn?.identifier.rawValue {
        case "device":
            let model = d.model.isEmpty ? "未知型号" : d.model
            let os = d.platform.isEmpty ? "" : " · \(d.platform)"
            let mark = d.trusted ? "✓ " : ""
            cell.stringValue = "\(mark)\(d.name)\n\(model)\(os)"
        case "last":
            let formatter = DateFormatter()
            formatter.dateFormat = "MM-dd HH:mm"
            let host = d.lastHost.isEmpty ? "-" : d.lastHost
            cell.stringValue = "\(host)\n\(formatter.string(from: d.lastSeen))"
        case "trust":
            cell.stringValue = d.trusted ? "✓" : "—"
        default:
            cell.stringValue = ""
        }
        return cell
    }
}

// MARK: - 入口

var config = LaunchConfig.parse(CommandLine.arguments)
if config.logFile?.isEmpty != false {
    // T83：Finder 双击启动（无 --log-file）时 stderr 不可见——默认落盘到
    // ~/Library/Logs/LAN-Mac-Controller/agent.log，菜单栏「打开日志目录」与手机日志
    // 目录均据此定位；显式 --log-file 保持原样（e2e/start.sh 用仓库 logs/）。
    config.logFile = LaunchConfig.defaultLogPath()
}
Log.shared.setup(file: config.logFile)

if config.daemon {
    // 后台模式：无 UI，信号优雅退出
    let runtime = AgentRuntime(config: config)
    runtime.start()

    let signalQueue = DispatchQueue(label: "macscreen.signals")
    // 必须真正持有 source：释放后信号处置退回 SIG_IGN，进程将永久忽略 SIGTERM/SIGINT
    var signalSources: [DispatchSourceSignal] = []
    for name in [SIGINT, SIGTERM] {
        signal(name, SIG_IGN)
        let source = DispatchSource.makeSignalSource(signal: name, queue: signalQueue)
        source.setEventHandler {
            Log.i("收到信号 \(name)，退出")
            // 看门狗：stop() 万一卡住也保证退出
            DispatchQueue.global().asyncAfter(deadline: .now() + 2) { exit(0) }
            runtime.stop()
            Log.shared.flush()
            exit(0)
        }
        source.resume()
        signalSources.append(source)
    }
    dispatchMain()
} else {
    let app = NSApplication.shared
    let controller = MenuBarController(runtime: AgentRuntime(config: config))
    app.delegate = controller
    app.run()
}

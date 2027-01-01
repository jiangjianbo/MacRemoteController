import Foundation
import CoreGraphics

/// 捕获控制器：管理 FrameSource 生命周期、参数调整、帧广播、权限降级。
public final class CaptureController {
    /// 捕获状态变化时回调（广播 capture-state 事件）。
    public var onStateChange: ((ServerEvent) -> Void)?
    /// 每帧回调（广播视频）。
    public var onFrame: ((Data) -> Void)?

    public private(set) var isRunning = false
    public private(set) var usingMock = false
    public private(set) var lastError: String?
    /// 视频订阅者数（由 Runtime 注入注册表回调更新）。>0 且总开关开启才捕获，
    /// 无人观看时停止抓屏/编码，避免空转烧 CPU。
    public private(set) var videoSubscribers = 0
    /// 全部观看者退后台时压到的低帧率上限（帧只在画面变化时产生，事件驱动下
    /// 这只是速率上限；连接保活由注册表 heartbeat 控制帧负责，不依赖视频帧）。
    public var idleFps = 1
    /// 是否至少一个观看者前台活跃（私有聚合态）。
    private var anyViewerActive = true
    /// 订阅者视口宽度最小值提示（nil = 无人上报）。
    private var viewerMinWidth: Int?
    /// 正在运行的源参数；与目标参数不一致时 restart（降帧/缩放/设置变化）。
    private var runningParams: SourceParams?

    private struct SourceParams: Equatable {
        let fps: Int
        let quality: Double
        let maxWidth: Int
    }

    private let settings: SettingsStore
    private let config: LaunchConfig
    private var source: FrameSource?
    private var hasRequestedPermission = false

    /// 生效帧率：全部退后台时 min(设置, idleFps)，前台照常。
    private var effectiveFps: Int {
        (videoSubscribers > 0 && !anyViewerActive) ? min(settings.fps, idleFps) : settings.fps
    }

    /// 生效缩放宽度：min(用户设置, 手机视口)，两者均夹在 [320, 3840]。
    private var effectiveMaxWidth: Int {
        guard let w = viewerMinWidth, w > 0 else { return settings.maxWidth }
        return min(settings.maxWidth, max(320, w))
    }

    private var effectiveParams: SourceParams {
        SourceParams(fps: effectiveFps, quality: settings.quality,
                     maxWidth: effectiveMaxWidth)
    }

    public init(settings: SettingsStore, config: LaunchConfig) {
        self.settings = settings
        self.config = config
    }

    /// 当前屏幕信息（逻辑尺寸来自真实主屏；像素尺寸来自当前源；
    /// fps/maxWidth 上报生效值——退后台降帧、按手机视口缩放都能被手机端看到）。
    public func currentInfo() -> ScreenInfo {
        let bounds = CGDisplayBounds(CGMainDisplayID())
        let pixel = source?.info
        return ScreenInfo(
            widthPts: Double(bounds.width), heightPts: Double(bounds.height),
            pixelWidth: pixel?.pixelWidth ?? Int(bounds.width),
            pixelHeight: pixel?.pixelHeight ?? Int(bounds.height),
            fps: effectiveFps, quality: settings.quality,
            maxWidth: effectiveMaxWidth, mock: usingMock)
    }

    public var permissionGranted: Bool {
        DisplayStreamH264Source.hasScreenRecordingPermission()
    }

    /// 启动捕获（若设置允许）。权限不足时按配置降级为 Mock。
    public func startIfNeeded() {
        guard !isRunning, settings.captureEnabled else { return }
        let params = effectiveParams
        do {
            source = try makeSource(params: params)
            source?.onFrame = { [weak self] jpeg in self?.onFrame?(jpeg) }
            try source?.start()
            isRunning = true
            runningParams = params
            lastError = nil
            emitState()
            Log.i("捕获已启动：\(usingMock ? "Mock(JPEG)" : "H.264 硬编") fps≤\(params.fps) maxWidth=\(params.maxWidth)\(videoSubscribers > 0 && !anyViewerActive ? "（后台保活降帧）" : "")")
        } catch {
            source = nil
            isRunning = false
            lastError = String(describing: error)
            Log.e("捕获启动失败：\(error)")
            emitState()
        }
    }

    /// 观看者统计变化入口（幂等）：订阅数/活跃态/视口宽度变化都走这里。
    public func setViewers(_ stats: ViewerStats) {
        videoSubscribers = max(0, stats.subscribers)
        anyViewerActive = stats.anyActive || stats.subscribers == 0
        viewerMinWidth = stats.subscribers > 0 ? stats.minWidth : nil
        refresh()
    }

    /// 重算捕获应否运行及运行参数（幂等，可反复调用）：
    /// 目标 = 总开关 captureEnabled && 订阅者 > 0；参数变化时：
    /// T87：输出尺寸（maxWidth/视口）不变 → 原地更新 fps/quality（不重启 CGDisplayStream/编码器）；
    /// 仅当输出尺寸变化或源不支持动态更新时才重启源。
    /// 菜单栏「暂停投屏」、手机 set-capture、订阅/后台变化都收敛到这一处。
    public func refresh() {
        let desired = settings.captureEnabled && videoSubscribers > 0
        if !desired {
            if isRunning { stop() }
            return
        }
        if isRunning {
            let params = effectiveParams
            guard let running = runningParams else {
                restart()
                return
            }
            if running == params { return }
            if running.maxWidth == params.maxWidth,
               let source = source,
               source.update(fps: params.fps, quality: params.quality) {
                runningParams = params
                Log.i("捕获参数动态更新：fps≤\(params.fps) quality=\(params.quality) maxWidth=\(params.maxWidth)")
                return
            }
            restart()
        } else {
            startIfNeeded()
        }
    }

    public func stop() {
        source?.stop()
        source = nil
        runningParams = nil
        if isRunning {
            isRunning = false
            emitState()
        }
    }

    /// 手机端 set-capture：调整参数/开关。启停与重启统一交给 refresh() 比较。
    @discardableResult
    public func update(enabled: Bool?, fps: Int?, quality: Double?, maxWidth: Int?) -> ServerEvent {
        if let enabled = enabled { settings.captureEnabled = enabled }
        if let fps = fps { settings.fps = min(60, max(1, fps)) }
        if let quality = quality { settings.quality = min(1.0, max(0.1, quality)) }
        if let maxWidth = maxWidth { settings.maxWidth = min(3840, max(320, maxWidth)) }

        refresh()
        return ServerEvent.captureState(enabled: isRunning, permission: permissionGranted,
                                        mock: usingMock, id: nil)
    }

    private func restart() {
        stop()
        startIfNeeded()
    }

    /// 按配置与生效参数选择帧源：强制 Mock / 真实 / 无权限降级。
    private func makeSource(params: SourceParams) throws -> FrameSource {
        if config.mockCapture {
            usingMock = true
            return mockSource(params: params)
        }
        if DisplayStreamH264Source.hasScreenRecordingPermission() {
            usingMock = false
            return DisplayStreamH264Source(fps: params.fps, maxWidth: params.maxWidth,
                                           quality: params.quality)
        }
        guard config.mockFallbackIfDenied, settings.mockFallback else {
            throw CaptureError.screenRecordingPermissionDenied
        }
        let exePath = CommandLine.arguments.first.map {
            ($0 as NSString).standardizingPath
        } ?? "MacScreenAgent"
        Log.i("""
              未授予屏幕录制权限，降级为 Mock 视频源。启用真实画面：
              1. 系统设置 > 隐私与安全性 > 屏幕录制：
                 - 在终端里启动本程序时，权限归属终端应用本身，请勾选你的终端（Terminal/iTerm 等）；
                 - 用 Finder 双击或 launchd 方式启动时，添加并勾选本程序：\(exePath)
              2. 勾选/添加后必须完全退出并重新启动本程序才会生效。
              """)
        if !config.daemon && !hasRequestedPermission {
            hasRequestedPermission = true
            // 系统内置能力：拉起屏幕录制授权提示/偏好面板（UI 模式才弹，daemon 静默）
            _ = CGRequestScreenCaptureAccess()
        }
        usingMock = true
        return mockSource(params: params)
    }

    /// Mock 帧 source：宽度取生效 maxWidth（默认 1280），高度保持 8:5。
    private func mockSource(params: SourceParams) -> MockFrameSource {
        let w = params.maxWidth > 0 ? params.maxWidth : 800
        return MockFrameSource(width: w, height: max(1, Int((Double(w) * 500.0 / 800.0).rounded())),
                               fps: params.fps, quality: params.quality)
    }

    private func emitState() {
        onStateChange?(ServerEvent.captureState(enabled: isRunning, permission: permissionGranted,
                                                mock: usingMock, id: nil))
    }
}

import SwiftUI
import UIKit

/// 投屏主界面（对齐 Android ScreenActivity）：
/// 画布 + 底部透明浮动工具栏 + 单行输入条 + 语音覆盖层 + 窗口列表 sheet + 全屏多行编辑。
/// T66 HIG：工具栏按钮 ≥44pt 触控目标；新增全屏模式（对齐 Android T49，隐藏输入区/工具栏，
/// 右上角浮动退出）；页面级输入条用语义色（随亮暗），画面内容层保持白字+半透明衬底。
struct ScreenViewer: View {
    @EnvironmentObject var session: SessionModel
    @EnvironmentObject var settings: AppSettings

    @State private var inputText = ""
    @State private var multilineMode = false
    @State private var showWindows = false
    @State private var fullscreenMode = false   // T66：全屏模式（对齐 Android T49）
    @State private var voice = VoiceManager()

    var body: some View {
        ZStack {
            if multilineMode {
                MultilineEditor(text: $inputText, voice: voice, onExit: { multilineMode = false })
                    .environmentObject(session).environmentObject(settings)
            } else {
                viewerPane
            }
        }
        .onAppear { session.connect() }
        // 退后台不退订：降帧保活，回前台免重连（对齐 Android onPause/onResume）
        .onReceive(NotificationCenter.default.publisher(
            for: UIApplication.didEnterBackgroundNotification)) { _ in
            session.setViewerActive(false)
        }
        .onReceive(NotificationCenter.default.publisher(
            for: UIApplication.willEnterForegroundNotification)) { _ in
            session.setViewerActive(true)
        }
        // toast（错误/提示）
        .toast(message: $session.toast)
    }

    // MARK: 查看模式

    private var viewerPane: some View {
        ZStack(alignment: .bottom) {
            ScreenCanvas(session: session)
                .edgesIgnoringSafeArea(.all)

            if !fullscreenMode {
                VStack(spacing: 4) {
                    toolbar
                    InputBar(text: $inputText, voice: voice,
                             onMultiline: { multilineMode = true },
                             onSend: sendInput)
                }
                .padding(.bottom, 2)
            }

            if session.recording { VoiceOverlay(voice: voice) }
        }
        // 全屏模式右上角浮动退出按钮（半透明衬底保证浅色画面上可读）
        .overlay(
            Group {
                if fullscreenMode {
                    Button {
                        fullscreenMode = false
                    } label: {
                        Image(systemName: "arrow.down.right.and.arrow.up.left")
                            .font(.system(size: 20, weight: .medium))
                            .foregroundColor(.white)
                            .frame(width: 44, height: 44)
                            .background(Color.black.opacity(0.4))
                            .clipShape(RoundedRectangle(cornerRadius: 8))
                    }
                    .accessibility(label: Text(LocalizedStringKey("cd_exit_fullscreen")))
                    .padding(.trailing, 12)
                    .padding(.top, session.appUpdate == nil ? 0 : 56)
                }
            },
            alignment: .topTrailing
        )
        // T81：顶部全宽醒目更新横幅（点击打开 GitHub Release 页面）
        .overlay(
            Group {
                if let update = session.appUpdate {
                    UpdateBanner(info: update)
                }
            },
            alignment: .top
        )
        .padding(.top, fullscreenMode ? 8 : 0)
        .sheet(isPresented: $showWindows) {
            WindowsSheet(windows: session.windows) { win in
                session.send(Requests.activateWindow(win.id))
                showWindows = false
            }
        }
    }

    // MARK: 浮动工具栏（SF Symbols 均为 iOS 13+ 可用，语义与 T38 Android 矢量图标一致）

    private var toolbar: some View {
        HStack(spacing: 0) {
            iconButton("arrow.turn.down.left", "cd_submit", tint: settings.voiceSubmit ? .green : .white) {
                settings.voiceSubmit.toggle()
            }
            iconButton("doc.text", "cd_multiline", tint: .white) { multilineMode = true }
            iconButton("mic", "cd_voice", tint: session.recording ? Color.red : .white) {
                voice.toggle(session: session, settings: settings)
            }
            iconButton("square.grid.2x2", "cd_windows", tint: .white) {
                session.send(Requests.listWindows())
                showWindows = true
            }
            iconButton("arrow.clockwise", "cd_rotate", tint: .white) { rotateScreen() }
            // T66：进入全屏（对齐 Android T49；全屏态隐藏工具栏/输入条，右上角浮动退出）
            iconButton("arrow.up.left.and.arrow.down.right", "cd_fullscreen", tint: .white) {
                fullscreenMode = true
            }
            iconButton("wifi.slash", "cd_disconnect", tint: .white) { session.disconnect() }
            Spacer(minLength: 0)
            if session.zoomed {
                iconButton("arrow.down.right.and.arrow.up.left", "cd_reset_zoom", tint: .white) {
                    NotificationCenter.default.post(name: .macscreenResetZoom, object: nil)
                }
            }
        }
        .padding(.horizontal, 4)
        .padding(.vertical, 2)
        .background(Color.black.opacity(0.25))   // 半透明衬底，浅色画面上白图标也可读
    }

    private func iconButton(_ systemName: String, _ labelKey: String, tint: Color,
                            action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: systemName)
                .font(.system(size: 18, weight: .medium))
                .foregroundColor(tint)
                .frame(minWidth: 44, minHeight: 44)   // T66 HIG：≥44pt 触控目标（此前 36×30）
                .contentShape(Rectangle())
        }
        .accessibility(label: Text(LocalizedStringKey(labelKey)))
    }

    /// 横竖屏切换：iOS 16 的 UIWindow.requestGeometryUpdate 需要 iOS 16 SDK（本机工具链
    /// Xcode 13.4.1 只有 iOS 15.5 SDK），暂沿用 orientation 写入 + 尝试旋转；工具链升级后迁移。
    private func rotateScreen() {
        let current = UIDevice.current.orientation
        let target: UIInterfaceOrientation =
            current.isLandscape ? .portrait : .landscapeRight
        UIDevice.current.setValue(target.rawValue, forKey: "orientation")
        UIViewController.attemptRotationToDeviceOrientation()
    }

    // MARK: 输入发送（对齐 Android：typeText(submit: voiceSubmit)，发送后清空）

    private func sendInput(_ text: String) {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        session.send(Requests.typeText(text, submit: settings.voiceSubmit))
        inputText = ""
    }
}

/// 单行输入条：占用剩余宽度，右侧纸飞机发送；文本超 3 行（含回绕）自动切多行模式。
struct InputBar: View {
    @EnvironmentObject var session: SessionModel
    @EnvironmentObject var settings: AppSettings
    @Binding var text: String
    var voice: VoiceManager
    var onMultiline: () -> Void
    var onSend: (String) -> Void

    @State private var multilineRequested = false
    /// 输入条高度：空 1 行起，3 行封顶（>3 行直接切多行模式）。SwiftUI 对
    /// representable 的 UITextView 不采 intrinsic 尺寸（iOS 13~15），必须显式 frame。
    @State private var barHeight: CGFloat = 34
    /// T66：Dynamic Type——正文用系统首选字号（并随设置缩放），回绕行数计算同步受益
    private let font = UIFont.preferredFont(forTextStyle: .body)

    var body: some View {
        HStack(spacing: 4) {
            GrowingTextField(text: $text, font: font,
                             onLinesChanged: { lines in
                                 // >3 行（含回绕）自动切全屏多行编辑（对齐 Android）
                                 if lines > 3 { onMultiline() }
                                 let insets = CGFloat(16)   // UITextView textContainerInset 上下各 8
                                 barHeight = min(CGFloat(lines), 3) * font.lineHeight + insets
                             },
                             onLongPress: {
                                 voice.toggle(session: session, settings: settings)
                             },
                             onCommit: { onSend(text) })
                .frame(height: barHeight)

            Button {
                onSend(text)
            } label: {
                Image(systemName: "paperplane.fill")
                    .font(.system(size: 17))
                    .foregroundColor(.primary)
                    .frame(minWidth: 44, minHeight: 44)   // T66 HIG：≥44pt 触控目标
                    .contentShape(Rectangle())
            }
            .accessibility(label: Text(LocalizedStringKey("cd_send")))
        }
        .padding(.horizontal, 4)
        .frame(minHeight: 44)
        // T66：整条输入区用语义色（系统背景色，随亮暗），文字/图标用主文字色——
        // 此前写死白底黑字，深色模式下刺眼且不符合 HIG
        .background(Color(UIColor.systemBackground))
    }
}

/// 通知名：还原缩放按钮 → CanvasUIView（Representable 与 SwiftUI 解耦）
extension Notification.Name {
    static let macscreenResetZoom = Notification.Name("macscreen.resetZoom")
}

/// 轻量 toast：状态行上方浮层，2.5s 自动消失。
struct Toast: ViewModifier {
    @Binding var message: String?

    func body(content: Content) -> some View {
        ZStack(alignment: .top) {
            content
            if let msg = message {
                Text(msg)
                    .font(.footnote)   // T66：Dynamic Type 文本样式
                    .foregroundColor(.white)
                    .padding(.horizontal, 14).padding(.vertical, 8)
                    .background(Color.black.opacity(0.8))
                    .cornerRadius(16)
                    .padding(.top, 60)
                    .transition(.opacity)
                    .onAppear {
                        DispatchQueue.main.asyncAfter(deadline: .now() + 2.5) {
                            withAnimation { message = nil }
                        }
                    }
            }
        }
        .animation(.easeInOut(duration: 0.2))
    }
}

extension View {
    func toast(message: Binding<String?>) -> some View {
        modifier(Toast(message: message))
    }
}


/// T81 顶部全宽高亮更新横幅：主色填充、大触控目标（≥52pt），点击打开 Release 页面。
struct UpdateBanner: View {
    let info: AppUpdateInfo

    var body: some View {
        Button {
            if let url = URL(string: info.htmlURL) {
                UIApplication.shared.open(url, options: [:], completionHandler: nil)
            }
        } label: {
            HStack(spacing: 8) {
                Image(systemName: "arrow.down.circle.fill")
                    .font(.system(size: 18, weight: .semibold))
                Text(String(format: NSLocalizedString("update_banner_fmt", comment: ""), info.version))
                    .font(.system(size: 16, weight: .semibold))
                    .lineLimit(1)
                    .minimumScaleFactor(0.8)
                Spacer(minLength: 0)
                Image(systemName: "chevron.right")
                    .font(.system(size: 14, weight: .semibold))
            }
            .foregroundColor(.white)
            .padding(.horizontal, 16)
            .frame(maxWidth: .infinity, minHeight: 52)
            .background(Color.accentColor)
            .contentShape(Rectangle())
        }
        .accessibility(label: Text(LocalizedStringKey("cd_update")))
    }
}

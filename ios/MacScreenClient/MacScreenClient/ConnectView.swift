import SwiftUI

/// 连接页（对齐 Android MainActivity）：Bonjour 发现列表 + 手动表单 + 扫码配对 + 设置。
/// T66 HIG：扫码挪到导航栏工具位（44pt）；「我的电脑」删除改标准左滑手势（swipeActions，
/// 去除常驻垃圾桶按钮）；连接按钮 borderedProminent 主行动层级。
struct ConnectView: View {
    @EnvironmentObject var session: SessionModel
    @EnvironmentObject var settings: AppSettings
    // iOS 13 无 @StateObject（14+）；@ObservedObject 首次创建的实例会被 SwiftUI 保留
    @ObservedObject private var discovery = DiscoveryBrowser()
    @State private var showQR = false
    @State private var qrMessage: String?

    var body: some View {
        NavigationView {
            Form {
                Section(header: Text("section_discovered")) {
                    if let err = discovery.error {
                        Text(err).font(.caption).foregroundColor(.red)
                    }
                    let resolved = discovery.services.filter { !$0.host.isEmpty }
                    if resolved.isEmpty {
                        Text("discovering").font(.caption).foregroundColor(.secondary)
                    }
                    ForEach(resolved) { svc in
                        Button {
                            settings.host = svc.host
                            settings.port = svc.port
                            session.connect(host: svc.host, port: svc.port, token: settings.token)
                        } label: {
                            HStack {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(svc.name).foregroundColor(.primary)
                                    Text("\(svc.host):\(svc.port)")
                                        .font(.caption).foregroundColor(.secondary)
                                }
                                Spacer()
                                if settings.token.isEmpty {
                                    Text("need_token").font(.caption2).foregroundColor(.orange)
                                }
                            }
                        }
                    }
                }

                Section(header: Text("section_my_macs")) {
                    let macs = session.macStore.all()
                    if macs.isEmpty {
                        Text("my_macs_empty").font(.caption).foregroundColor(.secondary)
                    }
                    ForEach(macs.indices, id: \.self) { i in
                        let mac = macs[i]
                        Button {
                            // 免扫码直连：专用令牌在 connect 内部从记录读取
                            settings.host = mac.host
                            settings.port = mac.port
                            session.connect(host: mac.host, port: mac.port)
                        } label: {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(mac.name.isEmpty ? "\(mac.host):\(mac.port)"
                                                       : mac.name).foregroundColor(.primary)
                                Text(mac.macModel.isEmpty
                                     ? "\(mac.host):\(mac.port)"
                                     : "\(mac.macModel) · \(mac.host):\(mac.port)")
                                    .font(.caption).foregroundColor(.secondary)
                            }
                        }
                        // T66：删除 = 系统标准左滑出现红色删除（对齐 interaction.md §8.7），
                        // 完全滑过即删；不再放常驻垃圾桶按钮占行宽
                        .swipeActions(edge: .trailing, allowsFullSwipe: true) {
                            Button(role: .destructive) {
                                session.removeSavedMac(host: mac.host, port: mac.port)
                            } label: {
                                Label("my_macs_delete", systemImage: "trash")
                            }
                        }
                    }
                }

                Section(header: Text("section_manual")) {
                    TextField("field_host", text: $settings.host)
                        .keyboardType(.decimalPad)
                        .autocapitalization(.none)
                        .disableAutocorrection(true)
                    TextField("field_port", text: Binding(
                        get: { String(settings.port) },
                        set: { settings.port = Int($0) ?? 6607 }))
                        .keyboardType(.numberPad)
                    SecureField("field_token", text: $settings.token)
                        .autocapitalization(.none)
                        .disableAutocorrection(true)
                    Button("connect") {
                        session.connect()
                    }
                    .buttonStyle(.borderedProminent)   // T66：主行动按钮层级
                    .frame(maxWidth: .infinity, alignment: .center)
                    .disabled(settings.host.isEmpty || settings.token.isEmpty || session.connecting)
                }

                Section(header: Text("status_line")) {
                    Text(session.connecting ? NSLocalizedString("connecting", comment: "")
                                            : session.statusLine.isEmpty
                        ? NSLocalizedString("status_idle", comment: "") : session.statusLine)
                        .font(.caption)
                        .foregroundColor(.secondary)
                }

                Section {
                    NavigationLink(destination: SettingsView()) {
                        Text("nav_settings")
                    }
                }
            }
            .navigationBarTitle(Text("app_name"), displayMode: .inline)
            // T66：扫码为页面级工具动作 → 导航栏工具位（此前挤在表单行里）
            .toolbar {
                ToolbarItem(placement: .navigationBarTrailing) {
                    Button {
                        showQR = true
                    } label: {
                        Image(systemName: "qrcode.viewfinder")
                    }
                    .accessibility(label: Text(LocalizedStringKey("pair_qr")))
                }
            }
        }
        .navigationViewStyle(StackNavigationViewStyle())
        .onAppear { discovery.start() }
        .onDisappear { discovery.stop() }
        .sheet(isPresented: $showQR, onDismiss: { qrMessage = nil }) {
            QRScanView(onCode: handleQR)
        }
        .toast(message: $qrMessage)
    }

    /// 扫码结果：解析 macscreen://connect 存设置并直连（对齐 Android QR 结果路径）。
    private func handleQR(_ content: String) {
        guard let info = PairingUri.parse(content) else {
            qrMessage = NSLocalizedString("err_bad_qr", comment: "")
            return
        }
        settings.host = info.host
        settings.port = info.port
        settings.token = info.token
        settings.pairKey = info.pairKey   // T44：QR 带外下发握手密钥
        session.connect(host: info.host, port: info.port, token: info.token)
    }
}

import SwiftUI
import AVFoundation

/// 扫码配对页：AVCaptureMetadataOutput 原生 QR 识别（iOS 13 可用，真机功能；
/// 模拟器无相机时显示错误文本）。识别到 macscreen:// 即回调。
struct QRScanView: UIViewControllerRepresentable {
    var onCode: (String) -> Void

    func makeUIViewController(context: Context) -> QRScanController {
        let vc = QRScanController()
        vc.onCode = onCode
        return vc
    }

    func updateUIViewController(_ vc: QRScanController, context: Context) {}
}

final class QRScanController: UIViewController, AVCaptureMetadataOutputObjectsDelegate {
    var onCode: ((String) -> Void)?
    private let session = AVCaptureSession()
    private var previewLayer: AVCaptureVideoPreviewLayer?
    private var handled = false

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .black

        guard let device = AVCaptureDevice.default(for: .video),
              let input = try? AVCaptureDeviceInput(device: device) else {
            showUnsupported()
            return
        }
        session.addInput(input)
        let output = AVCaptureMetadataOutput()
        session.addOutput(output)
        output.setMetadataObjectsDelegate(self, queue: .main)
        output.metadataObjectTypes = [.qr]
        let layer = AVCaptureVideoPreviewLayer(session: session)
        layer.frame = view.bounds
        layer.videoGravity = .resizeAspectFill
        view.layer.addSublayer(layer)
        previewLayer = layer

        // T66 HIG：扫码页必须有取消入口（sheet 上滑关闭不可发现）；44pt 触控目标 +
        // 半透明衬底保证浅色画面上白色 X 可读（内容层恒定样式，随系统亮暗不变）
        let close = UIButton(type: .system)
        close.setImage(UIImage(systemName: "xmark"), for: .normal)
        close.tintColor = .white
        close.backgroundColor = UIColor(white: 0, alpha: 0.4)
        close.layer.cornerRadius = 8
        close.accessibilityLabel = NSLocalizedString("cd_close", comment: "")
        close.addTarget(self, action: #selector(closeTapped), for: .touchUpInside)
        close.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(close)
        NSLayoutConstraint.activate([
            close.topAnchor.constraint(equalTo: view.safeAreaLayoutGuide.topAnchor, constant: 12),
            close.trailingAnchor.constraint(equalTo: view.safeAreaLayoutGuide.trailingAnchor, constant: -12),
            close.widthAnchor.constraint(equalToConstant: 44),
            close.heightAnchor.constraint(equalToConstant: 44),
        ])
        // T66：操作提示（对齐 Android qr_hint；白字 + 半透明黑衬底，容器承担内边距/圆角）
        let hintWrap = UIView()
        hintWrap.backgroundColor = UIColor(white: 0, alpha: 0.4)
        hintWrap.layer.cornerRadius = 10
        hintWrap.layer.masksToBounds = true
        let hint = UILabel()
        hint.text = NSLocalizedString("qr_hint", comment: "")
        hint.textColor = .white
        hint.font = .preferredFont(forTextStyle: .footnote)
        hint.adjustsFontForContentSizeCategory = true
        hint.numberOfLines = 0
        hint.textAlignment = .center
        hint.translatesAutoresizingMaskIntoConstraints = false
        hintWrap.addSubview(hint)
        hintWrap.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(hintWrap)
        NSLayoutConstraint.activate([
            hint.topAnchor.constraint(equalTo: hintWrap.topAnchor, constant: 8),
            hint.bottomAnchor.constraint(equalTo: hintWrap.bottomAnchor, constant: -8),
            hint.leadingAnchor.constraint(equalTo: hintWrap.leadingAnchor, constant: 14),
            hint.trailingAnchor.constraint(equalTo: hintWrap.trailingAnchor, constant: -14),
            hintWrap.centerXAnchor.constraint(equalTo: view.centerXAnchor),
            hintWrap.bottomAnchor.constraint(equalTo: view.safeAreaLayoutGuide.bottomAnchor, constant: -40),
            hintWrap.widthAnchor.constraint(lessThanOrEqualTo: view.widthAnchor, constant: -64),
        ])

        AVCaptureDevice.requestAccess(for: .video) { [weak self] granted in
            DispatchQueue.main.async {
                guard granted else {
                    self?.showUnsupported()
                    return
                }
                self?.session.startRunning()
            }
        }
    }

    /// T66：右上角关闭按钮 → dismiss sheet（连接页 onDismiss 复位扫码状态）。
    @objc private func closeTapped() {
        dismiss(animated: true)
    }

    override func viewDidLayoutSubviews() {
        super.viewDidLayoutSubviews()
        previewLayer?.frame = view.bounds
    }

    override func viewWillDisappear(_ animated: Bool) {
        super.viewWillDisappear(animated)
        session.stopRunning()
    }

    private func showUnsupported() {
        let label = UILabel()
        label.text = NSLocalizedString("err_camera_unavailable", comment: "")
        label.textColor = .white
        label.numberOfLines = 0
        label.textAlignment = .center
        label.frame = view.bounds.insetBy(dx: 32, dy: 0)
        view.addSubview(label)
    }

    func metadataOutput(_ output: AVCaptureMetadataOutput,
                        didOutput metadataObjects: [AVMetadataObject],
                        from connection: AVCaptureConnection) {
        guard !handled else { return }
        if let obj = metadataObjects.first as? AVMetadataMachineReadableCodeObject,
           obj.type == .qr, let value = obj.stringValue,
           value.hasPrefix("macscreen://") {
            handled = true
            session.stopRunning()
            dismiss(animated: true) { [weak self] in
                self?.onCode?(value)
            }
        }
    }
}

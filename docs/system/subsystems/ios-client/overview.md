# 子系统概览：iOS 客户端（MacScreenClient + CoreLogic）

> 上级：[系统概览](../../overview.md) ｜ 本级概要设计：[design.md](design.md)
>
> 代码位置：`ios/`（`CoreLogic` SwiftPM 包 + `MacScreenClient` Xcode 工程）

## 一句话定义

功能与 Android 端对齐的第二客户端（Swift/SwiftUI 实现）：投屏 + 手势控制、文字/语音发送、窗口列表、自动发现、扫码连接。

## 核心职责

与 Android 端职责一致（连接、渲染、手势映射、文本、语音、发现、扫码）；差异点：

- **语音**：`SFSpeechRecognizer`（本地，语言跟随系统）+ 云端转写（AVAudioRecorder 录音 → WAV → OpenAI 兼容接口）；无 Android 侧的 ROM 适配器问题（iOS 无厂商 ROM 分裂），因此无适配器体系。
- **部署形态**：部署目标 **iOS 16.0**（T68 起，解锁 NavigationStack/swipeActions/presentationDetents 等 HIG 组件；覆盖 iPhone 8/SE2 起机型）；真机靠 Xcode 自动签名（免费账号 7 天有效）；模拟器可用 `-autoConnect*` 启动参数跑 e2e。

## 边界

- **只做客户端**；跨端契约（协议/安全/会话）以系统级文档为权威，本端是客户端实现之一。
- **CoreLogic 纯 Swift 无 UI 依赖**（对标 Android `:core`）：手势/坐标/加密/配对解析可单测，并与两端共享互操作测试向量。
- 模拟器限制：扫码（相机）与语音识别（麦克风）需真机。

## 主要组成

| 组件 | 内容 | 可测性 |
|---|---|---|
| `CoreLogic`（SwiftPM 包） | `GestureClassifier`、`MouseMath`、`HelloCipher`、`PairingUri`、`SavedMac`、`VoiceCodec` | `swift test`（37 tests，帧协议/鼠标映射/手势分类跨平台向量） |
| `MacScreenClient` app | SwiftUI 页面（ConnectView/ScreenViewer/ScreenCanvas/SettingsView/MultilineEditor/QRScanView）+ `MacClient` 会话（NWConnection）、`DiscoveryBrowser`（NWBrowser）、`VoiceManager`、`CloudPoster`、`AppSettings`、`SessionModel` | 模拟器构建 + e2e 脚本 + 人工真机验证 |

内部结构与对齐策略见 [design.md](design.md)。

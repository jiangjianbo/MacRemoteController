# 系统概览：LAN-Mac-Controller

> 上级入口：[docs/overview.md](../overview.md) ｜ 本级概要设计：[design.md](design.md)

## 一句话定义

同网段局域网内的「手机遥控 Mac」系统：Mac 端把屏幕画面实时投给手机，手机把触摸手势还原为鼠标/键盘操作发给 Mac，并以语音转文字作为文字输入的加速通道。

## 解决什么问题

Mac 侧缺少随身的触控输入面。本系统让手边的手机成为 Mac 的「触控屏 + 键盘 + 麦克风」：

- **看**：实时观看 Mac 屏幕（CGDisplayStream 事件驱动捕获 + VideoToolbox/MediaCodec 硬编硬解，静止画面近零开销，适合控制场景）。
- **点**：点击/双击/右键/拖动/滚动，映射为 Mac 的鼠标事件；可列出并激活 Mac 窗口。
- **打**：向 Mac 当前焦点文本框发送文字（键盘输入），含回车提交与按键修饰键。
- **说**：手机侧语音识别（系统引擎/云端/本地大模型）后把文本发给 Mac。

## 核心职责

| 职责 | 承担端 |
|---|---|
| 屏幕捕获与 H.264 硬件编码、鼠标/键盘注入、窗口列表与激活、配对令牌签发与设备记忆、文件分享（扫码下载 APK） | Mac 端 |
| 服务发现（Bonjour）、TCP 帧协议服务端、会话鉴权与看门狗、局域网准入 | Mac 端（协议/安全见 details） |
| 发现/扫码/手动连接、画面渲染与手势映射、文本编辑与发送、语音录制与识别、调试日志上报 | Android / iOS 客户端 |

## 系统边界

**做什么**：仅服务同一局域网同网段（含回环）的手机；配对/直连/设备信任见 [security.md](details/security.md)。

**不做什么**：

- 不做公网/跨网段访问，不做中继服务器。
- 不做 WebRTC/跨网串流与观影级画质调优——H.264 链路（T64）仅为「控制」场景的低开销实时画面。
- 不做 Mac 端语音识别（语音一律在手机侧完成）。
- 不做第三方 ASR SDK / 第三方 Swift 依赖（项目级约束见 [docs/overview.md](../overview.md)）。
- 不做通用远程桌面（文件传输仅限「扫码下载单个分享文件」）。

## 主要组成

- **Mac 端 Agent**（[mac-agent](subsystems/mac-agent/overview.md)）：菜单栏应用或 `--daemon` 后台进程；内含 `MacScreenCore` 库（协议/网络/捕获/输入/配对/设置，可单测）与 `PhoneSimulator` 测试客户端。
- **Android 客户端**（[android-client](subsystems/android-client/overview.md)）：`:core` 纯 JVM 逻辑 + `:app` Android 实现。
- **iOS 客户端**（[ios-client](subsystems/ios-client/overview.md)）：`CoreLogic` 纯 Swift 逻辑 + SwiftUI 应用。
- **跨端契约**：TCP 帧协议 + JSON 消息（[protocol-frame.md](details/protocol-frame.md)），Bonjour 服务发现 `_macscreen._tcp`，QR 配对格式。

## 与使用者的关系

- 安装/启动/授权等操作说明见 [README](../../README.md)；自动化覆盖不到的人工验证项见 README「人工验证清单」。
- 构建脚本、环境要求、测试命令见 AGENTS.md 与 README。

## 下级文档导航

- 概要设计：[design.md](design.md)（连接生命周期、核心数据流、跨端对齐策略）
- 系统级详细设计：[protocol-frame.md](details/protocol-frame.md) ｜ [security.md](details/security.md) ｜ [session-lifecycle.md](details/session-lifecycle.md) ｜ [interaction.md](details/interaction.md)（两端交互设计）
- 子系统：[mac-agent](subsystems/mac-agent/overview.md) ｜ [android-client](subsystems/android-client/overview.md) ｜ [ios-client](subsystems/ios-client/overview.md)

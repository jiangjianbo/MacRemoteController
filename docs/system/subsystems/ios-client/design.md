# 子系统概要设计：iOS 客户端

> 概览：[overview.md](overview.md)。协议/安全/会话行为以系统级文档为权威（本端是客户端实现）；本文描述 iOS 端内部结构与两端对齐方式。

## 1. 结构分层

```
CoreLogic（纯 Swift，无 UI）                MacScreenClient app（SwiftUI）
┌──────────────────────────┐   调用        ┌─────────────────────────────┐
│ GestureClassifier（点按/双击│◄───────────│ ConnectView（发现/扫码/手动）  │
│   /长按右键/拖动分类）       │             │ ScreenViewer + ScreenCanvas │
│ MouseMath（letterbox 归一化 │             │   （MJPEG 渲染 + 手势）       │
│   /缩放逆映射/滚动增量）     │             │ MultilineEditor / QRScanView │
│ HelloCipher（AES-256-GCM） │             │ MacClient（NWConnection 会话）│
│ PairingUri / SavedMac     │             │ DiscoveryBrowser（NWBrowser）│
│ VoiceCodec（录音→WAV）      │             │ VoiceManager / CloudPoster   │
└──────────────────────────┘             │ SessionModel / AppSettings   │
                                          └─────────────────────────────┘
```

与 Android 的分层完全同构：纯逻辑包可单测（`swift test`，37 tests），系统 API 与 UI 在 app 层。

## 2. 连接与发现

- `DiscoveryBrowser`：NWBrowser 发现 `_macscreen._tcp`；`ConnectView` 提供自动发现/扫码（`QRScanView`，AVFoundation）/手动三项输入。
- `MacClient`：NWConnection 客户端会话——加密 hello（`CoreLogic.HelloCipher`，密钥来自 `PairingUri` 解析的 QR，deviceToken 经 `SavedMac` 持久化供直连）→ 订阅 → 收帧/发命令；保活 ping 与重连语义对齐 [session-lifecycle](../../details/session-lifecycle.md) §1/§4。

## 3. 渲染与手势（与 Android 行为对齐）

- `ScreenViewer`/`ScreenCanvas`：MJPEG 帧渲染、letterbox、捏合缩放/平移（本地变换不发命令）、缩放态点按经 `MouseMath` 逆映射。
- T64 起 Mac 真实捕获改发 0x03 H.264 帧：iOS `MacClient` 收到后**静默消费保持帧流同步**（暂不渲染 H.264——iOS 端 VideoToolbox 解码渲染待后续任务；连真实捕获时 iOS 画面停留在「等待画面」属预期）。
- 手势分类（`GestureClassifier`）与坐标/滚动数学（`MouseMath`）与 Android `GestureClassifier`/`MouseMapper` 是**同一语义的两份实现**，靠跨平台单测向量对齐（相同输入 → 相同分类/坐标/滚动增量）。

## 4. 文本与语音

- `MultilineEditor`：多行编辑 + 回车开关，文本发送语义与 Android 一致（发送到 Mac 焦点文本框，语音文本插入光标位置）。
- 语音（`VoiceManager`）：本地 `SFSpeechRecognizer`（语言跟随系统；模拟器无麦克风）+ 云端（`VoiceCodec` 录音 → WAV → `CloudPoster` POST OpenAI 兼容转写接口）。无本地模型枚举/大模型 API 模式（Android 专有路径），后续如对齐需按协议文档演进。

## 5. 设置与状态

- `AppSettings`：云端转写 URL/Key/模型、采集参数等持久化（对标 Android 设置页字段）。
- `SessionModel`：连接状态/分辨率状态行（重建式更新，对齐 Android T50 的语义）。

## 6. e2e 自动化（iOS 特有）

- 启动 mock Agent（`--mock-capture --mock-input`）后，带 `-autoConnectHost/-autoConnectPort/-autoConnectToken` 启动 app：自动连接并执行脚本（点击画面中心 → 发送文字 → 拉窗口列表），事件写容器 `Documents/e2e.log`，另存首帧 JPEG 与视图层级 dump 供渲染诊断。
- 模拟器跑不了相机/麦克风——扫码与语音的人工验证只在真机（README 人工验证清单）。

## 7. 测试与验收

| 层 | 方式 |
|---|---|
| CoreLogic 单测 | `scripts/ios-build.sh` 内 `swift test`（跨平台向量） |
| 模拟器构建 | 同上，产出 `ios/MacScreenClient/build/MacScreenClient.app`（sync 到 dist） |
| e2e | mock agent + 模拟器自动连接脚本，断言 connected/帧流/鼠标/文字/窗口列表 |
| 真机 | Xcode 自动签名安装，扫码/语音人工验证 |

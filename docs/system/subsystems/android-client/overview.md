# 子系统概览：Android 客户端（MacScreenClient）

> 上级：[系统概览](../../overview.md) ｜ 本级概要设计：[design.md](design.md)
>
> 代码位置：`android/MacScreenClient/`（Gradle：`:core` 纯 JVM + `:app` Android）

## 一句话定义

运行在 Android 手机上的客户端：发现并连接 Mac、渲染投屏画面、把手势还原为鼠标命令、编辑/语音输入文字发送到 Mac。

## 核心职责

1. **连接管理**：NsdManager 自动发现 / 扫码（CameraX + ML Kit）/ 手动填写；deviceToken 免扫码直连；断线重连与保活。
2. **投屏与手势**：H.264 MediaCodec 硬解 Surface 直渲（真实捕获；Mock 源为 JPEG）、letterbox 适配、捏合缩放/平移（本地变换不发命令）、手势→鼠标命令映射。
3. **文字输入**：单行/多行编辑器，文本发送到 Mac 焦点输入框（含回车开关）。
4. **语音输入**：四种模式（内置识别/本地模型/云端转写/本地大模型 API），含 ROM 差异适配（详见 [details/voice-adapter.md](details/voice-adapter.md)）。
5. **辅助能力**：窗口列表激活、APK 更新提示（hello-ack 版本比较）、调试日志上报、多语言与深色主题、崩溃取证（crash.log）。

## 边界

- **只做客户端**：不实现协议服务端语义（鉴权状态机、看门狗在 Mac 端）。
- **语音识别依赖系统能力**：国产 ROM（无 GMS）差异大，适配策略见 details；识别全部在手机侧完成。
- **`:core` 模块禁止依赖 `android.*`**（保证 JVM 可测，项目级约束）；Android API 的脏活全部留在 `:app`。

## 主要组成

| 模块 | 内容 | 可测性 |
|---|---|---|
| `:core`（纯 JVM） | 帧协议 `Protocol`、消息 `Messages`、加密 `HelloCipher`、连接 `MacConnection`、鼠标映射 `MouseMapper`（含 `GestureClassifier`）、双指跟踪 `TwoFingerTracker`、语音（`VoiceMode`/`RomProfile`/`CloudTranscriber`/`LocalLlmTranscriber`/`WavEncoder`/`SpeechLanguage`/`VoiceAdapter`）、语言 `AppLanguage`、配对存储 `SavedMac` | `gradle :core:test` 全覆盖（109 tests） |
| `:app` | Activity（Main/Screen/Settings/QRScan/SpeechProxy）、渲染 `VideoView`、语音适配器实现、发现 `NsdDiscovery`、更新 `ApkUpdater`、日志 `AppLog`、主题/语言 `UiTheme`/`AppLocale` | assembleDebug + 真机/模拟器人工验证 |

内部结构与数据流见 [design.md](design.md)；详细设计：

- [details/voice-adapter.md](details/voice-adapter.md) —— 本地语音识别适配器模式（T52/T53/T60/T61/T62 增量，含小米真机逆向结论）

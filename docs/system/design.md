# 系统概要设计：LAN-Mac-Controller

> 上级概览：[overview.md](overview.md) ｜ 跨端机制的详细定义在本级 [details/](details/protocol-frame.md)，三端内部结构见各自子系统文档。

## 1. 整体结构

```
┌─────────────────────┐                          ┌─────────────────────┐
│  手机客户端           │   TCP 帧协议（6607）      │  Mac Agent           │
│  Android / iOS      │ ◄──────────────────────► │  菜单栏 / --daemon   │
│                     │   发现: Bonjour           │                     │
│  渲染 VideoView     │   (_macscreen._tcp)       │  捕获→JPEG→帧外发    │
│  手势→鼠标命令       │   控制: JSON 消息          │  命令→CGEvent 注入   │
│  文本/语音→文字      │   视频: JPEG 帧流          │  窗口列表/激活        │
│  录音→识别          │                           │  令牌/设备目录/设置   │
└─────────────────────┘                           └─────────────────────┘
        │ QR 扫码（带外信道：地址+令牌+配对密钥）              ▲
        └──────────────────────────────────────────────────┘
          另有：文件分享 HTTP（主端口+1，手机扫码下载 APK）
```

角色分工：**Mac 端是唯一服务端**（监听、鉴权、产出画面、执行输入）；手机端是纯客户端（渲染、采集输入、识别语音）。两端地位不对称，协议消息目录见 [protocol-frame.md](details/protocol-frame.md)。

## 2. 连接生命周期（跨端运行机制）

完整状态机与时限参数的权威定义见 [session-lifecycle.md](details/session-lifecycle.md)，这里描述流程骨架：

1. **发现**：手机经 Bonjour（Android NsdManager / iOS NWBrowser）发现 `_macscreen._tcp`；或扫 Mac 菜单栏二维码；或手动填地址。
2. **连接准入**：TCP 连上后先过局域网守卫（[security.md](details/security.md)），公网/异网段直接拒绝。
3. **握手**：5 秒内必须完成加密 hello（AES-256-GCM 信封，令牌不出明文）；Mac 按令牌/deviceToken 鉴权，成功回 hello-ack（含设备记忆签发、Mac 信息、APK 版本信息）。
4. **会话**：手机订阅视频（可带视口宽与活跃标志），Mac 事件驱动捕获→H.264 硬编→帧外发（带背压丢帧；静止画面零帧，保活由 heartbeat 控制帧承担）；期间手机发送鼠标/滚动/文字/按键/窗口命令，Mac 编排执行并回 ack。
5. **保活与断开**：45 秒无活动断开（活动含服务端对订阅会话每 15s 的 heartbeat 控制帧，纯观看不掉线）；手机 15 秒 ping 保活；熄屏导致的 ping 推迟由客户端重连逻辑兜底。

## 3. 核心数据流

| 流 | 路径 | 说明 |
|---|---|---|
| 视频流 | CaptureController（CGDisplayStream 事件驱动，画面变化才产帧）→ VideoToolbox H.264 硬编（fps=速率上限、quality→码率、宽度再受手机 viewport 约束）→ 0x03 Annex-B 帧 → 手机 MediaCodec 硬解 Surface 直渲（Mock 捕获源产 0x02 JPEG 供 e2e/降级） | 手机退后台 `subscribe{active:false}` 降帧省电；静止画面近零 CPU |
| 控制流 | 手机手势 → 归一化坐标 (0~1) → `mouse/scroll/type-text/press-key` → CommandRouter → InputInjector（CGEvent） | 坐标/滚动方向语义在 [protocol-frame.md](details/protocol-frame.md) 定义，三端一致 |
| 窗口流 | `list-windows` → WindowService（CGWindowList）→ `windows{list}` → `activate-window` | 全屏 Space 切换需「忽略其他应用」，属 Mac 端内部机制 |
| 语音流 | 手机录音 → 识别（系统引擎/云端 REST/本地大模型 API）→ 文本 → `type-text` | 识别全部在手机侧；Android 适配器机制见 [android-client details](subsystems/android-client/details/voice-adapter.md) |
| 日志流 | 手机 AppLog 缓冲 → 每 10s `upload-log` 批量 → Mac 落盘 `logs/phone-logs/` | 上限与轮转规则见 [session-lifecycle.md](details/session-lifecycle.md) |
| 分发流 | debug Mac 本地 APK/文件分享服务（主端口+1）或 release Mac GitHub 最新 Release → 手机按 hello-ack 版本字段提示更新；iOS 直查 GitHub 版本 | 服务规格与更新源见 [mac-agent details/file-share.md](subsystems/mac-agent/details/file-share.md) |
| 防休眠流 | 已鉴权手机会话数变化 → SleepPreventer（IOKit 电源断言）→ 连接期间与断开后 n 分钟保持不休眠/不空闲锁屏 | 机制见 [mac-agent details/sleep-prevention.md](subsystems/mac-agent/details/sleep-prevention.md) |

## 4. 跨端对齐策略（如何保证三端一致）

- **协议字节级一致**：帧编解码与加密信封在三端各自实现，靠**互操作单测向量**（同一组字节断言）与 e2e（真实 TCP：mock Agent ↔ PhoneSimulator / iOS 模拟器脚本）钉死。
- **坐标与手势语义一致**：归一化坐标、letterbox 逆映射、滚动方向（T45「内容跟手」）在三端的纯逻辑模块（Kotlin `MouseMapper`、Swift `MouseMath`/`GestureClassifier`）里各有一份实现 + 对齐测试。
- **Mock 优先**：三端核心逻辑均可在无硬件/无权限环境验证（MockFrameSource、MockInputInjector、FakeConnection、PipeTransport 等），真实权限路径（TCC、相机、麦克风）走人工验证清单（README）。
- **错误语义一致**：`error{code,message}` 错误码是跨端契约；客户端按码做本地化文案（Android `ErrorTexts`）。

## 5. 部署与运行形态

- **Mac 端**：`dist/LAN-Mac-Controller.app`（LSUIElement 菜单栏应用，双击启动）或 `--daemon` 后台（可配 launchd 开机启动）；release/debug 双包共存。权限归属与 mock 降级见 [mac-agent details](subsystems/mac-agent/details/permissions-and-mock.md)。
- **Android 端**：APK 经 Mac 扫码下载或常规渠道安装；versionCode 演进见 task-history。
- **iOS 端**：部署目标 iOS 16.0（T68 起）；真机用 Xcode 自动签名（免费账号 7 天有效）；模拟器可跑 e2e（相机/麦克风不可用）。
- **CI**：打 tag 触发 GitHub Actions（`.github/workflows/release.yml`）跑统一 `scripts/build.sh`，产物挂 Release。

## 6. 上级详细设计范围声明

系统级 details/ 只收录**跨端契约与全局机制**：

- [protocol-frame.md](details/protocol-frame.md)：帧格式、消息目录、加密信封、QR 格式、版本兼容。
- [security.md](details/security.md)：网段准入规则、配对/设备信任/令牌生命周期、握手加密语义。
- [session-lifecycle.md](details/session-lifecycle.md)：鉴权时限、空闲断开、保活、订阅降帧、背压、重连、日志上报。
- [interaction.md](details/interaction.md)：两端交互设计——配对/连接、手势控制、文字/语音输入、文件分发的用户可见交互契约与约束。

各端内部机制（捕获实现、手势识别实现、语音适配器等）由对应子系统文档负责，本页不重复。

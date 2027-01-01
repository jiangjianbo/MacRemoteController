# 子系统概要设计：Mac 端 Agent

> 概览：[overview.md](overview.md) ｜ 跨端契约（协议/安全/会话）见系统级 [details/](../../details/protocol-frame.md)，本文件只描述 Mac 端内部结构与运行机制。

## 1. 进程与运行形态

- **菜单栏模式**（默认 / `dist/LAN-Mac-Controller.app`）：LSUIElement 应用，NSMenu 提供「配对二维码 / 投屏开关 / 防止休眠开关与断开后时长 / 开机启动 / 手机扫码下载 APK / 退出」。
- **`--daemon` 后台模式**：无 UI，配合 launchd 或手工运行。
- 运行选项：`--port N --mock-capture --mock-input --no-mock-fallback --no-bonjour --no-fileshare --info-file PATH --log-file PATH`。默认监听端口 **6607**（文件分享 = 主端口 + 1）；配置可经设置/`--port` 修改；debug 构建端口冲突时自动浮动到系统分配端口，release 构建固定使用默认/配置端口（冲突则启动失败并报错）。
- 连接信息写 `logs/agent-info.json`（pid/port/token/hosts/mock/shareUrl/shareFile），供脚本与用户读取。
- 产物为 universal 双架构（x86_64 + arm64）；release/debug 双 app 包共存（不同 bundle identifier，TCC 身份不同）。

## 2. 组件结构（MacScreenCore）

```
main.swift / Runtime ── 组装与生命周期
   │
   ├─ Protocol/   ProtocolFrame（帧编解码）＋ Messages（JSON 消息构造/解析）
   ├─ Net/        AgentServer（NWListener+Bonjour）→ Connection（NWConnection 适配）
   │              → Session（鉴权状态机/看门狗/背压）→ SessionRegistry（多会话）
   │              → LANGuard（连接准入）
   ├─ Pairing/    PairingService（令牌/QR）＋ HelloCipher（AES-256-GCM 信封）
   │              ＋ DeviceDirectory（设备登记/deviceToken/信任）
   ├─ Capture/    CaptureController → FrameSource 协议
   │                ├ DisplayStreamH264Source（CGDisplayStream 事件驱动 + H264Encoder
   │                │  VideoToolbox 硬编 Annex-B；FrameRateLimiter/BitratePolicy/H264AnnexB 纯逻辑）
   │                └ MockFrameSource（JPEG 测试图，无权限降级目标）
   ├─ Services/   InputInjector（CGEvent 注入；MockInputInjector 记录动作）
   │              WindowService（CGWindowList 列表 + AXRaise/NSRunningApplication 激活）
   ├─ Download/   FileShareServer（HTTP 文件分享）＋ Local/GitHub 更新源（详见 details/file-share.md）
   ├─ Services/   SleepPreventer（IOKit 电源断言，详见 details/sleep-prevention.md）
   ├─ Settings/   SettingsStore（UserDefaults/InMemory）＋ LoginItemManager（launchd plist）
   ├─ CommandRouter（鉴权后命令编排中枢：坐标映射、分发到上述服务、echo 回带）
   └─ Log / PhoneLogStore（手机日志落盘）
```

依赖方向：Net → Pairing/Protocol；CommandRouter → Capture/Services/WindowService；**所有系统 API 组件面向协议定义并有 Mock 实现**（MockFrameSource / MockInputInjector / MockWindowService / InMemoryTokenStore / InMemorySettingsStore / FakeConnection），单测一律跑 Mock。

## 3. 关键数据流

**视频流**：Session 订阅 → CaptureController → DisplayStreamH264Source：CGDisplayStream 画面变化回调 IOSurface（FrameRateLimiter 按 fps 上限放行）→ H264Encoder（VideoToolbox 硬编，宽度 = min(设置 maxWidth, viewportW)，quality→码率）→ AVCC 转 Annex-B（首个访问单元/每个 IDR 内嵌 SPS/PPS）→ SessionRegistry 编码 `ProtocolFrame` 一次后广播给各订阅会话 → Session 发送队列（积压 >3 帧丢最旧）→ 0x03 帧；静止画面系统不推帧（注册表 heartbeat 控制帧保活）。Mock 源产 0x02 JPEG。T87 起 `fps`/`quality` 动态更新（限速间隔、编码器码率/期望帧率）不重建源，仅输出尺寸变化才重启；`SessionRegistry` 用锁保护的会话快照取代逐帧 `queue.sync`。

**保活**：SessionRegistry 每 15s 对 `wantsVideo` 会话广播 `heartbeat` 控制帧并刷看门狗（替代 T64 前的 1fps 心跳视频帧）。

**命令流**：0x01 帧 → Session 解析/鉴权 → CommandRouter：
- `mouse`：归一化坐标 × 屏幕像素 → InputInjector.down/move/drag/up/click/double/right
- `scroll`：像素增量 → wheel 事件注入（方向语义见 [protocol-frame](../../details/protocol-frame.md)）
- `type-text`：unicode 注入（`submit` 追加 Return）；`press-key`：键值+修饰键映射
- `list-windows`/`activate-window`：WindowService（全屏应用激活需「忽略其他应用」离开全屏 Space）
- `mouse`/`scroll` 带 `no-ack:true` 时仍正常注入，成功不回 `ok`（减少连续手势回执），参数错误/注入失败仍回 `error`
- `upload-log`：PhoneLogStore 落盘（规则见 [session-lifecycle](../../details/session-lifecycle.md)）；T87 复用目录/文件句柄并按设备维护已写字节数，轮转时关闭重开，语义不变

**配对流**：菜单栏「配对二维码」→ PairingService 生成 QR（host/port/token/k）→ 手机扫码 → 加密 hello → DeviceDirectory 登记/签发 deviceToken → hello-ack。

## 4. 会话与线程模型

- AgentServer（NWListener）每连接建 Connection → LANGuard 准入 → Session 状态机（AWAIT_HELLO 5s → ACTIVE 45s 看门狗）；规则以系统级 [session-lifecycle](../../details/session-lifecycle.md) 为权威。
- SessionRegistry 维护多设备会话；捕获循环独立于会话（无订阅者时降频/暂停）。广播视频/事件用受锁保护的会话快照（避免逐帧 `queue.sync`），帧编码只在注册表做一次；`NWConnectionAdapter.sendBacklog` 由锁保护跨线程读写；`subscribe` 一次原子应用并只触发一次观看者统计通知。
- 队列模型：网络回调（Network.framework 队列）与捕获/注入分离，命令经 CommandRouter 串行执行避免 CGEvent 竞态。H.264 转换直接消费 `CMBlockBuffer` 连续内存（不先拷贝 AVCC `Data`），编码器 `session/pending/hasEmitted` 加锁，输出回调释放锁后再调用下游。
- 日志：`Log` 复用 `DateFormatter` 并在串行队列异步写 stderr/文件（不阻塞网络/捕获线程）；`FilePhoneLogStore` 复用目录与打开的文件句柄（仍按批同步落盘，测试/退出前可见）。

## 5. Mock 与降级策略（概要）

捕获/输入的权限不可用（TCC 拒绝或未授权）时的行为：默认**自动降级 Mock**（画面为测试图、输入为空操作），`--no-mock-fallback` 改为直接报错；`mock` 状态经 hello-ack/capture-state 告知手机端展示。权限归属规则（终端 vs .app、ad-hoc 重签）的详细设计与人工验证步骤见 [details/permissions-and-mock.md](details/permissions-and-mock.md)。

## 6. 持久化

| 数据 | 位置 |
|---|---|
| 配对令牌、设置项 | UserDefaults（经 SettingsStore 抽象，可 InMemory 替换） |
| 设备目录（deviceId/deviceToken/lastSeen/model/osVersion） | DeviceDirectory（UserDefaults 持久化） |
| 开机自启 | `~/Library/LaunchAgents/com.macscreen.agent.plist`（LoginItemManager 生成/加载/卸载） |
| 运行信息 | `logs/agent-info.json`；手机日志 `logs/phone-logs/`（均不入版本库） |

## 7. 测试与验收

- 单测：`swift test`（协议向量、LANGuard 子网表、Session 状态机、CommandRouter 全 op 编排、plist 生成、QR 可解码回读等，当前 141 个）。
- e2e：`scripts/e2e.sh` 以 `--mock-capture --mock-input` 启动**真实** Agent（真实 TCP/Bonjour/鉴权/路由），PhoneSimulator 走完整流程（含错误 token 反向用例、HTTP 下载断言）。
- 无法自动化：TCC 授权路径（见 [permissions-and-mock.md](details/permissions-and-mock.md)）。

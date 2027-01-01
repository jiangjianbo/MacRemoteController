# AGENTS.md — LAN-Mac-Controller（原名 MacScreen）项目协作规范

本项目是一个「手机遥控 Mac 屏幕」系统：macOS 端把屏幕画面实时投给同网段 Android 手机，
手机可点击屏幕模拟鼠标、向 Mac 当前激活窗口的文本框发送文字/命令，并支持语音输入（本地或大模型转写）。

任何 AI Agent / 开发者在本仓库工作前必须先读本文件，并遵守以下规则。

## 1. 总体架构

```
┌────────────┐   TCP(帧协议)+Bonjour    ┌──────────────┐
│  Android    │ ◄──────────────────────► │ macOS Agent  │
│  手机端      │  发现: _macscreen._tcp    │ 菜单栏/后台    │
└────────────┘  配对: QR / 手动token      └──────────────┘
```

- `mac/MacScreen/`：SwiftPM 工程（Swift 5.6，零第三方依赖，只用系统框架）。
  - `MacScreenCore`（库）：协议、网络、捕获、输入、路由等全部逻辑（可单测）。
  - `MacScreenAgent`（可执行）：入口，`--daemon` 后台模式 / 菜单栏 UI 模式。
  - `PhoneSimulator`（可执行）：模拟手机端的测试客户端，用于端到端测试。
- `android/MacScreenClient/`：Gradle 工程（Kotlin）。
  - `core`：纯 JVM 模块（协议编解码、鼠标映射、语音转写逻辑等），JVM 单测必须全过。
  - `app`：Android 应用（仅当本机有 Android SDK 时才参与构建；无 SDK 时跳过）。
- `scripts/`：统一脚本；仓库根目录有同名快捷入口。
- `logs/`：运行期产物（日志、pid、agent-info.json），不进版本库。
- `task.md`：唯一任务清单。**做任务前从这里取，做完打勾。**
- `操作日志.md`：**每完成一个任务，尾部追加一条日志**（时间、任务、做了什么、测试结果）。
- `docs/`：设计文档体系（入口 `docs/overview.md`，按 `docs/文档规范.md` 自相似结构组织：
  system 级 + mac-agent/android-client/ios-client 三个 subsystems 级）。
  **协议、安全、会话等设计事实以 docs 为权威**，新增/修改跨端机制时先改 docs 再动代码；
  README 只保留使用说明与人工验证清单。

## 2. 核心策略：优先使用操作系统内置能力

凡是操作系统能提供的能力，一律用系统内置组件，不自己造轮子、不引第三方实现：

| 能力 | macOS 方案（内置） | Android 方案（内置/平台标准） |
|---|---|---|
| 屏幕捕获 | CoreGraphics（CGDisplayStream 事件驱动：画面变化才推 IOSurface，静止零轮询；10.15+ 有 CGPreflightScreenCaptureAccess 权限预检） | 不适用（看的是 Mac 画面） |
| 视频编码 | VideoToolbox 硬件 H.264（VTCompressionSession，IOSurface 零拷贝，输出 Annex-B） | MediaCodec 硬解到 Surface 直渲 |
| 图片编码 | NSBitmapImageRep → JPEG（仅 Mock 捕获源） | BitmapFactory 解码（JPEG 通道） |
| 鼠标/键盘注入 | CGEvent（post 到 cghidEventTap，需辅助功能权限） | 不适用 |
| 窗口列表/激活 | CGWindowListCopyWindowInfo + NSRunningApplication/AXRaise | 不适用 |
| 服务发现 | NWListener 自带 Bonjour（`_macscreen._tcp`） | NsdManager |
| 网络 | Network.framework（NWListener/NWConnection） | java.net.Socket |
| 二维码生成 | CoreImage `CIQRCodeGenerator` | 不适用（手机负责扫） |
| 扫码 | 不适用 | CameraX + ML Kit Barcode（平台标准） |
| 语音识别 | 不适用 | 本地：SpeechRecognizer；云端：可配置 REST(OpenAI 兼容) |
| 界面组件 | 不适用 | Material Components M3（androidx.appcompat + com.google.android.material：MaterialToolbar/RecyclerView/Snackbar/BottomSheet/MaterialSwitch/ExposedDropdownMenu，触控目标 ≥48dp） |
| 开机自启 | launchd LaunchAgents plist | 不适用 |
| 持久化 | UserDefaults | SharedPreferences |

例外：协议层为自研的轻量二进制帧（见 §4），两端各自实现并对齐测试。

## 3. 代码规范

- Swift：面向协议 + 依赖注入，**所有涉及系统 API 的组件必须有 Mock 实现**（`MockFrameSource`、
  `MockInputInjector`、`MockWindowService`、`InMemoryTokenStore`、`FakeConnection`、`InMemorySettingsStore`），
  单元测试一律跑在 Mock 上，不依赖真实权限/硬件。
- 纯逻辑（协议编解码、子网计算、坐标映射、launchd plist 生成等）与 IO 严格分离，纯逻辑必须有单测。
- Kotlin：同样约定，`core` 模块禁止依赖 `android.*`（保证 JVM 可测）。
- 不使用 force unwrap 于运行期路径；错误以 `error` 事件或异常上报。
- 注释和日志使用中文，标识符用英文。

## 4. 通信协议（v1）

传输：TCP，一端监听（默认 6607，可在设置/`--port` 修改；debug 构建端口冲突可自动浮动，release 固定使用默认/配置端口），另一端连接。消息为「帧」：

```
偏移  长度  内容
0    2     magic 'M''S' (0x4D 0x53)
2    1     kind: 0x01=JSON 控制, 0x02=JPEG 视频帧(Mock 捕获源), 0x03=H.264 Annex-B 访问单元(真实捕获源)
3    1     flags 保留 (0)
4    4     payload 长度 (uint32 小端)
8    N     payload
```

JSON 控制消息（UTF-8，均为单层对象，请求带 `op`，响应带 `op`；请求可带 `id`，响应原样带回）：

握手加密（T44）：配对密钥随二维码下发（`macscreen://connect?...&k=<64hex>`，QR 为带外
信道，密钥不走网络）；hello 一律为 AES-256-GCM 信封 `{"op":"hello","enc":"v1","data":
base64(12B nonce||密文||16B tag)}`（内层为原 JSON，token/deviceId/deviceToken 不出明文），
hello-ack 同样封信封（deviceToken 不出明文）；解密失败按鉴权失败断开；无密钥无法握手。
握手后的控制消息不含敏感字段，保持明文 JSON。
手机→Mac：hello 信封内层 `{token,deviceName,deviceId?,deviceToken?,model?,osVersion?}`(必须第一条且必须加密；
deviceId 为手机安装级 UUID，首次配对成功后 Mac 按 deviceId 登记设备并签发专用 deviceToken 回传；
后续 hello 只带 deviceToken 即可免扫码直连，同时刷新设备目录的 lastSeen/lastHost；token 与
deviceToken 至少其一；model=手机机型、osVersion=系统版本（如 "Android 15"/"iOS 17.4"，
T51 握手上报，登记进设备目录并在菜单栏设备列表展示；直连同样刷新)、`ping`、`get-status`、
`subscribe{video,active?,viewportW?}`
(active=false=退后台保订阅降帧；viewportW=手机视口宽px，Mac按min(设置,视口)缩放)、
`set-capture{enabled?,fps?,quality?,maxWidth?}`、`list-windows`、`activate-window{windowId}`、
`mouse{action: click|double|right|down|move|drag|up, x, y, no-ack?}`(x,y 为 0~1 归一化坐标)、
`scroll{dx,dy,no-ack?}`(像素增量，T45：dy>0=向下滚/内容上移、dx>0=向右滚；客户端按画面 fit 逆变换
实现「内容跟手」，Mac 端以 wheel 像素单位注入；T87：`no-ack=true` 成功注入不回 `ok`、失败仍回
`error`，客户端可合并未发出的连续 drag/相邻 scroll 且不跨离散事件边界)、`type-text{text,submit?}`、`press-key{key,modifiers?}`、
`upload-log{text}`(T55 调试日志上报：手机把 AppLog 缓冲批量发来，Mac 按设备追加落盘
logs/phone-logs/<设备名>-<deviceId 前8位>.log，每批首行带时间戳，超 1MB 轮转 .old；
单批上限 256KB，未启用时回 log-upload-disabled)。

Mac→手机：`hello-ack{ok,protocol,serverName,mock,deviceToken?,macModel?,apkVersion?,apkCode?,apkPort?,apkUrl?}`
(deviceToken/macModel 仅在配对签发/支持设备记忆时下发；apkVersion/apkCode 由 build.sh 的
apk-version.json sidecar 提供，下载地址二选一：debug Mac 本地文件分享 `apkPort`，release Mac
从 GitHub 最新 Release 取得 `apkUrl`；T46/T80 手机端据此比较版本提示下载安装，老客户端无
这些字段；iOS 连接后直接查询 GitHub 最新 Release 版本)、`error{code,message}`、`pong`、
`status{...}`、`windows{list:[{id,title,appName,x,y,w,h,onScreen}]}`、
`screen-info{width,height,pixelWidth,pixelHeight,fps,quality,maxWidth,mock}`、
`capture-state{enabled,permission,mock}`、`ok{action,echo?}`、`heartbeat`（T64：保活不再
靠 1fps 心跳视频帧——事件驱动捕获静止画面无帧——改为注册表对订阅会话每 15s 广播
heartbeat JSON 控制帧并刷新看门狗；老客户端按 unknown op 安全忽略，其 15s ping 仍喂 Mac）。

安全：连接建立后 5 秒内必须通过 `hello` 鉴权（token 为 32 位 hex，由 Mac 端生成，QR 下发）；
仅允许同网段/回环连接（见 `LANGuard`），公网地址一律拒绝；45 秒无消息断开
（Mac 端对订阅会话的 15s heartbeat 控制帧喂看门狗，T64）。
设备信任（T43）：配对即信任并登记到设备目录；电脑端为每台手机保存上次令牌与生效时间。
直连授权 = 双要素（deviceId + 上次令牌成对匹配，单纯 id 无论信任与否都不能直连）；
非信任设备令牌有效期 8 小时（直连成功自动续期），过期后直连被拒，须重新扫码恢复；
受信任设备的令牌过期不影响直连；菜单栏关闭信任 = 取消过期豁免；删除设备 = 撤销令牌。
防休眠（T78）：已鉴权手机连接期间与全部断开后 n 分钟（默认 30）持有 IOKit 电源断言阻止空闲
休眠/锁屏/屏保；菜单栏开关与断开后时长可配；主动锁屏无法阻止。

## 5. 测试策略

- Swift：`swift test`（XCTest），目标：全部通过。
- Kotlin：`gradle :core:test`（JVM），目标：全部通过。
- 端到端：`scripts/e2e.sh` —— 以 `--mock-capture --mock-input` 启动真实 Agent（真实 TCP/Bonjour/
  鉴权/路由），用 PhoneSimulator 走完整流程：发现信息→连接→鉴权→收 5+ JPEG 帧→鼠标/文本/按键
  命令→断言 echo→错误 token 被拒。
- 无法自动化验证真实系统权限路径（屏幕录制/辅助功能 TCC 弹窗），在 README 中说明人工验证步骤。

## 6. 常用命令

```bash
./build.sh                 # 统一构建（mac + android 尽力而为）+ 单元测试
./clean.sh                 # 统一清理
./start.sh                 # 开发期启动 Mac 端（后台），打印连接信息
./start.sh --foreground    # 前台运行
./stop.sh                  # 停止
./scripts/e2e.sh           # 端到端测试
cd mac/MacScreen && swift test
```

## 7. 环境备注（本机实测）

- macOS 12.7.6 (x86_64)，Xcode 13.4.1，Swift 5.6.1 → swift-tools-version 用 5.6，不要用 5.7+ 特性。
- JDK 17：`/opt/local/Library/Java/JavaVirtualMachines/openjdk17/Contents/Home`（Gradle 用它，
  系统默认 Java 是 1.8，不能跑 Gradle 9）。
- Android SDK：`~/Library/Android/sdk`；Gradle 9.5.1 在 `/opt/local/bin/gradle`。
- 网络可用（maven central / dl.google.com 可达）。

## 8. 工作流硬规则

1. 所有任务先在 `task.md` 中登记；开始做时标记进行中，完成后打 `[x]`，并且已完成任务要移动到 `task-history.md`中。
2. 每完成一个任务，向 `操作日志.md` **尾部追加**一条记录（日期时间、任务名、改动摘要、测试命令与结果）。
3. 遇到无法快速解决的 bug：分解细化（缩小复现→隔离组件→用 Mock 验证→再合并），并在日志中记录根因。
4. 不得引入第三方 Swift 依赖；Android 仅允许平台标准库、§2 表中列出的库，
   以及 androidx.appcompat + com.google.android.material（Material 3 界面组件，T66 经用户批准）。
5. 提交信息/日志使用中文。

# LAN-Mac-Controller

（原名 MacScreen）局域网内把 Mac 屏幕投到 Android/iOS 手机，并在手机上控制 Mac：模拟鼠标（点击/双击/右键/拖动）、向 Mac 焦点窗口发送文字（键盘输入或语音转文字）、激活指定窗口。仅接受**同一局域网同网段**的连接，公网一律拒绝。

## 组成

| 端 | 技术 | 位置 |
|---|---|---|
| Mac 端 | Swift 5.6 / SwiftPM（Network.framework、CGDisplay、CGEvent、CoreImage、launchd、NSMenu） | `mac/MacScreen/` |
| Android 端 | Kotlin（`:core` 纯 JVM + `:app` Android；NsdManager、SpeechRecognizer、CameraX + ML Kit） | `android/MacScreenClient/` |
| iOS 端 | Swift/SwiftUI（部署目标 iOS 16.0；`CoreLogic` 跨平台纯 Swift + `MacScreenClient` app；SFSpeechRecognizer、AVFoundation QR、NWConnection/NWBrowser） | `ios/` |
| 脚本 | 统一 build/clean、开发期 start/stop、端到端测试 | `scripts/` + 根目录垫片 |

**设计文档**：系统与三端的设计事实（协议契约、安全边界、会话规则、各端内部机制）以 [docs/overview.md](docs/overview.md) 为入口的文档体系为权威（按 [docs/文档规范.md](docs/文档规范.md) 组织）；本 README 只保留使用说明与人工验证清单，与设计文档冲突时以 docs 为准。

设计原则：**尽量使用操作系统内置能力，不自己造轮子**。录屏用 CGDisplayCreateImage 快照流，鼠标键盘用 CGEvent 注入，服务发现用 Bonjour/NsdManager，扫码用 CoreImage / ML Kit，开机启动用 launchd LaunchAgents，语音转文字用手机内置 SpeechRecognizer 或用户自配的云端大模型接口。

## 快速开始（Mac 端）

```bash
./build.sh          # 编译 + 单测 + （有 SDK 时）Android 构建
./start.sh          # 开发期启动（默认 mock 模式，MACSCREEN_MOCK=0 关闭）
./stop.sh           # 停止
./clean.sh          # 清理全部构建产物
```

启动后菜单栏出现 MacScreen 图标（或以 `--daemon` 后台运行），连接信息打印在终端和 `logs/agent-info.json`：

```json
{ "pid": ..., "port": 6607, "token": "<32位hex>", "hosts": ["192.168.31.x"], "mock": {...},
  "shareUrl": "http://192.168.31.x:9701/file", "shareFile": "/path/to/LAN-Mac-Controller-debug.apk" }
```

- **扫码配对**：菜单栏「配对二维码」→ 手机 App「扫码连接」对准扫。
- **自动发现**：手机 App「自动发现」列表会列出 Bonjour 广播的 `_macscreen._tcp` 服务。
- **手动**：在手机上输入 IP / 端口 / 令牌。
- **手机扫码下载 APK**：菜单栏「手机扫码下载 APK…」弹出二维码窗口，手机浏览器扫码（或访问该 URL）即可经局域网直接下载客户端 APK，无需数据线/sideStore。默认自动发现构建产物 APK（优先 `dist/LAN-Mac-Controller-debug.apk`，其次 Android 输出目录）；窗口显示文件名、大小与**最后修改时间**，下方「选择文件…」按钮可改为分享**任意文件**（PDF/zip 均可），选完文件名/大小/最后修改时间即时刷新，下载地址不变。

### Mac 端运行方式

- **日常使用**：双击 `dist/LAN-Mac-Controller.app`（或 `open dist/LAN-Mac-Controller.app`）。这是标准应用包（LSUIElement 菜单栏应用），由 LaunchServices 直接启动，**没有终端窗口**；菜单栏出现 🖊🖥 图标。注意：裸可执行文件（如 `dist/MacScreenAgent`）双击时 macOS 会把它交给 Terminal.app 运行从而出现黑色终端窗口，这是裸 Unix 可执行文件的启动行为，与 debug/release 无关 —— 请使用 .app 包。
- **开发调试**：`scripts/start.sh`（debug 构建后台运行，详见下文）；或双击 `dist/LAN-Mac-Controller-debug.app`。
- **版本**：构建同时产出 release 与 debug 两套：`LAN-Mac-Controller.app`（release）与 `LAN-Mac-Controller-debug.app`（debug，identifier `com.macscreen.agent.debug`，可与 release 版共存便于对比）。两者均为 universal 双架构。
- **首次运行授权**：.app 包与裸二进制的 TCC 身份不同，且 ad-hoc 签名每次重建都会变化 —— 从裸二进制切换到 .app 包（或每次重新构建后）首次投屏需在 系统设置 → 隐私与安全性 → 屏幕录制 重新勾选授权，并完全重启应用。

### Mac 端运行选项（Agent 直调）

```
macscreen-agent [--daemon] [--port N] [--mock-capture] [--mock-input]
                [--no-mock-fallback] [--no-bonjour] [--no-fileshare]
                [--info-file PATH] [--log-file PATH]
```

- **芯片支持**：`dist/MacScreenAgent` 为 universal 双架构（Intel x86_64 + Apple Silicon arm64），M1/M2/M3 等 Apple 芯片 Mac 原生运行，无需 Rosetta；代码仅用跨架构系统 API（CGDisplayCreateImage 截屏、CGEvent 注入、launchctl 开机启动），协议层显式定宽字节序，两端互通不受架构影响。某架构构建失败时 build.sh 自动回退单架构产物。

- `--mock-capture` / `--mock-input`：用内置 Mock 替代真实录屏/输入注入（无权限或调试用）。
- 默认策略：真实捕获不可用（缺屏幕录制权限）时自动降级到 Mock，可用 `--no-mock-fallback` 禁止。
- `--no-fileshare`：关闭文件分享服务（默认开启，找到可分享文件时才实际提供下载）。
- **日志**：不传 `--log-file`（Finder 双击 `.app` / launchd）默认写入 `~/Library/Logs/LAN-Mac-Controller/agent.log`，手机日志写入同目录 `phone-logs/`；`scripts/start.sh` 显式写仓库 `logs/agent.log`。菜单栏「打开日志目录」直接打开当前的日志所在目录。更新全链路（本地 APK 版本/缺 sidecar 原因、GitHub 检查结果、hello-ack 下发版本与来源、`GET /file` 下载、手机端 `Update`/`ApkUpdater` 判定与下载进度）都会落盘，便于排查「为什么没提示升级」。
- **GitHub 更新检查（release Mac）与代理**：按 `https_proxy`/`HTTPS_PROXY`/`http_proxy`/`HTTP_PROXY`/`all_proxy`/`ALL_PROXY` 等环境变量优先走代理（`no_proxy`/`NO_PROXY` 例外；支持 http 与 socks5 代理地址，裸 `host:port` 按 http 代理），未设置则直连；代理不可用时自动回退直连并记录原因。GitHub 检查在后台队列执行、失败只记日志并回退本地文件分享 APK，不影响配对/投屏/输入等正常业务。注意 Finder 双击启动继承的是 launchd 环境变量（终端 `.zshrc` 中 export 的不一定生效，可用 `launchctl setenv https_proxy http://127.0.0.1:7890` 后再启动）。**debug 构建不检查 GitHub**（`swift run`/debug `.app`/`scripts/start.sh` 仅用本地文件分享；iOS Debug 构建同样跳过）。

### 开机启动 / 后台

- `--daemon`：无 UI 后台模式（配合 launchd/手工）。
- 菜单栏勾选「开机启动」：写入 `~/Library/LaunchAgents/com.macscreen.agent.plist`（RunAtLoad）。

## 快速开始（Android 端）

```bash
./android-build.sh            # :core 单测（无 SDK 也可）
./android-build.sh --with-app # 连 :app assembleDebug（需 Android SDK）
```

产物：`android/MacScreenClient/app/build/outputs/apk/debug/app-debug.apk`。

环境要求：JDK 17（脚本自动探测 `JAVA_HOME`/常见路径）、Android SDK Platform 35 + Build-Tools 35（AGP 8.13；`sdkmanager "platforms;android-35" "build-tools;35.0.0"` 可补装）、Gradle 9+。

手机操作：

1. 安装 APK，进入主界面 → 用「自动发现」/「扫码」/ 手动填 IP+端口+令牌 →「连接」。
2. 投屏页手势（鼠标类手势发给 Mac，缩放类手势只在本地变换画面、不发指令）：
   - 未缩放：点按=单击、双击=双击、长按=右键、拖动=按住拖动（letterbox 黑边区域不响应）。
   - 双指捏合/张开：缩放画面（以捏合中心为锚点），不发鼠标；缩放态浮动工具栏右端出现「↺ 还原」按钮，点按复位到全屏无缩放。
   - 缩放后单指拖动：平移画面查看细节（越界自动钳制，不发鼠标）；再点按仍=单击 Mac，坐标按缩放逆映射。
   - 投屏页为沉浸式全屏（隐藏系统状态栏/导航栏），缩放平移后 Mac 菜单栏移到屏幕最顶部也能点到；从顶部下滑可临时呼出状态栏。
3. 画面底部是透明浮动工具栏（纯图标 + 无障碍语音描述），从左到右：⏎ 回车开关、≡ 多行编辑、🎤 语音、▦ 窗口列表、⟳ 横竖屏、✕ 断开；缩放态右端动态多出 ↺ 还原。
   工具栏下方单行输入框占大部分面积，右侧 ➤ 图标发送文字到 Mac 当前焦点文本框；⏎ 亮绿时发送后附 Return。
   - 文本超过 3 行（含自动回绕）时：点按文本框自动切到全屏多行编辑模式。
   - 长按文本框直接进入语音输入。
4. 多行编辑模式：全屏编辑框 + 顶部工具栏（⏎ 回车开关、⇲ 回看、🎤 语音、➤ 发送[高亮默认按钮]）；语音识别文本永远插入到光标位置。
   ⇲ 回到查看模式（自动收起键盘看画面）；查看模式点文本框，内容超 3 行又自动回多行编辑。
5. ▦ 窗口列表：列出 Mac 可见窗口标题（限 2 行省略），选择即激活该窗口（聚焦）。
6. 🎤 语音输入：设置里四选一（识别语言跟随界面语言）——「内置语音识别」（系统 SpeechRecognizer；检测到多个引擎时给下拉框，选定按组件绑定不经系统默认。小米/红米/POCO 自动走**小米专用适配器**：直连 MiBrain `com.xiaomi.mibrain.speech`。投屏页语音输入优先走**流式识别**（T65，Android 13+）：本应用自己开麦、把音频管道喂给引擎 （EXTRA_AUDIO_SOURCE + EXTRA_SEGMENTED_SESSION），无引擎弹窗、无 5 秒硬限，可长段连续说话（上限 180 秒），超长结果（≥40 字）自动进多行编辑界面可校对再发送；引擎不支持喂音时自动回退引擎弹窗链路（界面式，单次硬限 5 秒、页面顶部「🎙 请说话 3→2→1」倒计时引导，适合短指令）；设置页「测试语音识别」固定走引擎弹窗短测试链路；其余设备走**标准适配器**，优先离线并自动诊断环境，不可用给针对性指导与「去处理/改用云端」跳转。适配机制与 ROM 差异详见 [voice-adapter 详细设计](docs/system/subsystems/android-client/details/voice-adapter.md)）、「本地识别模型」（离线优先，Android 13+ 可枚举已装/可下载模型）、「云端转写」（OpenAI 兼容 `/audio/transcriptions` 或直接 POST WAV，可配 URL/Key/模型）、「本地大模型 API」（录音 → WAV → 本机/局域网 **OpenAI 兼容端点**的 `chat/completions`（`input_audio`），适配 Google AI Edge Gallery 社区 fork（Edge Server 为 PR #647 能力，官方 Play 版未内置）、Ollama、llama.cpp server 等；填服务地址 → 「检测模型」→ 选模型）。
   非小米国产机（无谷歌框架）用内置/本地识别需：谷歌框架 + Google「Speech Recognition & Synthesis」（com.google.android.tts）+ 系统默认语音识别选 Google + 解除省电冻结，且需可访问谷歌网络——**大陆网络建议直接用云端转写**。设置页顶部显示实际生效的适配器与系统画像，并有「测试语音识别」按钮按表单当前配置实测一次（未保存也生效）。
   麦克风权限：投屏页开始语音、设置页进入时都会检查；缺权限给出提示与「去权限设置/去授权麦克风」按钮（曾选「不再询问」后这是唯一入口）。投屏页点语音权限不足一律给跳转按钮（T56）：本应用缺权限跳本应用设置；本应用权限正常而语音引擎应用（MiBrain/Google 等）被撤了麦克风权限则提示并跳该引擎应用设置页；从设置页授权返回后自动继续刚才的语音。
7. 调试日志上报（T55）：设置页「把调试日志上报给电脑端」默认开启——连接期间手机把本地日志（连接/语音引擎发现与绑定决策/识别错误码/更新判定与下载）每 10 秒批量发给电脑端，落盘到 Mac 日志同目录的 `phone-logs/<设备名>-<deviceId 前8位>.log`（`scripts/start.sh` 为仓库 `logs/phone-logs/`；Finder 启动为 `~/Library/Logs/LAN-Mac-Controller/phone-logs/`；每批首行带时间戳与设备名，超 1MB 自动轮转 .old），电脑端看文件即可排障，无需 adb logcat。
8. 多语言与外观（T62）：界面自动跟随系统语言（内置简体中文与英文，其余回退英文）与系统深色模式（继承厂商主题/动态取色——投屏画面上的浮动工具栏、语音覆盖层等「内容层」保持白字+半透明黑衬底不随主题变化）；设置页新增「语言与外观」——语言可手动指定（跟随系统/简体中文/English），Android 13+ 由系统接管（与「系统设置→应用语言」互通、系统持久化），更低版本应用内记忆并自动重建页面；深色模式可手动指定（跟随系统/浅色/深色），手动值全版本由应用自身按 uiMode 资源限定符覆盖（主题两份：values 浅色 / values-night 深色，厂商 ROM 的系统深色 API 不响应也生效），「跟随系统」时系统亮暗切换随 Activity 重建生效；语音识别语言跟随当前界面语言一起切换（小米适配器中文统一 zh-CN）；连接/语音错误文案全部本地化。全部按钮图标化并附 contentDescription（无障碍服务可读）。
9. 熄屏休眠再解锁后自动重连恢复画面（熄屏期间 ping 被系统推迟，连接可能被 Mac 端空闲看门狗掐断）。

## 快速开始（iOS 端）

功能与 Android 端对齐：投屏 + 手势控制、文字/语音发送、窗口列表、自动发现、扫码连接。部署目标 **iOS 16.0**（iPhone 8 / SE2 及之后机型均可安装），按 Apple HIG 使用系统组件（NavigationStack 导航、「我的电脑」左滑删除、支持 Dynamic Type 与深浅色语义色）。

```bash
./ios-build.sh              # CoreLogic 单测（29 tests）+ 模拟器构建 → ios/MacScreenClient/build/MacScreenClient.app
./build.sh                  # 统一构建会自动带上 iOS（--skip-ios 可跳过）
```

- **模拟器**：`xcrun simctl install booted dist/MacScreenClient.app` 后即可连本机 mock agent 验证全链路。
- **真机**：Xcode 打开 `ios/MacScreenClient/MacScreenClient.xcodeproj`，在 Signing & Capabilities 勾选「Automatically manage signing」并选择个人 Apple ID 团队，插上手机 Run。（免费账号签名 7 天有效；无需付费开发者账号。）
- **模拟器限制**：扫码（相机）与语音识别（麦克风）需真机；模拟器上可用手动 IP/端口/令牌连接，e2e 用 `-autoConnectHost/-autoConnectPort/-autoConnectToken` 启动参数直连。

iOS e2e（模拟器自动化）：启动 mock agent（`--mock-capture --mock-input`），带参数启动 app 后自动连接并执行脚本（点击画面中心 → 发送文字 → 拉窗口列表），事件写入 app 容器 `Documents/e2e.log`，另有首帧 JPEG 与视图层级 dump 供渲染诊断。

## 协议摘要

帧格式、JSON 消息目录、加密信封、QR 格式与版本兼容规则的**权威定义**在设计文档：
[protocol-frame.md](docs/system/details/protocol-frame.md)（安全与设备信任：[security.md](docs/system/details/security.md)；会话/保活/背压/日志上报：[session-lifecycle.md](docs/system/details/session-lifecycle.md)；文件分享服务规格：[file-share.md](docs/system/subsystems/mac-agent/details/file-share.md)）。

速记（详见上述文档）：TCP 二进制帧 `magic 'MS' | kind(01=JSON, 02=JPEG, 03=H.264) | flags | u32 LE length | payload`；握手强制 AES-256-GCM 信封（配对密钥随二维码带外下发，无明文回退）；QR `macscreen://connect?host=..&port=..&token=..&name=..&k=..`；仅同网段/回环可连（公网一律拒绝）；真实捕获为 CGDisplayStream 事件驱动 + VideoToolbox 硬编 H.264（Annex-B，IDR 内嵌 SPS/PPS；Mock 源仍产 JPEG），静止画面零轮询、保活由服务端对订阅会话每 15s 广播 heartbeat 控制帧；视频帧背压丢弃（最多积压 3 帧），45s 空闲断开、手机 15s ping 保活。

## 测试

| 层 | 命令 | 当前状态 |
|---|---|---|
| Mac 单测 | `cd mac/MacScreen && swift test` | 145 tests, 0 failures（含 VT H.264 编码冒烟、FileShare 回环下载集成测试） |
| Android core 单测 | `scripts/android-build.sh`（`:core:test`） | 111 tests, 0 failures |
| iOS CoreLogic 单测 | `scripts/ios-build.sh`（`swift test`） | 37 tests, 0 failures（帧协议/鼠标映射/手势分类跨平台向量） |
| iOS e2e | mock agent + 模拟器自动连接脚本 | connected/帧流/鼠标/文字/窗口列表断言全绿 |
| 端到端 | `./scripts/e2e.sh`（真实 TCP：mock Agent ↔ PhoneSimulator） | HTTP 下载 1 + 正向 14 + 反向 2 + 直连 1 断言全过 |

## 发版（GitHub Actions）

打 tag 即发版，CI 在 GitHub macOS runner 上跑同一条 `scripts/build.sh` 并把产物挂到 Release：

```bash
git tag v0.1 && git push origin v0.1    # 触发 .github/workflows/release.yml
```

产物（命名带版本号 + SHA256SUMS.txt）：

- `MacScreenAgent-vX-macos-universal.zip` — release 裸二进制（x86_64+arm64）
- `LAN-Mac-Controller-vX-macos.app.zip` — release 应用包（双击启动）
- `LAN-Mac-Controller-debug-vX-macos.app.zip` — debug 应用包
- `LAN-Mac-Controller-vX-debug.apk` — Android 客户端
- `MacScreenClient-vX-ios-simulator.zip` — iOS 模拟器包（真机仍需 Xcode 自动签名）

Mock 策略：两端核心逻辑均可在无硬件/无权限环境下验证（MockFrameSource、MockInputInjector、MockWindowService、FakeConnection、PipeTransport、FakeHttpPoster 等）。

## 人工验证清单（自动化覆盖不到的部分）

> 交互行为的设计依据见 [docs/system/details/interaction.md](docs/system/details/interaction.md)（两端交互设计）；验收发现问题先对照该文档判断是缺陷还是设计约定。

- [ ] Mac 端「系统设置 → 隐私与安全性 → 屏幕录制」授权后，真实画面出现在手机。
- [ ] iOS 真机：自动签名安装成功，扫码连接 / 本地语音识别在真机上可用（模拟器无法验证相机与麦克风）。
- [ ] 菜单栏二维码窗口可被手机扫中并一键连接。
- [ ] 手机浏览器扫「手机扫码下载 APK」二维码，经局域网下载 APK 并可安装（对照文件大小）。
- [ ] 手机点击能激活 Mac 上的目标窗口并落到正确位置（对照 Mac 屏幕验证坐标）。
- [ ] 窗口切换双向：普通窗口 → 全屏应用、全屏应用 → 普通窗口都要能切（全屏为当前 Space 时，激活请求必须带「忽略其他应用」才能离开全屏 Space）。
- [ ] 文字发送到 Mac 焦点输入框（试 Notes/浏览器地址栏），含中文与回车提交。
- [ ] 本地语音识别装了离线中文包后可用；云端转写填好 URL/Key 后可用。
- [ ] 设置页三选项齐全：内置语音识别显示当前引擎名，多引擎机型出现引擎下拉框；
      「本地识别模型」下拉框能列出/回退「跟随系统语言」。
- [ ] 麦克风权限引导：拒绝权限后投屏页弹「需要麦克风权限」对话框、「去权限设置」
      能跳到本应用系统设置页；设置页顶部出现红色警告与「去授权麦克风」按钮。
- [ ] 调试日志上报：手机连接后 Mac 日志同目录 `phone-logs/`（`start.sh` 为仓库 `logs/phone-logs/`，Finder 启动为 `~/Library/Logs/LAN-Mac-Controller/phone-logs/`）出现设备日志文件，内容含 ROM 画像与语音绑定决策；设置页关闭开关后不再增长
- [ ] 投屏页语音权限引导（T56）：撤掉应用麦克风权限后点 🎤 出现「需要麦克风权限」对话框且按钮可跳设置；在设置里授权返回后语音自动开始；引擎应用（MiBrain 等）缺麦克风权限时点 🎤 出现「语音引擎缺少麦克风权限」并跳该引擎设置页
- [ ] 语音设置页测试按钮（T57）：选内置识别点「测试语音识别」说话，能弹「识别成功：<所说文本>」；切本地模型/云端模式测试路径各自生效；聆听中再点可提前结束；15s 无结果弹超时提示
- [ ] 设置页测试权限引导（T58）：测试时本应用缺麦克风权限弹「需要麦克风权限」可跳设置；引擎应用缺麦克风权限弹「语音引擎缺少麦克风权限」并跳该引擎设置页
- [ ] 本地大模型转写（T59）：设置页选「本地大模型 API」，服务可达时「检测模型」列出模型、不可达显示失败原因；选支持音频的模型后投屏页 🎤 说话能把转写文本发进 Mac 输入框；三选项回归不受影响
- [ ] 界面式识别（T60）：小米/红米点 🎤 或设置页「测试语音识别」会弹出系统语音引擎的识别弹窗（非后台静默识别）；点击后立刻说短句（如「两个两个两个」）并停顿，2~4 秒内出文本；静音或连续说超 5 秒弹「引擎 5 秒内没有返回结果」说明
- [ ] 流式识别长语音（T65，Android 13+）：投屏页点 🎤 不弹引擎识别窗（覆盖层提示「可长段连续说话」），连续说 10 秒以上再点停，整段文本应插入且 ≥40 字时自动进多行编辑界面；若引擎不支持喂音，AppLog 出现「流式识别不可用…回退」并自动落回引擎弹窗链路（体验同 T60）
- [ ] 说话倒计时（T61）：引擎弹窗弹出后页面顶部出现「🎙 请说话 3→2→1→✋ 停，等待结果…」，数到 0 时停顿，约 4 秒内出文本；结果弹出/取消后倒计时消失；云端/本地大模型模式不出现倒计时
- [ ] 小米/红米真机：设置页显示「本地语音适配器：小米专用」，点 🎤 说话能出中文文本
      （UI 全程「聆听中…」占位属预期，MiBrain 不吐中间结果）；首次失败时按
      `adb logcat -s VoiceRecognizer` 错误码排查（详见 [voice-adapter 详细设计 §9](docs/system/subsystems/android-client/details/voice-adapter.md)）。
- [ ] 非小米设备回归：设置页显示「本地语音适配器：标准通用」，行为与改造前一致。
- [ ] 多语言与外观（T62）：系统语言切 English 全界面变英文（含错误提示）；设置页「语言与外观」手动切语言/深色立即生效且重启保持；系统深色模式切换时界面跟随（厂商主题机验证动态取色继承）；语音识别语言随界面语言切换；API 33+ 真机验证「系统设置→应用语言」与本应用设置互通。
- [ ] 勾选「开机启动」后重启 Mac，Agent 自动运行。
- [ ] 手机离开网段（换热点）后连接被拒绝/断开，Mac 日志出现 LAN 拒绝记录。
- [ ] 平台规范改造（T66~T68）Android：连接页「我的电脑」**左滑出现删除**、删除后 Snackbar
      可「撤销」；设置页各选项改动**即时生效**（无「保存」按钮，退出重进保持）；投屏页工具栏
      图标触控不局促（48dp 目标）、连接失败出现可「重试」的 Snackbar；亮暗 × 中英矩阵回归。
- [ ] 平台规范改造（T66~T68）iOS：「我的电脑」左滑删除；深浅色下输入条/多行编辑随系统色
      （不再恒白/恒黑）；系统「设置→显示与文字大小→更大字体」时界面文字跟随缩放（Dynamic Type）；
      扫码页可「取消」关闭；窗口列表为半高 sheet 可下拉展开；投屏页有「全屏」按钮。
- [ ] 固定监听端口（T79）：Mac 默认监听 6607（`logs/agent-info.json` 的 port 为 6607），设置/`--port` 可改；
      debug 构建端口被占时日志出现「自动浮动端口」且实际端口写入 info；release 构建端口冲突直接启动失败；
      三端连接页端口默认显示 6607。
- [ ] 防休眠（T78）：手机连接期间 `pmset -g assertions` 出现 `MacScreen remote control`（显示+系统两类断言）；
      断开后默认保持 30 分钟再释放；菜单栏可关闭开关/切换 0/5/15/30/60/120 分钟；退出 Agent 立即释放；
      空闲等待超过系统锁屏时间验证不会自动锁屏（主动锁屏不在防护范围）。
- [ ] 更新体验（T80/T81/T83）：debug Mac 可执行文件同目录放新版 APK + `apk-version.json`（versionCode 高于已装版），
      连接后 Android 顶部出现全宽主色更新横幅，点击下载安装；release Mac 从 GitHub 最新 Release 读取 `apkUrl` 下发
      （旧 Release 缺 sidecar 时回退本地分享并在日志说明原因），Android 经该地址下载；iOS 连接后查询 GitHub
      最新 Release，版本更高时顶部出现横幅点击打开 Release 页。Mac 日志（`打开日志目录`）应依次出现本地/GitHub
      版本检查、hello-ack 下发（或未下发原因）、`手机下载文件`/`文件发送完成`；手机日志出现 `I/Update` 收到字段、
      版本比较、开始下载与 `I/ApkUpdater` 进度/完成记录。
- [ ] 扫码下载窗口（T82）：「手机扫码下载 APK…」窗口显示文件名、大小与 `最后修改：yyyy-MM-dd HH:mm`，
      换选文件后最后修改时间即时刷新。
- [ ] 语音闪退回归（T75/T84）：真机（小米/红米）投屏页点 🎤 不再闪退回配对页——流式被拒绝后自动回退
      引擎识别弹窗，AppLog 出现 `I/SpeechActivityProxy: 拉起引擎界面` 且进程不重启。
- [ ] 更新检查代理与容错（T85）：给 release Agent 导出 `https_proxy`/`http_proxy` 后日志出现
      `GitHub 请求使用代理 …`；不设置代理时日志走直连；代理不可用/断网时仅出现失败/回退直连日志，
      配对、投屏、输入与本地 APK 更新不受影响；`NO_PROXY` 命中时直连；debug 版本（`swift run`、
      `LAN-Mac-Controller-debug.app`、`scripts/start.sh`）日志不出现「检查 GitHub 最新 Release」。

## Android 端闪退排查

App 内置全局崩溃捕获：任何未捕获异常会先把堆栈追加写入 crash.log（内部与外部应用专属目录各一份），
无需 adb 即可取证。手机上路径：`Android/data/com.macscreen.client/files/crash.log`
（可经文件管理器/USB 拷出），把内容反馈即可定位问题。

## 已知限制

- macOS 12 上 SpeechRecognizer 的离线识别在手机侧完成，与 Mac 版本无关；云端转写需要网络。
- 屏幕捕获是快照流（可调 fps），非 60fps 低延迟串流；适合控制场景。
- **空闲断开规则**：会话 45 秒无活动会被 Mac 端断开；「活动」包括手机发来的任何请求
  （手势/文字/ping）与视频帧的持续外发——手机挂在不操作纯观看不会掉线。手机端另有
  15 秒一次的 ping 保活。
- LAN 校验基于本机接口地址推断网段，多网卡/VPN 场景以实际路由为准（公网地址仍一律拒绝）。
- **屏幕录制权限归属规则**（macOS 10.15+）：从终端启动 Agent 时，系统把权限归属到**终端应用本身**——需在「系统设置 → 隐私与安全性 → 屏幕录制」勾选你的终端（Terminal/iTerm 等）；用 Finder 双击或 launchd 启动时才归属到 `dist/MacScreenAgent` 二进制。勾选后必须**完全退出并重启** Agent 才生效。无权限时 Agent 会降级为 Mock 视频源并在日志中给出上述指引；`--no-mock-fallback` 可改为直接报错。
- **国产机型语音识别差异**（小米/红米 HyperOS、华为鸿蒙等）：无谷歌移动服务，系统
  SpeechRecognizer 要么不存在、要么由厂商私有服务承接（小米为 MiBrain
  `com.xiaomi.mibrain.speech`，部分需先在小爱同学中同意语音协议，且实际走厂商云端
  而非本地）。小米/红米/POCO 已由小米专用适配器直连 MiBrain（T52，见
  [voice-adapter 详细设计](docs/system/subsystems/android-client/details/voice-adapter.md)），其余厂商仍有前置检测与明确提示，并对厂商服务
  "无响应卡死"做了 8 秒兜底。**非小米国产机型推荐直接使用云端大模型转写**。
- dist 产物为 ad-hoc 签名：**每次重新构建后二进制身份会变化，屏幕录制授权需要重新勾选一次**；如需免重签可用自己的证书签名（`codesign --force --sign <你的身份> dist/MacScreenAgent`）。

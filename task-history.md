# task-history.md — 已完成任务归档

> 规则（AGENTS.md §8）：任务完成后从 task.md 移动到本文件，保留 `[x]` 标记与任务描述。

- [x] T52 本地语音适配器模式（小米真机适配，设计文档 docs/voice-adapter-design.md）：
      启动时采集 ROM 画像（厂商/品牌/机型/Android 版本 + SystemProperties 反射读
      ro.mi.os.version.name / ro.miui.ui.version.name → HyperOS/MIUI 名与版本），
      VoiceAdapterSelector 按画像选适配器：小米系（小米/红米/POCO）走
      XiaomiVoiceRecognizer——isRecognitionAvailable 误报 false 不放弃、读系统设置
      voice_recognition_service 按组件名直接绑定 MiBrain（com.xiaomi.mibrain.speech）
      创建、语言 zh-CN、不带 PREFER_OFFLINE（MiBrain 离线不稳）、不依赖 partial 结果；
      其余走 SystemVoiceRecognizer（原 LocalVoiceRecognizer 行为：跟随系统语言、
      优先离线、严格环境诊断门禁——小米适配器跳过门禁自带兜底）。
      core 纯逻辑（RomProfile/RomDetector/VoiceRecognizer 接口/Selector）+ JVM 单测；
      Manifest 增 queries 声明 RecognitionService（targetSdk 30+ 包可见性过滤，否则
      发现不了 MiBrain）；hello osVersion 升级为「Android 15 · HyperOS 2.0.1」；
      设置页展示生效适配器与系统画像；versionCode 8（1.5-t52）。
- [x] T53 语音设置重构（引擎/模型选择 + 麦克风权限引导）：①语音配置顶部新增
      「内置语音识别（xxx引擎）」——检测本机多个 RecognitionService 提供者时给下拉框
      选择引擎（<queries> 声明后 provider 发现才可用，选定按组件绑定，不经系统默认）；
      ②原「本地识别」改「本地识别模型」——枚举本机离线识别模型（API 33+
      checkRecognitionSupport 的 installed/pending on-device languages，低版本/不支持
      回退「跟随系统」），下拉框选择，运行时 EXTRA_PREFER_OFFLINE + 指定语言；
      ③投屏页与设置页麦克风权限引导：缺权限时提示 + 「去权限设置」跳应用详情页
      （曾拒绝不再弹系统窗的场景直接给跳转）；设置页顶部权限警告 + 授权按钮。
      core 增 VoiceMode（builtin/localmodel/cloud，遗留 "local" 读作 builtin）+ 单测；
      versionCode 9（1.6-t53）。
- [x] T54（提交 630051f）小米识别修复（用户真机反馈：红米 K80 上 Mac 端看不到机型、设置页报
      「Google 不支持中文」、引擎一个都没识别到）：①RomProfile 增 marketName
      （SystemProperties ro.product.marketname，小米系机型存营销名如 "K80"，
      summary 优先显示「Redmi K80」而非内部代号 24xxx）；②小米适配器绑定链在
      「显式指定引擎」之后、系统默认之前插入「优先绑小米系引擎」——用户装了谷歌
      框架后系统默认识别服务可能被切成 Google（无中文离线包 → 报
      ERROR_LANGUAGE_NOT_SUPPORTED），小米设备上应优先用 MiBrain。
      core 单测补 marketName 三例（营销名优先/去重/空白回退）。
- [x] T55 调试日志上报（用户需求：调试版手机程序把日志上报给电脑端存储以便调试）：
      协议新增 phone→Mac `upload-log{text}`（鉴权后可用）；Mac 端 PhoneLogStore
      （协议 + FilePhoneLogStore 落盘 logs/phone-logs/<设备>.log，带时间戳/设备名
      前缀，超 1MB 轮转 .old）+ CommandRouter 路由 + 单测；Android 端 AppLog 环形
      缓冲（包装 android.util.Log + 崩溃栈入库）、连接建立后每 10s 批量上报新增行
      （sendExecutor 线程，8KB 分片），设置页新增开关（默认开）；语音全链路
      （画像/引擎发现/绑定/错误码）接入 AppLog，上报后 Mac 端可直接排障。
      Mac 端 Session 记录 deviceId 供落盘命名；Runtime 按 --log-file 目录接线。
      versionCode 10（1.7-t55）。
- [x] T56 投屏页语音权限引导补全（用户需求：传屏中点语音输入发现没语音权限时也要有跳转按钮）：
      ①识别器报 ERROR_INSUFFICIENT_PERMISSIONS 时不再只弹 toast——本应用缺麦克风权限弹
      现有「去权限设置」对话框；本应用权限正常而语音引擎侧缺权限时，弹「去引擎应用设置」
      跳该引擎包名的系统详情页（适配器记录 boundEnginePkg + onPermissionError 回调）；
      ②跳系统设置授权返回后自动续启语音（pendingVoiceStart 在 onResume 补判）。
      versionCode 11（1.8-t56）。
- [x] T57 语音设置页测试按钮（用户需求）：点按钮按当前表单所选模式/引擎/模型实测
      一次语音识别（未保存也生效）——本机模式经 VoiceRecognizerFactory 走对应适配器
      （接 T56 onPermissionError 权限引导），云端模式用表单里的 URL/Key/Model 现场录音
      （AudioRecord+WavEncoder，上限 30s）经 CloudTranscriber 转写；聆听中再点结束，
      兜底超时（本机 15s / 云端 60s）+ testActive 防迟到回调双触发；结果弹
      「识别成功：<文本>」/「未识别到语音」；缺麦克风权限先弹引导（跳设置）。
      versionCode 12（1.9-t57）。
- [x] T58 设置页语音测试权限引导补全：测试时识别器报权限不足且本应用权限正常
      （引擎应用缺麦克风权限）时，与投屏页 T56 对齐弹「语音引擎缺少麦克风权限」+
      「去引擎应用设置」跳该引擎包名系统详情页（showEngineMicPermissionDialog 复用
      T56 文案），不再只弹 toast；本应用缺权限仍走「需要麦克风权限」跳设置。
      versionCode 13（1.10-t58）。
- [x] T59（提交 122e0a1） 本地大模型转写接入（用户需求：手机装了 Google AI Edge Gallery，在本地部署模型
      中查询其接口，有就接入；适配器模式避免硬编码）。调研结论：官方发布版 Gallery
      尚无内置本地 HTTP API（OpenAI 兼容 Edge Server 为 PR #647，未合并，社区 fork
      提供：XR-stb fork 默认 0.0.0.0:8888，/v1/chat/completions + /v1/models + /health，
      部分分支支持音频输入）。实现：新增语音模式「本地大模型 API」（localllm）——
      core 增 LocalLlmTranscriber（OpenAI 兼容 chat/completions + input_audio WAV，
      base64，模型可空自动经 /v1/models 探测取首个）+ HttpPoster 补 GET；
      设置页第四单选：服务地址（默认 http://127.0.0.1:8888，不硬编码厂商）+
      「检测模型」按钮探测 /v1/models 填充模型下拉；投屏页与设置页测试按钮同路径
      录音→WAV→本地大模型转写；官方 Gallery / 其他 OpenAI 兼容本地服务（Ollama 等）
      一律走同一适配器配置。
- [x] T60（提交见当日日志）界面式语音识别 + 空结果区分截断：XIAOMI 适配器优先走
      ActivityVoiceRecognizer——透明 SpeechActivityProxy 跳拉起引擎自带 RECOGNIZE_SPEECH
      Activity（如 MiBrain .asr.AsrActivity）代收结果，绕过 HyperOS「引擎前台才放行麦克风」
      检查；引擎无界面入口时回退服务式 XiaomiVoiceRecognizer（绑定链收敛为
      preferredEnginePkg：小米系引擎 → 系统登记默认服务）；空结果分类（lastOutcome：RESULT/CANCELED/
      TIMEOUT≥4.7s/NO_SPEECH，TIMEOUT 时说明引擎 5 秒硬限 + 「立刻说短句、说完停顿」）；
      真机逆向确认 MiBrain asr.recv_timeout=5 写死、服务端只在检测到停顿后回结果；manifest 补 RECOGNIZE_SPEECH queries 与跳板 Activity 声明；
      versionCode 15（1.12-t60），dist APK+sidecar 已同步。
- [x] T61 说话倒计时引导（提交见当日日志）：用户实测「只说三遍（≈3 秒）识别率高、
      连续说超 5 秒必超时」，新增 SpeakCountdown——界面式识别拉起引擎弹窗后在本应用
      页面顶部叠加「🎙 请说话 3→2→1→✋ 停，等待结果…」，数到 0 就停顿、留约 1 秒给服务端
      判定结束，避开 MiBrain 5 秒硬限；接入投屏页 🎤 与设置页测试按钮（仅
      ActivityVoiceRecognizer 路径，服务式/云端/本地大模型仍点按结束）；
      versionCode 16（1.13-t61），dist APK+sidecar 已同步。
- [x] T62 多语言补全 + 跟随系统亮暗/主题 + 手动切换语言（提交见当日日志）：
      界面默认跟随系统语言与深色模式；设置页新增「语言与外观」区段——语言下拉
      （跟随系统/简体中文/English）与深色模式下拉（跟随系统/浅色/深色）。实现分层：
      语言 API 33+ 走系统 LocaleManager.setApplicationLocales（系统持久化+自动重建+
      与系统设置互通，manifest localeConfig 声明 zh-CN/en），API 26~32 存 SharedPreferences
      并在 BaseActivity.attachBaseContext 用 createConfigurationContext 覆盖 locale，
      栈内未重建页面按 AppLocale.signature 变化在 onResume 自动 recreate；深色模式
      API 31+ 走 UiModeManager.setApplicationNightMode，更低版本同样经 attachBaseContext
      覆盖 uiMode。主题改 android:Theme.DeviceDefault.NoActionBar（框架自带 DayNight
      变体随 uiMode 切换、继承厂商主题/动态取色），页面级颜色（输入条/状态行/多行
      编辑页/设置页/主界面）全部经 UiTheme 读主题属性（textPrimary/textSecondary/
      colorBackground/colorPrimary），浮在视频/相机上的内容层（浮动工具栏/语音覆盖层/
      更新胶囊/QR 提示/倒计时卡片）保持白字+半透明黑衬底恒定。语音识别语言跟随界面
      语言：SpeechRecognitionConfig.forMode 增 uiLocale/unifyChineseToZhCn，BUILTIN 用
      SpeechLanguage.tagFor（小米中文统一 zh-CN）、云端 SpeechLanguage.iso、本地大模型
      prompt 本地化。core 结构化错误供本地化：MacConnectException(ConnectError)/
      CloseReason(PEER_CLOSED/READ_ERROR/PROCESS_ERROR)/TranscribeException(Code)，
      app 层 ErrorTexts 映射 R.string（33 个新 key，values/values-zh 一一对应），
      NsdDiscovery 错误改 ErrorKind 枚举上移文案。修复：语言/深色下拉原「吞首个回调」
      防御在 AOSP 上会吞掉用户第一次真实选择（setSelection(…,false) 不补发回调），
      改为基准位比较（position==lastPos 才忽略）。验证：:core:test 109 通过、
      Swift 141 / iOS 37 通过、API 29 模拟器矩阵——中文浅色/深色主界面、中文深色
      设置页（语言与外观区段）、应用内切 English 页面重建为英文（prefs 路径）、
      系统切 zh-CN 应用跟随、手动 Dark 在系统浅色下独立生效（含投屏页）、英文浅色
      投屏页真实连接 mock Agent（视频帧+浮动工具栏白字恒定+输入条随深色）；
      versionCode 17（1.14-t62），dist APK+sidecar 已同步。

## T63 文档重构：按 docs/文档规范.md 建立自相似结构文档体系（2026-12-27）

按 docs/文档规范.md（自相似结构文档体系组织规范）重构设计文档，设计树与交付序列（task.md/
task-history/操作日志）严格分离，操作日志仅尾部追加不改既有内容。

**新增设计文档（14 份）：**
- docs/overview.md：项目设计入口——一句话定义、三端组成、文档导航、项目级约束（控制点）
  的权威位置索引（AGENTS.md）、设计树与交付序列关系、推荐阅读路径；
- docs/system/overview.md：系统概览（定位/职责/边界/组成/不做清单）；
- docs/system/design.md：系统概要设计（整体结构图、连接生命周期骨架、六条核心数据流、
  跨端对齐策略、部署形态、上级详细设计范围声明）；
- docs/system/details/protocol-frame.md：帧协议与消息目录权威定义（帧格式、手机→Mac/Mac→
  手机消息全集含字段语义、AES-256-GCM 信封、QR 格式、apk sidecar 版本兼容、演进约束）；
- docs/system/details/security.md：安全边界（LANGuard 规则、令牌体系与设备信任双要素/8h TTL/
  删除撤销、握手加密安全语义、威胁模型小结）；
- docs/system/details/session-lifecycle.md：会话生命周期（状态机与 5s/45s/15s/背压 3 帧/
  256KB/1MB 参数表、订阅降帧、熄屏重连语义、upload-log 规则、修改约束）；
- docs/system/subsystems/mac-agent/{overview,design}.md：进程形态、MacScreenCore 组件结构
  （Protocol/Net/Pairing/Capture/Services/Download/Settings/CommandRouter）、Mock 依赖注入、
  数据流、持久化、测试验收；
- docs/system/subsystems/mac-agent/details/file-share.md：文件分享 HTTP 服务规格（端口+1、
  GET/HEAD /file、256KB 分块、RFC5987、LANGuard 共用、apk sidecar 分发链路）；
- docs/system/subsystems/mac-agent/details/permissions-and-mock.md：TCC 权限归属规则
  （终端 vs .app、ad-hoc 重签失效、完全重启生效）与 Mock 降级策略、人工验证步骤；
- docs/system/subsystems/android-client/{overview,design}.md：core/app 分层、连接发现、
  手势语义表、文本界面、语音四模式概要、多语言外观 T62、辅助链路、测试；
- docs/system/subsystems/ios-client/{overview,design}.md：CoreLogic+app 同构分层、与 Android
  行为对齐（跨平台向量）、iOS 特有 e2e 自动化、模拟器限制。

**迁移：** docs/voice-adapter-design.md → docs/system/subsystems/android-client/details/
voice-adapter.md（git mv，内容未改写；追加 §14 T62 增量「识别语言跟随界面语言」与迁移说明）。

**README 收敛：** 组成表后新增设计文档入口说明（冲突以 docs 为准）；「协议摘要」由完整定义
压缩为速记+权威文档链接；Android 快速开始语音长段落压缩（适配机制细节指向 voice-adapter
详情）；两处旧路径引用更新；测试表数字刷新（Swift 141 / :core 109 / iOS 37，对齐 T62）。

**AGENTS.md：** §1 增加 docs/ 设计文档体系说明（权威位置与「先改 docs 再动代码」约定）。

**不设 decisions/ 与 shared/ 的理由（符合规范「禁止为模板建目录」）：** 项目级约束（内置能力
优先、零第三方依赖、Mock 优先）的权威位置是 AGENTS.md（项目级规范，规范 §11 判定路径）；
三端无共享代码，协议契约由系统级 details 定义，故无公共模块设计单元。

**验证：** docs 内部相对链接与 README/AGENTS 链接脚本检查全部有效（文档规范.md 内两处为
规范示例链接，非真实引用）；旧路径引用仅存于 task.md 迁移描述与迁移说明（符合预期）；
文档树 16 个文件结构符合规范 13.1–13.4 验收标准。

**T63 补充（同日，用户反馈）：** 新增 docs/system/details/interaction.md「两端交互设计」
（系统级 details/，跨端交互契约的权威定义）——§1 交互角色（Mac=菜单栏交互面，手机=连接/
投屏/设置三页面）、§2 配对与连接交互（扫码三入口、直连与 8h 过期恢复、设备信任管理、
免扫码承诺）、§3 投屏手势→Mac 行为映射表（含缩放/平移/还原、letterbox、卡键防护）、
§4 文字输入控件语义表（工具栏/多行切换/回车开关/光标插入/窗口列表）、§5 语音交互
（四模式开始结束方式、倒计时引导、超时与空结果文案区分、两段式权限引导、环境诊断、
测试按钮）、§6 文件分发交互（菜单栏分享窗口、扫码下载、版本更新胶囊）、§7 异常与降级
提示（mock 透出、错误码本地化原则、失败给下一步动作）、§8 五条 UI 控制点（无障碍
contentDescription、i18n 对齐、内容层恒定白字黑衬底、免扫码承诺、两端手势语义对齐）。
docs/overview.md 导航树、system/design.md §6 范围声明、system/overview.md 导航三处同步；
README 人工验证清单头部注明设计依据。链接检查通过。

**T63 补充 2（同日，用户反馈）：** interaction.md 新增 §9「各端页面框架与线框图」（358 行）：
9.1 三端页面框架与跳转总览（Mac 菜单栏+三窗口树、Android 四 Activity+投屏页模式切换与
叠加层、iOS SwiftUI 视图树）；9.2 Mac 端线框——菜单栏动态项（状态行/暂停⇄继续投屏/
开机启动互切）、配对二维码窗口 380×460、手机下载窗口 380×560（QR+选择任意文件+文件信息
即时刷新）、配对设备窗口 620×380（设备表+信任/删除+删除确认文案）；9.3 Android 端线框
——连接页（标题/发现/手动三表单/我的电脑行式列表/语音设置入口，含空态与 toast 拦截）、
投屏页查看模式（VideoView letterbox+更新胶囊右上角+全屏退出按钮+七键浮动工具栏顺序
⏎≡🎤▦⟳⛶✕+spacer+缩放态↺+单行输入条+仅竖屏状态行）、多行编辑模式（顶栏 ⏎👁🎤spacer
➤高亮+全屏编辑框）、叠加层清单、扫码页、设置页全项顺序（权限警告行/四模式 RadioGroup
互斥子表单/回车默认/日志上报开关/适配器与环境诊断信息行/测试按钮/外观区语言+深色下拉/
保存）；9.4 iOS 端线框——ConnectView List 分区结构、ScreenViewer ZStack+底部工具栏
（SF Symbols，🎤录音中变红）、MultilineEditor、SettingsView Form，并明确 iOS 与 Android
的内容差异为有意设计（无本地模型/大模型模式、无日志上报、无语言外观手动切换、无适配器
信息行）。全部线框按源码实测绘制：MainActivity/ScreenActivity/SettingsActivity 视图构建
序列、main.swift 菜单与窗口尺寸、ConnectView/ScreenViewer/SettingsView SwiftUI 结构。
线框定位为「内容与布局契约」，并写明与代码不一致时的处理规则；§1 增加指向 §9 的引导。

## T64 视频管线降耗重构（2026-12-27）
- [x] T64 视频管线降耗重构（目标：单手机连接时 Mac 端 CPU 静止≈0%、活动 1~3%）：
      ①真实捕获改 CGDisplayStream 事件驱动（系统仅在画面变化时推 IOSurface，静止零轮询），
      fps 语义变「速率上限」（FrameRateLimiter 时间倒退防御），删除轮询快照
      CGSnapshotFrameSource 与帧去重闸门；②编码改 VideoToolbox 硬件 H.264（IOSurface
      零拷贝入编码器，Baseline RealTime 无 B 帧，输出 AVCC→Annex-B，IDR/首帧内嵌
      SPS/PPS，quality→码率映射 BitratePolicy（0.12bit/px/帧，夹 256k~20M），缩放由
      捕获/编码器硬件完成，删除 CPU 缩放与 NSBitmapImageRep JPEG 编码）；协议新增
      kind 0x03=H.264 访问单元（Mock 源仍产 JPEG 0x02 供 e2e/无权限降级，广播按
      usingMock 选型）；③心跳语义迁移：静止画面不再有视频帧，SessionRegistry 对订阅
      会话每 15s 广播 heartbeat 控制帧并刷新看门狗（替代 1fps 心跳 JPEG 帧；手机端
      unknown op→Unknown 安全忽略，手机 pingTask 15s 保活不变）；④Android 端
      MediaCodec 硬解（H264VideoDecoder：Surface 直渲零拷贝、低延迟、流内 SPS 拾取
      无需 csd、解码异常等下一个带 SPS 的 AU 自动重建；VideoPane 统一 JPEG/H.264
      双通道与共享视口缩放平移——JPEG 走 canvas 绘制、H.264 走 TextureView 矩阵，
      接口与原 VideoView 一致）+ core 协议 0x03/H264Au Annex-B NAL 扫描与 JVM 单测；
      ⑤PhoneSimulator 0x03 计数断言、iOS MacClient 消费 0x03 保持流同步。
      测试：swift test 145 / :core:test 111 / iOS CoreLogic 37 全过；e2e 17 项断言全过
      （新增「视频帧与编码类型计数一致」）；versionCode 18（1.15-t64），dist APK+sidecar 同步。
- [x] T65 长语音输入（小米 5 秒硬限破解）：新增 StreamingVoiceRecognizer（API 33+
      EXTRA_AUDIO_SOURCE ParcelFileDescriptor 管道喂音 + EXTRA_SEGMENTED_SESSION
      分段会话，应用侧 AudioRecord 采音、关写端即收尾，会话上限 180 秒，无引擎弹窗
      无 5 秒窗口；收尾后 10 秒内部保险）；写端关闭前的无结果错误（引擎不支持喂音/
      自开麦撞 HyperOS 权限墙）自动回退 界面式→服务式重跑会话，调用方无感；工厂
      XIAOMI 链变 流式→界面式→服务式（allowStreaming=false 跳过流式）；配置页语音
      测试固定引擎弹窗短测试链路（5 秒体验不变）；投屏页覆盖层提示「可长段连续说话」
      （倒计时仅界面式）；识别文本 ≥40 字且在单行框时先进多行编辑界面再插入（可校对
      再发送）；云端/本地大模型录音上限 60s→180s。docs voice-adapter.md 新增 §15
      （权威契约与实现/验证要点），README 语音说明与验证清单更新。versionCode 19
      （1.16-t65），dist APK+sidecar 已同步。:core:test + swift test 145 + iOS 37 +
      :app:assembleDebug 全过。
- [x] T70 修复配对后立刻闪退（真机 Xiaomi 24117RK2CC / HyperOS 实测）：T64 VideoPane 对
      TextureView 调 setBackgroundColor → View.setBackgroundColor → setBackground 抛
      UnsupportedOperationException（TextureView 不支持背景 drawable），配对后进入投屏页即崩。
      移除 TextureView 背景调用，黑底改由 VideoPane 容器（FrameLayout）提供。真机无线调试
      验证：进入投屏页不再崩溃（logcat -b crash 无 FATAL、ScreenActivity 正常置顶、H.264
      捕获正常启动），设备直连重连亦正常。
- [x] T71 手机日志补报（用户需求「下次启动先把上次之后的新日志补齐，把日志报全」）：
      AppLog write-through 落盘 filesDir/logs/app.log（崩溃/被杀不丢）+ SharedPreferences
      上报游标（已上报字节偏移），takePending 改从文件游标处取批（FIFO 先补旧账），
      跨启动生效；崩溃栈经既有 ClientApp 崩溃钩子 AppLog.e 进文件随之补报；软轮转
      2MB（追平才轮转）硬轮转 8MB；单批 8KB→64KB 提升补报吞吐。Mac 端 upload-log
      落盘逻辑不变。设计文档 docs/system/subsystems/android-client/details/debug-logging.md
      （权威）。真机验证：两次连接各上报一批（271B/186B），第二批含两次连接之间的
      「连接断开」新日志，补报语义闭环。
- [x] T72 修复真机「一直等待画面」（T64 隐藏缺陷，被 T70 闪退掩盖，T70 修复后首次暴露）：
      TextureView 初始 INVISIBLE → 不可见视图不绘制 → SurfaceTexture 永不创建（onSurfaceTextureAvailable
      不回调）→ h264Surface 恒为 null；而 onH264Frame 在 surface 为空时直接 return，把视图转可见的
      showH264(true) 永远执行不到——死锁，帧被无声丢弃（Mac 端发送正常、手机无任何错误日志）。
      修复：h264View init 即保持 VISIBLE（未激活时被上层 jpegView 黑底+提示盖住，视觉不变）；
      另加防御分支：surface 未就绪时缓存最新 AU、强制转可见、surface 回调补交并打一次性日志。
      versionCode 22（1.19-t72）。
- [x] T73 修复真机画面严重变形：TextureView 先拉伸铺满视图再套矩阵，均匀 scale 变形——
      改为 H264Display 按轴撤销预拉伸，显示与触控同模型（单测交叉验证钉死）。
- [x] T74 测试保障重构：H264Display/SurfaceFrameGate/CursorLogFile 下沉 core + 18 项单测
      （T73 回归断言、T72 丢帧防线、T71 崩溃补报、UTF-8 边界、轮转）；T70 平台契约固化
      docs video-display.md。
- [x] T66 UI 改造文档先行：interaction.md §8 新增平台规范约束（触控目标 48dp/44pt、按钮层级
      filled/tonal/text 与 borderedProminent、列表左滑删除、Dynamic Type）；§9.3/§9.4 线框图按
      Material/HIG 改造后重画（Android 加 MaterialToolbar/分组卡片/左滑删除/Snackbar，iOS 加
      NavigationStack/swipeActions/全屏键）；android-client/design.md 记录 Material 迁移与依赖
      白名单变更；ios-client/design.md 记录部署目标 13→16 与导航迁移；AGENTS.md §2 表/§8.4
      放行 androidx.appcompat + com.google.android.material；README 人工验证清单补 UI 验证项。
- [x] T67 Android 端 Material 3 改造（versionCode 24 / 1.21-t69）：引入 androidx.appcompat 1.7.0
      + material 1.13.0（用户批准），主题 Material3 Light/DayNight 双份，UiTheme 对齐 M3 语义色
      （accent/error 从 appcompat R 取——nonTransitiveRClass），BaseActivity 改 AppCompatActivity
      （QRScanActivity 手动 Lifecycle 桥移除），Insets 避让 + 自适应图标；连接页 RecyclerView +
      左滑删除 + 撤销 Snackbar + 按钮层级；设置页分组卡片 + ExposedDropdown + MaterialSwitch +
      即时生效；投屏页 48dp 工具栏/圆角输入条/失败 Snackbar/BottomSheet；扫码页 Toolbar。
      过程修复两 bug：①手动深色全面失效——T62 的 attachBaseContext uiMode 手动覆盖被
      AppCompatDelegate.attachBaseContext2 的 UNSPECIFIED→FOLLOW_SYSTEM 语义改写（基类换
      AppCompatActivity 后），夜间模式真源迁 setDefaultNightMode（ClientApp 冷启动预设 +
      setNight 同步 + wrap 移除夜间位），模拟器四象限像素矩阵全过（手动深 #141218/手动浅
      #FEF7FF/自动×系统深浅同对）；②设置页启动即崩——dropdownRow 把 dropdown() 返回的裸
      MaterialAutoCompleteTextView 再 addView（已有 TextInputLayout parent），改两 build 函数
      返回 TextInputLayout 外壳。material 1.13（tonal attr 自 1.13 才有）、values-night 用
      DayNight.NoActionBar（无裸名）、TextButton 经 borderlessButtonStyle 映射。
- [x] T68 iOS 端 HIG 改造（部署目标 13→16）：NavigationStack 替换 NavigationView（废弃 API
      清零）、List + .swipeActions 左滑删除、.borderedProminent 主操作、投屏页 44pt 触控 +
      全屏按钮、系统语义色（去硬编码黑/白/蓝）、全量 Dynamic Type、扫码页取消按钮 + 取景
      提示、窗口列表 presentationDetents 半高 sheet、AppIcon/AccentColor 资产；
      requestGeometryUpdate 需 Xcode 14+（本机 13.4.1 不可编译）以等价实现并文档补注记。
      CoreLogic 37/37 + 模拟器构建通过（本批后 iOS 未再改动）。
- [x] T69 全量验证与收尾：swift test 145/145；:core:test 134/134（含 T73/T74 H264Display
      回归）；iOS CoreLogic 37/37（T68 时点）；e2e.sh 断言全 PASS；API 29 headless 模拟器
      亮暗四象限像素矩阵 + 主页/设置页 zh/en × 亮/暗 8 张截图目视全过，左滑删除/即时设置
      UI 驱动验证无崩溃（crash buffer 清零后无新 FATAL）。dist APK（1.21-t69/versionCode 24）
      + apk-version.json sidecar（dist 与构建输出两处）同步。注：树上并行含 T73 真机画面
      几何修复（1.20-t73 曾占位 versionCode 23），其条目由其流程登记。
- [x] T75 修复点击语音必闪退：SpeechActivityProxy（AppCompatActivity）配平台透明主题
      被 AppCompat 主题校验拒绝——改 setTheme AppCompat 系透明主题，真机端到端验证通过。
- [x] T76 语音长按后仍被 5 秒截断（用户复测 T65 流式长语音未生效）：真机 AppLog 实锤完整
      链路——每次会话 StreamingVoice 喂音 MiBrain AsrService 约 40ms 即
      ERROR_INSUFFICIENT_PERMISSIONS（「流式识别不可用（insufficient-permissions）」）→
      按设计自动回退界面式弹窗（引擎 5 秒收音硬限，§12.3）。实验 A：adb
      `appops set com.xiaomi.mibrain.speech RECORD_AUDIO allow` 只改包级运行模式，HyperOS
      隐私层另有 uid 级 `Uid mode: RECORD_AUDIO: foreground`（引擎进程须前台才许收音），
      adb 不可改 → 包级放行后流式仍被拒，墙在 ROM。实验 B：设置指定 Google 引擎
      （com.google.android.tts）流式喂音被 GoogleTTSRecognitionService 接受（无权限墙，
      反证墙为 MiBrain/ROM 专属，T65 §15.2 喂音契约真机成立）但 Google ASR 后端大陆网络
      （无代理）不可达，约 5s 报 network 失败（复测为 5s 空结果优雅收尾）。结论：内置引擎
      长语音在本类设备（大陆网络+HyperOS+MiBrain）无应用层解，长语音现实路径=云端/本地
      大模型转写（T59/T65，最长 180 秒）。修复提示欺骗：工厂返回 Streaming 包装器，覆盖层
      文案按「流式」固定，回退界面式后仍许诺「可长段连续说话」——StreamingVoiceRecognizer
      新增 onFallback(popup) 通知，投屏页回退生效时切回界面式倒计时文案并启动
      SpeakCountdown（回退服务式则保持点按结束文案）。平台路径无 JVM 可测逻辑，按
      T70/T75 先例契约固化 docs voice-adapter.md §17 + 真机回归（手机随后自行锁屏，
      解锁后按日志步骤复验）。
- [x] T77 点投屏页空白区收起输入法（用户需求：点空白非投屏区域应去掉文本框焦点以隐藏
      输入法）：现状梳理——投屏页手势在 Activity.onTouchEvent 统一处理（VideoPane 不消费
      触摸），空白区触摸此前会走手势分类，最终 MouseMapper.normalized 图外判 null 静默
      丢弃（不发 Mac，行为侥幸正确），但文本框焦点与输入法保持不动。修复：ACTION_DOWN
      落在 videoPane 视图矩形外（窗口坐标系 getLocationInWindow 与触点同系比较）→ 整段
      手势序列吞掉（blankGesture 标志，CANCEL 亦复位），ACTION_UP 时 currentFocus 清焦点
      + hideSoftInputFromWindow；视频区内触摸路径不变（仍发 Mac 手势）。纯逻辑矩形判定
      抽 core MouseMapper.insideRect（左闭右开 + 退化视图兜底），新增 2 项单测。
- [x] T78 Mac 防休眠（连接期间 + 断开后 n 分钟，默认 30）：新增 SleepPreventer 状态机 +
      注入式 PowerAssertionProvider/时钟（IOKit 实现持有 PreventUserIdleDisplaySleep 与
      PreventUserIdleSystemSleep 两类断言，每 30s 声明用户活动；Mock 供单测）；设置新增
      preventSleepEnabled（默认开）/ sleepPreventMinutes（默认 30，clamp 0..1440）；
      SessionRegistry 暴露已鉴权会话数回调驱动 Runtime；菜单栏新增「防止休眠」开关与断开后
      时长子菜单（0/5/15/30/60/120 分钟，带当前值勾选）；AgentRuntime.stop() 立即释放断言。
      研究结论：空闲休眠/锁屏/屏保可由电源断言阻止，主动锁屏/登录窗口下 CGEvent 注入仍不可用。
      设计固化 docs/system/subsystems/mac-agent/details/sleep-prevention.md + AGENTS.md §4。
- [x] T79 Mac 固定监听端口默认 6607：Mac/Android/iOS 默认端口与脚本/README/测试断言统一为
      6607（旧版本显式默认 9700 一次性迁移到 6607，用户自定义端口保留）；BuildFlavor 按
      #if DEBUG 区分形态；AgentServer 记录 boundPort，debug 端口冲突自动浮动到系统分配端口、
      release 冲突直接抛错；Runtime 文件分享使用实际端口 +1，info/日志写实际端口；支持设置
      与 --port 覆盖。
- [x] T80 更新源改造：debug Mac FileShareServer 优先分享可执行文件同目录 APK（已知产物名
      优先，其次任意 .apk，再回退构建产物路径），经 apkPort 下发；release Mac 新增
      GitHubReleaseParser/URLSessionUpdateFetcher/GitHubUpdateClient/GitHubUpdateSource
      （latest release + apk-version.json sidecar 解析，10 分钟缓存 + 后台刷新），hello-ack
      新增可选 apkUrl（port=0 时省略 apkPort）；Android core HelloAck 解析 apkUrl + 纯逻辑
      ApkUpdateUrl.resolve（合法 http(s) apkUrl 优先，回退本地 http://<host>:<apkPort>/file），
      ApkUpdater 改按完整 URL 下载；iOS CoreLogic 新增 UpdateCheck（版本比较/GitHub release
      解析/AppUpdateChecker），连接成功后直接查询 GitHub 最新 Release 比较版本。
- [x] T81 手机端升级按钮醒目化：Android 投屏页移除右下角更新胶囊（删除 bg_update_pill.xml），
      改为 screenPane 顶部全宽 MaterialButton 主色填充高亮横幅（≥56dp、加粗 16sp），带下载中
      百分比/安装就绪/失败恢复文案与状态，保留首次自动弹窗一次；iOS ScreenViewer 顶部新增
      全宽主色更新横幅（≥52pt，点击打开 Release 页，全屏按钮下移避让），en/zh 双语文案；
      文档 interaction.md 交互与线框图同步（更新横幅为页面级组件，不属恒定内容层）。
- [x] T82 Mac 手机下载窗口提示文字显示共享文件最后修改时间：`FileShareServer.modificationText`
      本地时区 `yyyy-MM-dd HH:mm`（读取失败「未知」），`showShareWindow` 追加「最后修改：…」；
      新增 FileShareTests 2 项与默认日志路径测试。
- [x] T83 更新提示链路修复与可观测性：更新源/检查/下发/下载全链路日志；无 `--log-file` 时
      默认落盘 `~/Library/Logs/LAN-Mac-Controller/agent.log` 且「打开日志目录」定位到该目录；
      release GitHub 无可用结果时回退本地分享 APK；Android 更新判断/下载写 AppLog；
      versionCode 25（1.22-t84），重建 dist APK 与 sidecar。
- [x] T84 修复最新版手机端点击语音闪退：SpeechActivityProxy 清单主题直接指定
      ProxyTranslucentCompat（T75 契约补强），并同步 dist APK（旧产物停在 T75 修复前）。
- [x] T85 GitHub 更新检查代理与容错：release Mac 按环境变量优先走 http/https/all_proxy
      （支持 socks5、no_proxy 例外），无代理直连；代理失败回退直连；超时/网络/解析失败只记日志
      不影响业务；iOS Debug 同样跳过；单测覆盖代理解析优先级与直连回退。

## 阶段十二：热路径性能优化（Batch 1 + Batch 2）

- [x] T86 视频/协议热路径优化（Batch 1）：
      Android `FrameDecoder` 改偏移/可复用缓冲解码（避免逐帧合并整块拷贝）、`H264Au` 单趟无分配
      扫描与探测（isIDR/hasSps/findNal 不复制全部 NAL，修复尾部 00 00 00 越界）；`H264VideoDecoder`
      非阻塞轮询 + 可响应停止 + 有限 join 释放 codec；Mac `H264AnnexB.convert` 直接消费
      `CMBlockBuffer` 内存不整块拷贝、`prefixingParameterSets` 高效拼接；`H264Encoder` 同步
      session/pending/hasEmitted/finish 并省去多余 AVCC 拷贝；`SessionRegistry.broadcastVideo`
      帧只编码一次后广播、会话快照替代逐帧 queue.sync；`NWConnectionAdapter` backlog 线程安全。
- [x] T87 输入批处理、动态捕获与日志 I/O 优化（Batch 2）：
      Mac `mouse`/`scroll` 支持 `no-ack:true`（成功不回 ok、失败仍 error）；`subscribe` 原子应用
      属性并只触发一次观看者统计通知；捕获源支持 fps/quality 动态更新（输出尺寸不变时不重启）；
      Mac `Log` 复用时间格式化器并异步串行写、`FilePhoneLogStore` 复用目录/写入句柄与字节计数；
      Android `Requests.mouse/scroll` 支持可选 noAck，新增纯逻辑输入合并器并在投屏页合并连续
      drag/scroll（不跨离散事件边界）、批量写出且连续事件带 no-ack；`CursorLogFile`/`AppLog`
      复用追加写入句柄与格式化器保持 write-through/轮转/补报语义；同步协议与设计文档、单测、
      重建 dist APK（versionCode 26 / 1.23-t87）与真机回归验证。

## 阶段十三：语音引擎切换与长语音终审

- [x] T88 语音「还是 5 秒限制」终审 + 引擎切换不串线（用户确认闪退已修但仍有 5 秒限制，
      要求小米/Google 引擎按适配器模式可切换互不混淆）：拉取 MiBrain APK（HyperOS
      3.0.309.0）反汇编终审——AsrActivity 把启动 Intent 原样透传 AsrService，但服务只读
      phoneCallWakeUp/miref 两个 extra，完全没有 EXTRA_AUDIO_SOURCE 处理（总自建
      AudioRecordTask 开自己的麦）；5 秒硬限 = AivsConfig asr.recv_timeout=5 引擎全局配置
      intent 不可覆盖，MiBrain 应用层无解。真机实测 Google 引擎：EXTRA_PREFER_OFFLINE 使
      GoogleTTSRecognitionService 切离线 Soda（AMBIENT_CONTINUOUS 长语音域、无 5 秒限），
      但 MDD 不提供 zh-CN 识别包（error 12，语言包界面里 zh-CN 只有 TTS 语音）且模型下载
      走 *.googleapis.com 被墙——本机两类引擎均无应用层 >5 秒解，长语音维持云端/本地大模型
      （180s）路径。改动：①StreamingVoiceRecognizer 按 preferOffline 附加
      EXTRA_PREFER_OFFLINE；②工厂 engineScopedChain 整条回退链（流式→界面式→服务式）按
      唯一引擎 pkg 解析、新增链尾 EngineBoundRecognizer 严格绑定不跨引擎（显式 Google 不落
      MiBrain 弹窗，默认仍整链 MiBrain 行为不变）；③debug 构建 WAV 喂音测试钩子（adb 无人
      值守验证长语音）+ VoiceModelCatalog 离线模型清单落日志；④docs voice-adapter.md §18
      终审实验与契约固化。验证：真机（24117RK2CC/Android 16）显式 Google 引擎全链 Google、
      默认路径 MiBrain 弹窗真实识别成功/空结果 TIMEOUT 判定、无闪退；build.sh 全量（Mac
      191 测、Android core 全测+APK）；versionCode 27（1.24-t88）已装机。

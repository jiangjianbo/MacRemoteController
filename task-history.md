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

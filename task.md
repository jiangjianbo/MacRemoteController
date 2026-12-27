# task.md — LAN-Mac-Controller（原名 MacScreen）任务清单

> 规则：从上往下按序取任务；开始做时把 `[ ]` 改成 `[~]`，完成后改 `[x]` 并在 `操作日志.md` 尾部追加日志。
> 遇到解不开的 bug → 分解细化（缩小复现→Mock 隔离→再合并），记录根因。

## 阶段一：基础设施
- [x] T01 环境探测（macOS/Swift/Java/AndroidSDK/Gradle/网络）与项目脚手架（目录结构）
- [x] T02 AGENTS.md（协作规范+协议规范）、task.md、操作日志.md

## 阶段二：Mac 端（Swift，MacScreenCore + MacScreenAgent）
- [x] T03 SwiftPM 工程（Package.swift：MacScreenCore/MacScreenAgent/PhoneSimulator/Tests）
- [x] T04 通信协议：二进制帧编解码 FrameDecoder/ProtocolFrame + 单元测试（含分片/粘包/坏魔法数恢复）
- [x] T05 JSON 消息层：Request 解析 / ServerEvent 构造 / WindowInfo / ScreenInfo + 单元测试
- [x] T06 局域网守卫 LANGuard：同网段校验（v4 子网含、v6 /64、回环、公网拒绝）+ 单元测试（注入接口表）
- [x] T07 配对：令牌生成/存储（TokenStore）+ CoreImage CIQRCodeGenerator 二维码 + 单元测试（QR 可解码回读）
- [x] T08 连接抽象 Connection + NWConnectionAdapter（Network.framework 适配，可被 FakeConnection 替换）
- [x] T09 会话 Session：鉴权状态机（hello 超时/错误 token 拒绝/LAN 校验）、心跳看门狗、视频订阅、背压丢帧 + FakeConnection 单元测试
- [x] T10 TCP 服务器 AgentServer（NWListener + Bonjour `_macscreen._tcp` 广播）
- [x] T11 窗口服务 WindowService（CGWindowListCopyWindowInfo 列表 + NSRunningApplication/AXRaise 激活）+ 模型/解析单测 + Mock
- [x] T12 输入注入 InputInjector（CGEvent：鼠标 down/move/drag/up/click/double/right、unicode 文本、按键+修饰键、滚轮）+ 坐标/键值映射单测 + Mock（记录动作）
- [x] T13 屏幕捕获：FrameSource 协议 + CGDisplayCreateImage 快照流实现 + MockFrameSource（CGContext 画测试图）+ JPEG 编码（NSBitmapImageRep，含缩放）+ 权限预检降级 + 单元测试（Mock 源产帧/JPEG 魔数）
- [x] T14 命令路由 CommandRouter：全部 op 编排（鉴权后指令分发、归一化坐标→屏幕坐标、echo 回带）+ 全 Mock 单元测试
- [x] T15 设置存储（UserDefaults/InMemory）+ 开机启动 LoginItemManager（launchd LaunchAgents plist 生成/加载/卸载）+ 单元测试（临时目录+MockProcessRunner）
- [x] T16 入口与运行时：--daemon 后台模式 / 菜单栏 UI（配对二维码窗口、投屏开关、开机启动开关、退出）+ 日志系统 + agent-info.json
- [x] T17 PhoneSimulator 模拟手机客户端（连接/鉴权/收帧/发命令/断言，支持 --bad-token 反向用例）

## 阶段三：脚本与端到端
- [x] T18 统一脚本：build.sh / clean.sh（根目录快捷入口）+ 开发期 start.sh / stop.sh
- [x] T19 端到端测试 e2e.sh：真实 Agent（mock 捕获+mock 输入）↔ PhoneSimulator 全链路（鉴权→视频帧→鼠标→文本→按键→set-capture→错误 token 拒绝），全部通过

## 阶段四：Android 端（Kotlin）
- [x] T20 Gradle 工程：settings/build 脚本，`:core` 纯 JVM 模块（无 SDK 也可测试），`:app` 仅检测到 SDK 时纳入
- [x] T21 core：帧协议编解码（Kotlin 版，与 Swift 端对齐）+ 单元测试（互操作向量：与 Swift 产出字节一致）
- [x] T22 core：消息层（请求构造/响应解析）+ 单元测试
- [x] T23 core：鼠标映射 MouseMapper（letterbox 归一化）+ 手势分类器 GestureClassifier（单击/双击/长按右键/拖动）+ 单元测试
- [x] T24 core：语音 WavEncoder（PCM→WAV）+ CloudTranscriber（OpenAI 兼容 multipart / 通用 JSON，可配置 URL/Key/模型）+ 单元测试（FakeHttpPoster）
- [x] T25 core：MacConnection 连接客户端（Socket 抽象 Transport，可注入管道流测试）+ 单元测试（hello 握手/收帧/错误 token）
- [x] T26 app：AndroidManifest、ClientApp、MainActivity（发现列表/手动/扫码连接）
- [x] T27 app：ScreenActivity（MJPEG VideoView 渲染 + 触摸→click/right/drag、窗口列表激活、文本发送、断线重连）
- [x] T28 app：语音（本地 SpeechRecognizer / 云端录音→WAV→CloudTranscriber）+ 设置页（引擎、云端 URL/Key/模型、采集参数）
- [x] T29 app：QR 扫码配对（CameraX + ML Kit）与手动配对兜底
- [x] T30 Android 构建验证：`:core` 单测通过（38 tests）；`:app` assembleDebug 通过（补装 cmdline-tools + android-35 + build-tools 35）

## 阶段五：收尾
- [x] T31 README.md（使用说明、权限说明、人工验证清单、脚本说明）
- [x] T32 全量回归：swift test（79）+ :core:test（38）+ e2e 复跑（15 断言），全部通过，汇总操作日志

## 阶段六：增强
- [x] T33 手机扫码下载：Mac 端内置极小 HTTP 文件分享服务（LAN 守卫 + 分块流式发送），
      菜单栏二维码：默认自动发现构建产物 APK（dist/ 或 Android 输出目录），
      也支持选择任意文件分享；e2e 增加 HTTP 下载/404 断言
- [x] T34 手势语义重整：双指捏合=本地缩放画面（锚点缩放，不发 Mac）、缩放态单指拖动=平移画面（不发 Mac）、
      两种状态点按仍发单击 Mac（缩放态经 normalizedZoomed 逆映射）、未缩放拖动仍发 Mac 拖动；
      缩放态双指接管时若 Mac 鼠标按下中先补发 up 防卡键；输入框提示改「请输入」。
      含 VideoView 锚定公式 bug（anchoredPan）与 clampPan zoom 感知语义两处修复 + 单测。
- [x] T35 投屏体验四项：①窗口列表只显示标题（无标题回退应用名）且 item 限 2 行省略，点击激活（原有）；
      ②修复熄屏解锁后画面卡「等待画面」——根因是深睡时 Handler ping 被推迟超过 Mac 端 45s 空闲
      看门狗、连接被掐断而客户端无重连：onResume 断线重连/帧停重订阅 + onClosed 2s 后自动重连一次；
      ③缩放态右下角「还原」按钮（复位 zoom/pan，非缩放态隐藏）；④投屏页沉浸式全屏
      （隐藏系统状态栏/导航栏），避免缩放平移后 Mac 菜单栏被 Android 顶栏遮挡无法点击。
- [x] T36 本地语音识别环境自动诊断与安装指导：新增 VoiceDiagnostics 能力发现
      （queryIntentServices 找 RecognitionService 提供者 + voice_recognition_service 默认服务 +
      启用/冻结状态 + Google 组件针对性探测），按「无服务 / 有服务未设默认或被禁用 / 可用」
      三分支给出指导；ScreenActivity 按话筒前拦截并弹诊断对话框（去处理/改用云端一键跳转）；
      SettingsActivity 提示改为动态诊断摘要；识别错误映射补 NETWORK_TIMEOUT 与冻结提示。
- [x] T37 界面改造与多语言：①Android 端多语言（values/strings.xml 英文默认 + values-zh
      简体中文，101 个 key，自动跟随系统语言，其余语言回退英文；语音识别语言同步跟随系统）；
      全部用户可见文案 i18n（含 VideoView 等待提示、QR 扫码、语音诊断、错误 Toast），
      图标按钮附 contentDescription；②投屏页改透明浮动工具栏（纯图标 ⏎≡🎤▦⟳✕，
      缩放态右端动态 ↺ 还原），单行输入框占大面积 + ➤ 图标发送；③文本超 3 行（StaticLayout
      计算自动回绕）点按自动进全屏多行编辑模式（⏎回车开关/⇲回看/🎤语音/➤发送高亮默认按钮），
      长按文本框直接进语音；⇲ 回看自动收键盘；语音文本永远插入光标位置；
      修复 Button 主题 88dp 最小宽把 ✕ 挤出屏（setMinWidth(0)）、EditText onClick 被光标
      放置吞掉（改 OnTouchListener ACTION_UP 后置）、程序化回填文本触发 TextWatcher 弹回
      （paneSyncing 抑制）三处缺陷。e2e 实机验证：英文/中文双 locale 界面、7 按钮、
      自动多行切换、回看收键盘、旋转双向（竖→横→竖）、窗口列表选择激活、长按语音诊断
      对话框、捏合缩放 ↺ 出现/还原消失、多行发送清空。
- [x] T38 工具栏图标语义化重绘：Unicode 字形全面替换为自绘 VectorDrawable（24dp 视口、
      白色线框 stroke 1.4~2 round cap/join，跨机型渲染一致）， ImageButton +
      setImageTintList 动态着色。按需求重绘四枚：窗口列表=2x2 四窗口平铺（各带标题栏）、
      断开连接=开口相向链环+断开斜线（弃用 ✕，两轮迭代：闭合圆环像 % → 改开口链环、
      斜线收拢）、还原缩放=窗口框内 X+四角展开箭头（缩放态动态出现）、多行模式=笔记本纸；
      其余同步统一：回车↵、麦克风、纸飞机发送、旋转弧箭头+实心三角头、回看眼睛；
      多行模式发送按钮蓝底白图标高亮，语音录音态红色 tint。修复查看模式发送按钮
      白 tint 在白色输入条上不可见（改深色 0xFF333333）。e2e 目视验收：查看模式
      6 图标 + 深色发送、多行模式 4 图标 + 蓝底发送、pinch 缩放 ↺ 出现/还原消失，
      全部清晰无渲染异常；:core:test 47 tests 通过，APK 同步 dist。
- [x] T39 iOS 客户端：把 Android 端功能迁移到 iOS（部署目标 iOS 13.0，只用 13 时代
      API 不用 14+ 特性；SwiftUI + UIKit 组件混编，AppDelegate 生命周期）。结构：
      ios/CoreLogic 独立 Swift Package（纯逻辑可 macOS swift test：MouseMath 坐标映射、
      GestureClassifier 手势分类、PairingUri 配对解析、RequestsBuilder 请求构造、
      VoiceCodec WAV/multipart）；app 工程引用 CoreLogic 源文件 + mac 端
      ProtocolFrame.swift/Messages.swift 协议层复用。功能对齐 Android：Bonjour 发现
      （NWBrowser _macscreen._tcp）、扫码配对（AVCaptureMetadataOutput）、手动连接、
      MJPEG 投屏渲染（UIImageView 换帧）、单击/双击/长按右键/拖动/捏合缩放平移
      （本地变换+归一化坐标发送）、浮动工具栏 7 按钮（SF Symbols iOS 13 可用图标）、
      单行输入条 >3 行自动切全屏多行（UITextView）、长按文本框进语音、本地
      （SFSpeechRecognizer）+ 云端（WAV multipart OpenAI 兼容）双引擎、语音插光标、
      窗口列表激活、15s ping/断线重连/帧停重订阅、中英双语、e2e（模拟器连 mock
      agent 9730 全功能自动化断言）。
      完成（2026-11-23）：CoreLogic 29 tests 全过；xcodebuild 模拟器构建通过；
      e2e 全绿（connected→帧流 5fps→mouse click 0.5,0.5→type-text 中文→windows→done
      frames=27，mock agent 日志确认设备连接与视频订阅）；截图目视验收通过（深色
      mock 画面居中、底部 6 图标工具栏、白色输入条+纸飞机）。过程中修 4 个 bug：
      握手超时与 queue 回调竞态致 force-unwrap 崩溃（NSLock+只完成一次去重）、
      e2e token 用错（agent 未采纳 --token，改读 info.json 真值）、SwiftUITextView
      representable 在 iOS 13~15 不采 intrinsicContentSize 致输入条撑满全屏白屏
      （改 SwiftUI 层行数回调驱动 .frame(height:)）、纸飞机黑色图标浮在深色画布
      不可见（白底提到 HStack 整条）。新增 scripts/ios-build.sh 并接入 build.sh/
      clean.sh，dist/MacScreenClient.app（模拟器包）。真机部署：Xcode 自动签名。
- [x] T40 窗口列表看不到全屏 Space 应用（用户反馈：最大化屏幕的 Mac 应用
      不在手机窗口列表中，只能手动切屏才出现）。根因：CGWindowService 用
      CGWindowListCopyWindowInfo(.optionOnScreenOnly) 只枚举当前 Space，
      全屏应用独占独立 Space 故整个漏掉。修复：改 .optionAll 枚举全部
      Space 的窗口（过滤逻辑抽纯函数 filterWindows 供单测），非当前 Space
      窗口由既有 onScreen 字段标记；激活路径不变（app.activate + AXRaise
      对其他 Space 窗口会自动切换）。真实系统验证：此前仅 2 个窗口可见，
      修复后 17 个（iTerm2/微信/Typora/Edge/GitHub Desktop 等全出现）。
      新增 WindowServiceTests 4 项，mac 端 91 tests 全过；dist 已重建。
      注意：运行中的 agent 需重启才会用上新二进制（重建后首次投屏需重新
      勾选屏幕录制授权）。
- [x] T41 GitHub Actions 发版：.github/workflows/release.yml（打 tag v* 或手动触发）。
      两段式：build（macos-15，复用 scripts/build.sh 一条龙：Mac universal 构建+91
      单测、Android :core:test+APK、iOS CoreLogic 29 单测+模拟器包、dist 归集）→
      publish（ubuntu，contents:write，download-artifact + gh release create）。
      CI 环境用 setup-java(temurin 17) + setup-gradle(9.5.1，项目无 wrapper) +
      sdkmanager 补装 platforms;android-35/build-tools;35.0.0。产物 zip 化（裸二进制/
      release 应用包/debug 应用包/APK/iOS 模拟器包，命名带版本号）+ SHA256SUMS.txt。
      **Release v0.1 已发布**（run 45250098839 全绿，agent zip 哈希校验一致）：
      https://github.com/jiangjianbo/MacRemoteController/releases/tag/v0.1
      排障 7 层记录见操作日志.md（permissions 拆分、macos-14 秒取消、iOS @StateObject
      漏网、SE-0436 NSNumber 桥接、publish 无 git 上下文、macOS runner 排队取消、
      XCTest 多次 fulfill 在 Xcode 16 严格化下崩溃）。
- [x] T42 无人观看时 Mac 端 CPU 25%~62%（用户反馈：不在工作页也高 CPU）。根因：捕获
      与订阅者完全解耦——Runtime.start() 只要 captureEnabled 就启动 CGDisplayCreateImage
      定时快照流，抓 2880×1800 → CPU 缩放 → JPEG 编码后投递给 0 个会话全丢弃；手机退
      后台不发 subscribe(false)，且每发一帧刷新 lastActivity，45s 空闲看门狗永不触发。
      修复（按用户两轮修正定案）：①subscribe 增加可选字段 active（退后台不退订只降帧）
      与 viewportW（手机视口宽，Mac 按 min(设置,视口) 缩放），老客户端完全兼容；
      ②SessionRegistry 聚合 ViewerStats（订阅数/anyActive/minWidth）经独立 notifyQueue
      异步回调 CaptureController.setViewers（直接同步调会 queue.sync 回注册表自死锁，
      e2e 曾全挂）；③refresh() 幂等收敛「总开关 && 订阅者>0」启停 + 参数变化重启；
      ④全退后台降 idleFps=1 心跳帧保活（帧流喂看门狗，回前台免重连），且该模式禁用
      帧去重（心跳帧被吞会在深睡下误杀连接）；前台活跃时启用 64×64 灰度签名去重
      （FrameDedupGate 抽纯结构可测），静态画面 CPU 趋近 0；⑤Runtime.start() 不再
      无条件启动捕获；⑥Android onPause 发 active=false / onResume 重发订阅+视口；
      iOS 用前后台通知同构（iOS 13 兼容）。
      单测覆盖（116 Mac + 40 Android core + 29 iOS CoreLogic 全绿）：门控/降帧/视口
      钳制/参数重启/set-capture 门控/去重闸门状态机/Registry 多会话聚合（min/OR/closed
      排除/noop 静默）/Router 字段解析与退订复位/完整 Runtime 双向接线防死锁/六大实机
      场景（正常连接、切后台心跳保活、回前台恢复、重复订阅幂等、杀进程重连自愈、
      骤断网积压丢帧看门狗）；死锁与背压两处做过变异验证（退回旧实现测试必拦）。
      e2e 15 断言全过；dist 已重建。实机实测：零客户端 0.0%（旧 25~44%），
      退后台保活 0.0%（5 秒 6 帧心跳，~214KB/s）。运行中的旧 agent 需重启生效。
- [x] T43 双向记忆：①Mac 端记住扫码配对成功的手机（型号/上次连接 IP+时间），菜单栏
      可查看列表、删除（撤销专用令牌，被删设备必须重新扫码）、设置信任标记；
      ②手机端记住连过的电脑，列表可直连重连（免扫码）与删除记录。
      设计：协议新增可选字段 hello{deviceId, deviceToken, model} / hello-ack{deviceToken,
      macModel}，老客户端完全兼容；首次扫码配对（全局令牌）时 Mac 按 deviceId 注册设备
      并签发专用 deviceToken（hello-ack 下发），后续 hello 用 deviceToken 直连（刷新
      lastSeen）；删除设备 = 撤销专用令牌。Mac 菜单栏新增「配对设备…」列表窗口；
      Android/iOS 新增「我的电脑」列表（点按直连/删除），deviceId 用安装级稳定 UUID。
      信任语义（收尾修正）：配对即信任；受信任设备可用专用令牌免扫码直连，菜单栏关闭
      信任后直连被拒（重新扫码恢复信任）；信任标记参与鉴权，不再是纯展示。
      信任语义（最终版，直连授权流）：电脑端为每台手机保存上次令牌（lastToken）与生效
      时间（tokenIssuedAt）；直连 = 双要素（deviceId + 上次令牌成对匹配，单纯 id 无论
      信任与否都不能直连）；非信任 + 有效令牌直连通过，令牌过期后直连拒绝，重新扫码
      恢复信任并续期；受信任设备令牌过期不影响直连（信任 = 过期豁免）；直连成功自动续期。
      单测 testDirectConnectAuthorizationFlow 覆盖全流程六段，两处变异验证均被拦截。
- [x] T45 双指滑动滚动：手机投屏画面上双指同向平移 = 控制 Mac 当前窗口内容上下/左右滚动
      （内容跟手：上滑=内容上移=向下滚）；双指捏合缩放与双指滚动互斥（一次手势内模式锁：
      中点位移与指距变化谁先超过 slop 谁定型）。配套：Mac 端滚轮注入改像素单位（连续平滑，
      旧「行」单位整数截断会吞小增量）；协议 scroll{dx,dy} 明确为像素增量语义；
      Android core 纯逻辑 TwoFingerTracker/MouseMapper.scrollDelta + 单测；iOS 端同构对齐；
      e2e 增加 scroll 断言；顺带修复双指接管后抬起一指、剩余单指拖动会把 Mac 鼠标
      卡死的边界 bug（cancel 后 onMove 仍可进入拖动态）。
- [x] T46 手机端自动更新：Mac 分享的 APK 带 apk-version.json sidecar（build.sh 用 aapt
      从 APK 提取 versionName/versionCode 生成，随 APK 同落 dist 与 Release 附件）；
      hello-ack 新增可选字段 apkVersion/apkCode/apkPort（老客户端忽略）下发；
      Android 端握手后比较版本，发现新版 → 弹一次确认框 + 画面右下角常驻「新版本」
      胶囊按钮（点击也可下载）：确认后经文件分享服务 GET /file 下载到公共「下载」目录
      （API 29+ MediaStore.Downloads 免权限，26~28 File+存储权限+FileProvider），
      完成后自动拉起系统安装器（缺「安装未知应用」授权先跳设置页，返回自动续装）。
      Manifest 增 REQUEST_INSTALL_PACKAGES / WRITE_EXTERNAL_STORAGE(maxSdk 28) / FileProvider。
- [x] T47 多行编辑文字隐形修复（暗色模式反馈）：主题固定 Light（Theme.Material.Light）
      给 EditText 深色文字，而多行编辑面板硬编码黑底 → 黑字黑底隐形（暗色模式下尤为
      明显）；同类的还有底部状态条（白字坐在主题亮色窗底上）。修复：多行编辑器白字 +
      灰提示、单行输入条显式白底 + 深字/深提示、状态条显式黑底，全部与系统主题解耦；
      versionCode 4（1.2.1-t46）。
- [x] T48 窗口切换从全屏应用切不出去（用户反馈：非全屏→全屏可以，全屏→普通窗口画面
      一直停在全屏应用）。根因：NSRunningApplication.activate 未带
      .activateIgnoringOtherApps——当前活跃的是全屏应用时会拒绝让位（菜单栏看似切换、
      画面停在全屏 Space）；普通应用为活跃方时不拒绝，故单向可用。修复：激活选项加
      .activateIgnoringOtherApps（等价 Cmd-Tab 路径，可离开全屏 Space）；隐藏应用先
      unhide 再激活（activate 不会自动解除隐藏）；README 人工验证清单补全屏双向切换项。
- [x] T49 全屏模式（用户需求）：投屏页工具栏新增「进入全屏」——隐藏底部输入区/状态条/
      浮动工具栏，画面右上角浮动「退出全屏」按钮（半透明衬底）；手势（点击/
      拖动/双指缩放滚动）与投屏行为不变，旋转不丢状态（configChanges 已配）。
      新增 ic_fullscreen / ic_fullscreen_exit 线框图标；versionCode 5（1.3-t49）。
- [x] T50 状态行优化（用户反馈）：①分辨率重复拼接修复——onScreenInfo 原来把分辨率
      逐次「追加」到状态行（screen-info 在重订阅/参数变化时多次下发 → 分辨率重复 N 次），
      改为保存连接基础文案（仅电脑名）、每次 screen-info 到达按 base 重建；
      ②「已连接+分辨率」状态行只在竖屏显示（横屏省出画面空间；连接中/断开/失败提示
      横屏仍可见）；旋转经 onConfigurationChanged 重排可见性（configChanges 不重建）。
      versionCode 6（1.3.1-t50）。
- [x] T44 传输加密：①专用令牌 TTL 改 8 小时；②deviceId/token 握手加密——配对密钥
      随二维码下发（macscreen://connect?...&k=<64hex>，QR 为带外信道，密钥不走网络），
      hello / hello-ack 一律 AES-256-GCM 封信封（{"op","enc":"v1","data":base64(12B nonce
      ||密文||16B tag)}，内层为原 JSON；按用户要求不保留明文回退——无密钥无法握手，
      解密失败明文 error + 断开）；手机端无 pairKey 拒绝连接（提示重新扫码）；
      三端 HelloCipher（CryptoKit / javax.crypto，同格式）+ 单测；PhoneSimulator 全加密
      握手，e2e 跨实现互操作 PASS；变异验证：ack 明文回退被测试拦截。
- [x] T51 握手设备画像：hello 内层新增 osVersion（手机系统版本，如 "Android 15"/
      "iOS 17.4"），model（机型）本就有——三端（Android/iOS/PhoneSimulator）握手统一上报；
      Mac 端 Request 解析 + 设备目录 platform 字段存真实系统版本（原为按名字推断的
      "Android"/"iOS"，缺失时仍退回推断兜底）；配对登记/直连日志带「机型 · 系统版本」；
      直连也刷新（系统升级后免扫码重连即更新目录）；菜单栏设备列表显示「机型 · 系统」；
      单测：Session 登记与直连刷新 / Android core、iOS CoreLogic hello 字段断言；
      e2e（9767 端口手动复刻）PASS，登记日志验证「PhoneSimulator · SimOS 15」；
      versionCode 7（1.4-t51）。
- [x] T62 多语言补全 + 跟随系统亮暗/主题 + 手动切换语言：界面默认跟随系统语言与系统
      深色模式，设置页新增「语言与外观」（语言：跟随系统/简体中文/English；深色模式：
      跟随系统/浅色/深色）；主题改 Theme.DeviceDefault（values/values-night）继承厂商
      主题与动态取色，硬编码颜色全部改主题属性；语音识别语言跟随当前界面语言；
      core 连接错误/关闭原因改结构化码供手机端本地化；语言/深色下拉按基准位比较
      修复吞掉首次选择的问题；API 29 模拟器中/英 × 亮/暗全矩阵验证 + 真实连接投屏通过。

## 阶段七：文档体系
- [x] T63 文档重构：按 docs/文档规范.md（自相似结构文档体系）重构设计文档——建立 docs/overview.md
      设计入口与 system/{overview,design,details} 系统级文档、subsystems/{mac-agent,android-client,
      ios-client} 三端设计单元；docs/voice-adapter-design.md 迁入 android-client details/；
      README 协议摘要/语音长段落等设计事实收敛至 docs 并改为引用；交付序列（task.md/task-history/
      操作日志）保持与设计树分离不动。
      补充（用户反馈）：新增 docs/system/details/interaction.md 两端交互设计（配对连接/手势映射/
      文字/语音/文件分发交互契约 + 五条 UI 控制点），overview/design/系统概览导航三处同步，
      README 人工验证清单标注设计依据。
      补充 2（用户反馈）：interaction.md 新增 §9 各端页面框架与线框图——三端页面清单与跳转
      总览、Mac 菜单栏+三窗口（配对/下载/设备表）、Android 四页面+查看/多行双模式+叠加层、
      iOS 四页面，全部按代码实测结构绘制（含 iOS 与 Android 内容差异注记）。

## 阶段八：性能
- [x] T64 视频管线降耗重构（目标：单手机连接时 Mac 端 CPU 静止≈0%、活动 1~3%）：
      ①真实捕获改 CGDisplayStream 事件驱动（系统仅在画面变化时推 IOSurface，静止零轮询），
      fps 语义变「速率上限」（令牌桶限速），删除轮询快照 CGSnapshotFrameSource 与帧去重闸门；
      ②编码改 VideoToolbox 硬件 H.264（IOSurface 零拷贝入编码器，输出 Annex-B，
      IDR 帧内嵌 SPS/PPS，quality→码率映射，缩放由捕获/编码器硬件完成，删除 CPU 缩放
      与 NSBitmapImageRep JPEG 编码）；协议新增 kind 0x03=H.264 访问单元（Mock 源仍产
      JPEG 0x02 供 e2e/无权限降级）；③心跳语义迁移：静止画面不再有视频帧，注册表对
      订阅会话每 15s 广播 heartbeat 控制帧并刷新看门狗（替代 1fps 心跳 JPEG 帧）；
      ④Android 端 MediaCodec 硬解（TextureView+Surface，SPS 变更自动重建解码器，
      VideoPane 统一 JPEG/H.264 双通道与缩放平移）+ core 协议 0x03/Annex-B 解析单测；
      ⑤PhoneSimulator/iOS MacClient 识别 0x03。全部单测（swift/:core/iOS）+ e2e 通过。

## 阶段九：两端 UI 平台规范改造（用户确认方案后执行）
- [~] T66 UI 改造文档先行：interaction.md §8 新增平台规范约束（触控目标 48dp/44pt、按钮层级、
      列表左滑删除、Dynamic Type）；§9.3/§9.4 线框图按 Material/HIG 改造后重画（Android 加
      MaterialToolbar/分组卡片/左滑删除/Snackbar，iOS 加 NavigationStack/swipeActions/全屏键）；
      android-client/design.md 记录 Material 迁移与依赖白名单变更；ios-client/design.md 记录
      部署目标 13→16 与导航迁移；AGENTS.md §2 表/§8.4 同步（放行 androidx.appcompat +
      com.google.android.material）；README 人工验证清单补 UI 验证项。
- [ ] T67 Android 端 Material 3 改造：①基础设施——引入 androidx.appcompat +
      com.google.android.material（经用户批准），主题迁 Theme.Material3.DayNight.NoActionBar
      （values/values-night 双份，minSdk 26 兜底），UiTheme 对齐 M3 color roles（去硬编码色），
      各页 MaterialToolbar（设置页/扫码页有返回键），WindowInsets 避让（targetSdk 35 强制
      edge-to-edge），投屏页沉浸式改 WindowInsetsController，新增自适应应用图标；
      ②连接页——「我的电脑」改 RecyclerView + ItemTouchHelper 左滑删除 + 撤销 Snackbar，
      列表行 MaterialCardContainer 风格，按钮层级（连接=filled、扫码=filled tonal、其余=text）；
      ③设置页——分组卡片（语音模式/输入行为/外观/诊断），RadioButton→Material 单选行、
      Spinner→ExposedDropdown、CheckBox→MaterialSwitch、错误色走 colorError，保存模型改
      即时生效（去掉保存按钮，与 iOS 对齐），测试按钮改次要样式；④投屏页——浮动工具栏触控
      目标 48dp、输入条圆角填充容器 + 发送钮 accent 圆底、连接/发送失败改 Snackbar（失败带
      重试）、状态行加高适配长文案、窗口列表改 BottomSheet；⑤versionCode 20。
- [ ] T68 iOS 端 HIG 改造（部署目标 13→16）：①NavigationStack 替换 NavigationView，
      废弃 API 清零；②「我的电脑」改 List + .swipeActions 左滑删除；③主操作
      .borderedProminent / 扫码 .borderedProminent(tint)；④投屏页工具栏触控目标 44pt +
      补全屏按钮对齐 Android；⑤输入条/多行编辑页改系统语义色随深浅色（去硬编码黑/白/蓝）；
      ⑥字体全量 Dynamic Type 文本样式；⑦扫码页补取消按钮与取景提示；⑧窗口列表
      presentationDetents 半高 sheet；⑨横竖屏切换改 requestGeometryUpdate 正式 API；
      ⑩新增 AppIcon 与 AccentColor 资产；⑪CoreLogic 测试与模拟器构建回归。
- [ ] T69 全量验证与收尾：:core:test / swift test / iOS CoreLogic 回归全绿；build.sh 全量构建；
      e2e.sh 断言全过；Android 模拟器亮暗 × 中英矩阵 + 左滑删除/即时设置验证（模拟器可用时）；
      iOS 模拟器亮暗双模式目视；dist APK+sidecar 同步；操作日志/task 打勾移历史。
- [x] T72 修复真机「一直等待画面」（T64 隐藏缺陷，被 T70 闪退掩盖，T70 修复后首次暴露）：
      TextureView 初始 INVISIBLE → 不可见视图不绘制 → SurfaceTexture 永不创建（onSurfaceTextureAvailable
      不回调）→ h264Surface 恒为 null；而 onH264Frame 在 surface 为空时直接 return，把视图转可见的
      showH264(true) 永远执行不到——死锁，帧被无声丢弃（Mac 端发送正常、手机无任何错误日志）。
      修复：h264View init 即保持 VISIBLE（未激活时被上层 jpegView 黑底+提示盖住，视觉不变）；
      另加防御分支：surface 未就绪时缓存最新 AU、强制转可见、surface 回调补交并打一次性日志。
      versionCode 22（1.19-t72）。
- [x] T73 修复真机画面严重变形（「顶部压到上三分之一、横向压缩看不清、底部溢出」）：
      TextureView 先把解码缓冲拉伸铺满视图、再套 transform 矩阵——均匀 scale 在宽高比不一致
      的视图上纵向爆拉/横向压扁。改为按轴撤销预拉伸（scaleX=scale*bufW/viewW），显示模型与
      MouseMapper 触控逆映射严格同一模型。
- [x] T74 测试保障重构（用户要求 TDD：每个已发现的问题都要单测钉死）：T73 几何抽 core
      H264Display、T72 surface 门控抽 core SurfaceFrameGate、T71 游标/轮转/UTF-8 抽 core
      CursorLogFile（AppLog 委托），新增 18 项单测含 T73 回归断言与触控映射往返交叉验证、
      T72 丢帧防线、T71 崩溃补报场景；T70 为纯 View 平台行为（无纯逻辑可测），契约固化
      docs/system/subsystems/android-client/details/video-display.md。

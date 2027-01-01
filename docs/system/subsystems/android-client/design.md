# 子系统概要设计：Android 客户端

> 概览：[overview.md](overview.md)。协议/安全/会话行为以系统级文档为权威（本端是客户端实现）；本文描述 Android 端内部结构与运行机制。

## 1. 模块分层

```
:core（纯 JVM，无 android.*）              :app（Android 实现）
┌──────────────────────────┐   调用/回调   ┌────────────────────────────┐
│ Protocol/Messages/HelloCipher│◄──────────│ ClientApp（全局：ROM 画像、  │
│ MacConnection（Socket 抽象   │           │   适配器选定、崩溃捕获）      │
│   Transport 可注入管道流）    │           │ MainActivity（发现/扫码/手动）│
│ MouseMapper（letterbox 归一化│           │ ScreenActivity（投屏/手势/    │
│   +缩放逆映射+滚动增量）      │           │   文本/语音/工具栏/重连）      │
│ GestureClassifier/TwoFinger │           │ SettingsActivity（语音/采集/  │
│ voice/*（模式/画像/云端/本地  │           │   语言外观/测试/日志上报）      │
│   大模型/Wav/SpeechLanguage）│           │ VideoView/NsdDiscovery/      │
│ AppLanguage/SavedMac        │           │ ApkUpdater/UiTheme/AppLocale │
└──────────────────────────┘            └────────────────────────────┘
```

core 只做「纯映射与编码」，全部 JVM 单测；app 负责系统 API 与页面接线。
高吞吐路径（T86/T87）：`FrameDecoder` 采用偏移/压缩缓冲解码（不逐帧合并整块拷贝），
`H264Au` 扫描/`isIDR`/`hasSps` 单趟无分配，`InputCoalescer` 合并待发连续拖动与滚动增量
并批量写出。
界面层用 **Material 3 组件体系**（androidx.appcompat + com.google.android.material，T66 起）：
各页 MaterialToolbar 承担标题与返回导航；列表 RecyclerView、左滑删除、Snackbar、
BottomSheet、ExposedDropdownMenu、MaterialSwitch 均取自该库；触控目标一律 ≥48dp。

## 2. 连接与发现

- **发现**：`NsdDiscovery`（NsdManager，错误改枚举上移文案）；扫码 `QRScanActivity`（CameraX + ML Kit）；手动填三项。
- **连接**：`MacConnection`（Socket 抽象 Transport，可注入管道流测试）——加密 hello（`HelloCipher`，无 pairKey 拒绝连接提示重扫）→ hello-ack（deviceToken 存 `SavedMac` 供直连；apk* 字段交 `ApkUpdater`）。
- **保活/重连**（对应 [session-lifecycle](../../details/session-lifecycle.md) §1/§4）：15s ping；onResume 断线重连/帧停重订阅；onClosed 2s 后自动重连一次（熄屏 ping 推迟兜底，T35）。

## 3. 投屏与手势（核心交互）

- **渲染**：`VideoPane` 双通道（T64：真实捕获 H.264 → `H264VideoDecoder` MediaCodec 硬解到 TextureView Surface 直渲；Mock/降级 JPEG → canvas 绘制），两通道共享视口状态；letterbox 适配；沉浸式全屏（隐藏系统栏，保证 Mac 菜单栏缩放后也能点到，T35）。
- **手势语义**（鼠标类手势发 Mac，缩放类只本地变换画面）：

| 手势 | 行为 |
|---|---|
| 未缩放：点按/双击/长按/拖动 | click/double/right/drag 发 Mac（`GestureClassifier`） |
| 双指捏合/张开 | 以捏合中心为锚点缩放画面（`TwoFingerTracker` + `anchoredPan`），不发鼠标 |
| 缩放态单指拖动 | 平移画面（越界 `clampPan` 钳制），不发鼠标 |
| 缩放态点按 | 仍发单击，坐标经 `normalizedZoomed` 逆映射 |
| 缩放态双指接管且 Mac 鼠标按下中 | 先补发 `up` 防卡键 |

- **滚动**：双指滚动 → `scrollDelta` 按画面 fit 逆变换，实现「内容跟手」（方向语义见 [protocol-frame](../../details/protocol-frame.md)）。
- **输入合并与无应答（T87）**：触摸 MOVE 产生的连续 `drag`/`scroll` 经 `MacConnection.sendBatch` 批量写出；`InputCoalescer` 对尚未发出的相邻 `drag` 只保留最新坐标、相邻 `scroll` 合并 dx/dy，不跨 `down`/`up`/`click`/`double`/`right`/`Raw` 边界合并或重排；连续 `drag`/`move`/`scroll` 携带 `no-ack:true`（离散点击等仍等 `ok`；错误仍回 `error`）；连接写入失败仍弹 Snackbar。
- **H.264 解码（T86）**：`H264VideoDecoder` 输入/输出队列使用非阻塞轮询（空闲短暂让出，不再持锁阻塞 10ms），`stop()` 中断并有限等待 drain 线程后释放 codec，保留异常/failed 后等 SPS 自动重建。
- letterbox 黑边区域不响应鼠标手势。

## 4. 文本输入界面

- 画面底部透明浮动工具栏（自绘 VectorDrawable 线框图标 + 无障碍 contentDescription，触控目标 48dp）：⏎ 回车开关、≡ 多行、🎤 语音、▦ 窗口列表（BottomSheet）、⟳ 旋转、⛶ 全屏、✕ 断开；缩放态右端动态 ↺ 还原。
- 单行输入条为圆角填充容器（主题语义色）+ ➤ 发送；⏎ 亮绿 = 发送后附 Return。
- 文本超 3 行（StaticLayout 自动回绕）点按自动切**全屏多行编辑**（⏎/⇲ 回看/🎤/➤）；长按文本框直接进语音；语音文本永远插入光标位置。
- 连接失败/发送失败等关键错误用 Snackbar（连接失败带「重试」），一般提示用 Toast。

## 5. 语音输入（概要，详见 details）

四模式（设置页三/四选一，`VoiceMode`）：

| 模式 | 路径 |
|---|---|
| `BUILTIN` 内置识别 | 系统 SpeechRecognizer，按 ROM 走适配器（小米专用/标准通用），可选引擎（≥2 个时下拉） |
| `LOCAL_MODEL` 本地模型 | 同引擎 + 强制离线 + 可指定模型语言（API 33+ 枚举已装模型） |
| `CLOUD` 云端转写 | 录音→WAV→OpenAI 兼容 `/audio/transcriptions` |
| `LOCAL_LLM` 本地大模型 | 录音→WAV→本机/局域网 OpenAI 兼容 `chat/completions`（`input_audio`） |

- 适配器路由、小米直连兜底、界面式识别（T60）、说话倒计时（T61）等**详细设计以 [details/voice-adapter.md](details/voice-adapter.md) 为权威**。
- 识别语言跟随界面语言（T62）；麦克风权限两处引导（投屏页/设置页，区分本应用缺权限 vs 引擎应用缺权限，T56/T58）。
- 设置页「测试语音识别」按钮按表单当前配置实测一次（T57），未保存也生效。

## 6. 多语言与外观（T62）

- 语言：默认跟随系统（内置 zh/en，其余回退 en）；手动指定 API 33+ 走系统 `LocaleManager`（与「系统设置→应用语言」互通），低版本 `AppLocale` + `attachBaseContext` 覆盖 + 签名重建。
- 深色：默认跟随系统；手动值全版本由应用经 **`AppCompatDelegate.setDefaultNightMode`**（App 级
  唯一真源，冷启动在 `ClientApp.onCreate` 预设、`AppLocale.setNight` 切档时同步）交
  `values` 浅色 / `values-night` 深色资源限定符解析，主题 **Material 3 DayNight** 继承动态取色
  与厂商配色。T69 修正：基类改 AppCompatActivity 后不能再在 `attachBaseContext` 手动覆盖 uiMode——
  AppCompatDelegate 对未设置 delegate 夜模式的 App 按 UNSPECIFIED→FOLLOW_SYSTEM 语义从
  application 级配置重算夜间位，手动覆盖会被改写为浅色（模拟器四象限实测暴露）。
  页面颜色经 `UiTheme` 读 M3 语义色（primary/onPrimary/surface/error 等，禁止硬编码色值）；
  视频/相机上的**内容层**（工具栏/语音覆盖层/更新胶囊/QR 提示/倒计时）恒定白字+半透明黑衬底。
- 设置页为 Material 3 分组卡片布局（语音模式/输入行为/外观），单选行/下拉/开关均为 Material
  组件，**全部选项即改即生效**（无「保存」按钮，对齐 iOS）；「测试语音识别」为 tonal 次按钮。
- core 结构化错误（`MacConnectException`/`CloseReason`/`TranscribeException` 带码）→ app `ErrorTexts` 本地化映射。

## 7. 辅助链路

- **APK 更新**（`ApkUpdater`）：hello-ack 的 apk* 字段比较 versionCode → 画面右上角更新胶囊 → 经 Mac 文件分享下载安装。
- **调试日志上报**（`AppLog`）：连接期间每 10s 批量 `upload-log`（开关在设置页；规则见 [session-lifecycle](../../details/session-lifecycle.md) §5）。文件写入复用追加句柄，日志行格式化在锁内完成，崩溃补报语义不变。
- **崩溃取证**：全局崩溃捕获把堆栈写 `Android/data/com.macscreen.client/files/crash.log`（内外目录各一份），无需 adb。
- **设备画像**：`DeviceProfileProbe`（厂商/品牌/机型/Android 版本 + SystemProperties 反射读 ROM 属性）→ `RomProfile` → 适配器选择（详见 details）。

## 8. 测试

- `gradle :core:test`：协议/加密/消息/鼠标映射/手势/语音/语言全部 JVM 单测（111），含与 Swift 端互操作向量。
- `:app:assembleDebug` 编译接线验证。
- 行为验证：API 29 模拟器矩阵（中/英 × 亮/暗）、小米真机专项（见 details §9 人工验证清单）、e2e（mock Agent 真实连接）；
  UI 规范项（T66 起）：连接页左滑删除/撤销 Snackbar、设置页即时生效、工具栏 48dp 触控、亮暗 × 中英回归。

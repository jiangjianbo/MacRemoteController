# 设计文档：本地语音识别适配器模式（T52，小米真机适配）

> 状态：已实施（versionCode 8 / 1.5-t52）
> 范围：Android 端 `android/MacScreenClient`（core 纯逻辑 + app 实现）；Mac 端、iOS 端不涉及。

## 1. 背景与问题

App 的「本地识别」语音引擎走 Android 标准 `SpeechRecognizer`。该 API 的实际能力由
系统当前注册的语音识别服务（RecognitionService）决定，而国产 ROM 与 Google 体系差异很大：

- **小米/红米（MIUI / HyperOS）**：默认识别服务是自研 `com.xiaomi.mibrain.speech`
  （MiBrain ASR），不是 Google。真机实测有如下行为差异：
  1. `SpeechRecognizer.isRecognitionAvailable()` 经常误报 `false`——判定逻辑依赖
     Google 语音组件存在与否，MiBrain 明明可用却被判「不可用」，现有代码据此直接放弃；
  2. 系统设置 `Settings.Secure voice_recognition_service` 里登记着 MiBrain 的组件名
     （通常形如 `com.xiaomi.mibrain.speech/.asr.AsrService`），可以绕开可用性判定
     直接按组件绑定创建 recognizer；
  3. `onPartialResults` 往往不回调，中间结果不可依赖，必须「说完整段停麦后才拿最终文本」；
  4. MiBrain 离线包支持不完整，`EXTRA_PREFER_OFFLINE=true` 在无网时可能直接
     `ERROR_NETWORK`，小米上不应携带该参数；
  5. `ERROR_CLIENT` 常见原因是组件没绑对（或首次使用需在小爱同学里同意语音服务协议）。
- **targetSdk ≥ 30 的包可见性过滤**：不声明 `<queries>` 时 `queryIntentServices`
  发现不了 MiBrain 等 RecognitionService 提供者，环境诊断（VoiceDiagnoser）会误报
  「本机没有任何识别服务」。
- **其余设备（带 Google 语音组件的机型）**：现有「跟随系统语言 + 优先离线 +
  严格诊断门禁」路径工作良好，不应被小米的特殊化逻辑影响。

结论：本地识别不能是一条单一实现，需要**按 ROM 选适配器**。

## 2. 目标

1. **App 启动时**采集手机操作系统名称、版本等画像信息，一次性选定本地语音适配器；
2. 适配器模式隔离 ROM 差异：新增一种 ROM 只加一个适配器类 + 一条选择规则；
3. 小米适配器完整吸收上述真机行为差异（兜底绑定、zh-CN、离线参数、partial 依赖）；
4. 纯判定逻辑放 `core` 模块（无 `android.*` 依赖），JVM 单测覆盖；
5. 画像顺带升级握手 `hello.osVersion`：由「Android 15」升级为
   「Android 15 · HyperOS 2.0.1.0」，Mac 端设备目录直接显示 ROM 名与版本（协议不变，
   该字段本就是自由文本，T51 已支持）。

## 3. 架构

```
ClientApp.onCreate（启动，一次）
   │
   ├─ DeviceProfileProbe.profile()          ← app：真实取数
   │     Build.MANUFACTURER/BRAND/MODEL/VERSION.*（公开 API）
   │     + SystemProperties 反射读 ROM 版本属性（隐藏 API，失败优雅降级）
   │     ▼
   ├─ RomDetector.detect(...)               ← core 纯函数：属性表 → RomProfile
   │     romName/romVersion：ro.mi.os.version.name → "HyperOS"（优先），
   │                          ro.miui.ui.version.name → "MIUI"
   │     isXiaomi：厂商/品牌 ∈ {xiaomi, redmi, poco} 或检出小米 ROM 属性
   │     ▼
   └─ VoiceAdapterSelector.select(profile)  ← core 纯函数：画像 → 适配器种类
         isXiaomi → XIAOMI，其余 → GENERIC
         （结果与画像存 ClientApp，全程复用；Log.i 留痕）

ScreenActivity.startVoice（local 引擎，按需）
   │
   └─ VoiceRecognizerFactory.create(activity, kind)
         XIAOMI → XiaomiVoiceRecognizer   （跳过严格诊断门禁，自带兜底）
         GENERIC → SystemVoiceRecognizer  （沿用原严格诊断门禁）
```

分层约定：

| 层 | 内容 | 可测性 |
|---|---|---|
| `core`（纯 JVM） | `VoiceRecognizer` 接口、`RomProfile`、`RomDetector`、`VoiceAdapterKind`、`VoiceAdapterSelector` | `gradle :core:test` 全覆盖 |
| `app` | 取数（`DeviceProfileProbe`）、三个适配器类、工厂、Activity 接线 | assembleDebug + 真机验证 |

core 只见「属性表 → 画像 → 适配器种类」的纯映射；Android API 的脏活
（SystemProperties 反射、SpeechRecognizer 创建）全部留在 app。

## 4. 适配器接口与实现

### 4.1 接口（core）

```kotlin
interface VoiceRecognizer {
    /** 开始聆听；识别结束（成功/失败/取消）回调 onResult，空串=无文本。 */
    fun start(onResult: (String) -> Unit)
    fun stop()      // 停麦等待最终结果
    fun destroy()   // 释放底层资源
}
```

### 4.2 基类骨架（app：`SpeechRecognizerAdapter`）

封装 SpeechRecognizer 的创建/监听/回调样板（原 `LocalVoiceRecognizer` 逻辑），子类只
定制四个差异点：

| 钩子 | SystemVoiceRecognizer（通用） | XiaomiVoiceRecognizer（小米） |
|---|---|---|
| `preflight()` | 严格：`isRecognitionAvailable=false` 即中止并提示 | 放宽：恒放行（该判定在小米上不可信），失败由错误回调兜底 |
| `createRecognizer()` | `createSpeechRecognizer(context)` | 先读 `voice_recognition_service` 按组件名绑定直连 MiBrain；无登记/绑定异常回退默认创建 |
| `languageTag()` | 跟随系统语言（BCP47） | 固定 `zh-CN`（目标场景中文为主，MiBrain 对 zh-CN 支持最好） |
| `preferOffline()` | `true`（有离线包的设备免流量） | `false`（MiBrain 离线不稳，无网可能直接报网络错误） |

统一行为（基类固化）：`EXTRA_LANGUAGE_MODEL=FREE_FORM`、`EXTRA_MAX_RESULTS=1`、
`onResults` 取 `RESULTS_RECOGNITION` 首项回调、`onError` 统一映射为本地化文案
（logcat 留痕错误码：`ERROR_AUDIO`=权限/占用、`NO_MATCH`=没听清、`CLIENT`=组件没绑对）、
`onPartialResults` 不依赖（UI 已有「聆听中…」占位覆盖层）。

### 4.3 小米适配器的创建兜底（核心差异）

```
createRecognizer():
  flat = Settings.Secure.getString(resolver, "voice_recognition_service")
  if flat 非空 && ComponentName.unflattenFromString(flat) != null:
      try return createSpeechRecognizer(context, cn)   // 直接绑 MiBrain，绕开误判
      catch → 记日志，走默认创建
  return createSpeechRecognizer(context)                // 兜底（可能收到 ERROR_CLIENT）
```

`"voice_recognition_service"` 是 framework 隐藏常量，按字面量传递
（与既有 `VoiceDiagnoser` 同款做法）。

### 4.4 门禁策略（ScreenActivity）

- `GENERIC`：沿用现有 `VoiceDiagnoser.diagnose()` 严格门禁——无服务/未设默认/组件被禁用
  都在开始前拦截并给出针对性指导。
- `XIAOMI`：跳过诊断门禁。理由：诊断的「可用」判定与 `isRecognitionAvailable` 同源，
  在小米上同样误报，会拦住本可直连 MiBrain 的设备；小米适配器自身有创建兜底 + 错误
  提示链路，不会静默无反应。

## 5. Manifest 与包可见性

targetSdk ≥ 30 必须声明（否则发现不了 MiBrain 等 RecognitionService 提供者，
诊断与组件绑定都会失效）：

```xml
<queries>
    <intent>
        <action android:name="android.speech.RecognitionService" />
    </intent>
</queries>
```

`RECORD_AUDIO` 危险权限原有运行时申请流程不变（开始语音前检查 + requestPermissions）；
系统识别服务的录音由系统侧转发，无需额外授权。

## 6. 握手集成

`ScreenActivity.connect()` 的 `osVersion` 由
`"Android " + Build.VERSION.RELEASE` 改为 `app.romProfile.osDisplay()`：

- 有 ROM 信息：`Android 15 · HyperOS 2.0.1.0`
- 无 ROM 信息：`Android 15`（与现状一致）

Mac 端零改动（字段为自由文本，登记进设备目录/菜单栏展示）。

## 7. 设置页

「语音引擎」区块顶部展示一行灰字：实际生效的适配器与系统画像，
如「本地语音适配器：小米专用（Xiaomi 23127PN0CC · Android 15 · HyperOS 2.0.1.0）」，
让用户/排障时能确认当前走的是哪条路径。既有环境诊断展示保留。

## 8. 测试策略

| 项 | 方式 |
|---|---|
| RomDetector 检测规则（HyperOS/MIUI/双属性并存/空白属性/非小米） | `gradle :core:test` |
| isXiaomi 判定（Xiaomi/redmi/POCO 品牌、无品牌有 ROM 属性、都无） | 同上 |
| VoiceAdapterSelector 映射 + osDisplay/summary 文案 | 同上 |
| app 编译接线 | `gradle :app:assembleDebug` |
| 小米真机（无法自动化，见 §9） | 人工 |

## 9. 人工验证清单（小米真机）

1. 真机小米/红米（勿用模拟器），首次使用授予麦克风权限；
2. 启动 App 后 `adb logcat -s ClientApp` 应出现
   `ROM 画像：Xiaomi <机型> · Android <x> · HyperOS <v> (API <n>)，本地语音适配器：小米专用`；
3. `adb shell settings get secure voice_recognition_service` 应输出
   `com.xiaomi.mibrain.speech/...`（空则 MiBrain 未启用，需在小爱同学里同意语音协议）；
4. `adb shell pm query-intents --action android.speech.action.RECOGNIZE_SPEECH`
   查看本机注册的识别服务；
5. 投屏页点 🎤 说话 → 松开，应出中文文本进 Mac 焦点输入框；UI 全程显示「聆听中…」
   （MiBrain 不吐中间结果，属预期）；
6. `adb logcat -s VoiceRecognizer` 看错误码：`ERROR_AUDIO`=权限/占用、
   `ERROR_NO_MATCH`=没听清、`ERROR_CLIENT`=组件没绑对/未同意协议；
7. 断网重试：MiBrain 离线支持不稳，失败报网络类错误属预期（可切云端转写兜底）；
8. 非小米设备回归：适配器应显示「标准通用」，行为与改造前一致（跟随系统语言、优先离线、
   严格诊断门禁）。

## 10. 不做的事（边界）

- 不做「边说边出字」：MiBrain partial 不回调，需要流式中间结果应换云端方案或自做
  VAD 分段，不在本次范围；
- 不引第三方 ASR SDK（Vosk/Sherpa-ONNX 等）：AGENTS.md 禁第三方 Swift 依赖、Android
  仅平台标准库，且长录音/方言场景未出现；
- 不做长语音连续听写：SpeechRecognizer 定位短句听写，连续场景由用户分段触发；
- Mac/iOS 端不改动（iOS 端语音走 SFSpeechRecognizer，体系不同，适配器思路可复用）。

## 11. T53 增量：引擎/模型选择与麦克风权限引导（1.6-t53）

在 T52 适配器架构之上，把「本地语音」的选择权交给用户，并补齐权限引导。

### 11.1 语音模式三选一（设置页）

| 模式 | 单选项文案 | 行为 |
|---|---|---|
| `BUILTIN` | 内置语音识别（xxx引擎） | 系统 SpeechRecognizer 路径（T52 适配器），可选引擎 |
| `LOCAL_MODEL` | 本地识别模型 | 同一引擎但强制 `EXTRA_PREFER_OFFLINE` + 可指定模型语言 |
| `CLOUD` | 云端转写 | 录音 → WAV → OpenAI 兼容接口（原样） |

- 存储沿用 `voiceEngine` 键；core 新增 `VoiceMode`（纯逻辑可单测），遗留值
  `"local"` 读作 `BUILTIN`——老用户升级后识别路径不变（有 JVM 单测钉死）。
- 运行配置经 `SpeechRecognitionConfig`（enginePkg / languageTag / preferOffline，
  三者缺省回退适配器默认）传入适配器，T52 的默认行为全部保留。

### 11.2 引擎选择（BUILTIN 顶部项）

- `VoiceEngines.list()`：经 `<queries>` 声明发现本机全部 RecognitionService 提供者
  （厂商本地化标签、启用状态、是否系统默认）；**仅检测到 ≥2 个可用引擎时显示下拉框**。
- 下拉框首项固定「系统默认引擎」（存空值 = 不显式绑定，走 T52 兜底链路），其余为
  各引擎；选定后 `VoiceEngines.resolve()` 解析组件名，适配器按组件直接绑定
  （不经系统默认判定；两个适配器的 createRecognizer 均支持）。
- 单选项文案动态显示生效引擎名：设置指定 > 系统默认登记 > 第一个可用引擎。

### 11.3 本地识别模型（LOCAL_MODEL 下拉框）

- 枚举本机离线识别模型用平台标准途径：API 33+ `SpeechRecognizer.checkRecognitionSupport`
  → `RecognitionSupport`（`installedOnDeviceLanguages`/`pendingOnDeviceLanguages`，
  均为 BCP47 tag 列表；显示名经 `Locale.forLanguageTag` 还原）。
- 下拉框首项固定「跟随系统语言（离线优先）」；已装模型排在可下载模型之前，每项标注状态。
- 低版本（<API 33）、引擎不支持或 4 秒超时不回调 → 仅保留首项并给出说明
  （模式本身仍以 EXTRA_PREFER_OFFLINE 请求引擎离线识别，不受枚举能力影响）。
- 注意：`RecognitionSupportCallback` 除了 `onSupportResult` 还有抽象方法 `onError`，
  查询过程中的识别错误经同 `SpeechRecognizer` 的 `RecognitionListener.onError` 回报，
  两处都按兜底收尾并销毁 recognizer。

### 11.4 麦克风权限引导（两处）

- **投屏页**：开始语音前缺权限 → 首次仍走系统授权弹窗；被拒（含「不再询问」，
  用 `shouldShowRequestPermissionRationale` 判定）→ 弹「需要麦克风权限」对话框，
  「去权限设置」按钮跳本应用系统应用详情页（`ACTION_APPLICATION_DETAILS_SETTINGS`，
  `VoiceEngines.appPermissionSettings`）；授权回调被拒同样弹该对话框。
- **设置页**：进入即检查，缺权限时在页面顶部显示红色警告行 + 「去授权麦克风」按钮
  （同一跳转）。


## 12. T60 增量：界面式识别与 MiBrain 5 秒硬限（1.12-t60）

### 12.1 根因：HyperOS 要求「引擎应用在前台」才放行麦克风

红米 K80（HyperOS 2 / Android 15）上，服务式 `SpeechRecognizer`（bind 引擎的
`RecognitionService`）一点开始就报 `ERROR_INSUFFICIENT_PERMISSIONS`，而本应用的
RECORD_AUDIO 完全正常。logcat 显示框架侧直接拒绝（AppOps "caller without permission"）：
HyperOS 对麦克风做了「调用方前台」检查，后台的 MiBrain 服务进程不算前台。这也是
T58「引擎缺麦克风权限」引导在本机无效的原因——引擎权限其实没缺。

### 12.2 方案：改走引擎自带的识别界面（Activity）

- `ActivityVoiceRecognizer`：用 `VoiceEngines.resolveActivity` 解析引擎包内
  `android.speech.action.RECOGNIZE_SPEECH` Activity（MiBrain 为
  `com.xiaomi.mibrain.speech/.asr.AsrActivity`），经透明跳板 `SpeechActivityProxy`
  `startActivityForResult` 拉起并代收 `EXTRA_RESULTS`；进程被杀/配置变更有兜底。
- 识别界面本身是前台 Activity，不受 12.1 的检查；实测能正常返回中文文本。
- 引擎没有界面入口时回退到服务式 `XiaomiVoiceRecognizer`（绑定链共用
  `preferredEnginePkg`：小米系引擎 → 系统登记的默认服务）。

### 12.3 MiBrain 的 5 秒硬限（真机逆向 classes.dex / classes2.dex 得出）

- `com.xiaomi.mibrain.speech.a.getDefaultConfig(Context)` 硬编码 AivsConfig：
  `asr.recv_timeout=5`（秒）、`asr.max_audio_seconds=10`、`asr.enable_timeout=true`、
  `asr.enable_partial_result=false`、`asr.vad_type=0`、`asr.minvoice=25`、`asr.minsil=10`、
  `tts.recv_timeout=5`、`asr.lang=zh-CN`。
- AIVS `TimeoutManager` 在收到 `SpeechRecognizer.Recognize` 时启动 DIALOG_START 定时器，
  收到 `RecognizeResult` 才取消；到点抛 `onError code=50010004 msg=timeout at
  stage:DIALOG_START` → `AsrActivity onError=1` → 返回空结果。
- Intent extra（AsrService 只读 `phoneCallWakeUp`/`miref` 等）、系统设置、`PublicAsrActivity`
  入口都改不了这个上限；同一后端、同一 5 秒机制。
- 服务端只在检测到「说完停顿」后才回结果，所以：
  - 短句 + 停顿 → 结果 5 秒内到达 → 成功；
  - 连续说话不停顿 / 一直没说话 → 服务端不回 → 5.0 秒引擎定时器先到 → 返回空
    （引擎弹窗报错后还会多停约 1.5 秒，本应用侧耗时 5~7 秒）。
- 真机数据（18:27，用户持机）：「两个两个两个两个」3.3s、「三个三个三个」2.8s、
  「四个四个四个四个」4.1s、「五个五个五个」2.9s 成功；静音与连续说均 6.3~6.9s 超时。

### 12.4 空结果分类与文案

`ActivityVoiceRecognizer.classify(text, resultCode, elapsedMs)`：
`RESULT`（有文本）/ `CANCELED`（RESULT_CANCELED）/ `TIMEOUT`（空且 ≥4.7s，
`TIMEOUT_THRESHOLD_MS`）/ `NO_SPEECH`（更早的空结果）。设置页测试弹窗与投屏页 toast
据此提示：TIMEOUT 用 `test_fail_timeout_msg` / `voice_timeout_hint`（说明 5 秒上限 +
「点击后立刻说短句、说完停顿」），NO_SPEECH 用 `test_fail_msg` / `no_voice_result`。

### 12.5 边界与后续

- 内置模式只适合 ≤4 秒的短指令；长听写请用「云端转写」/「本地大模型 API」模式
  （本应用自己录音 30 秒上限，不经引擎）。
- 可选 T61「分段连续听写」：引擎返回一段后自动再拉起下一段拼接，直到用户停止。

## 13. T61 增量：说话倒计时引导（1.13-t61）

用户实测（18:27）「只说三遍（约 3 秒）识别率很高，连续说不限就 5 秒超时」，于是把
「说多久」从用户凭感觉改成界面明确引导：

- 新增 `SpeakCountdown`：界面式识别（`ActivityVoiceRecognizer`）拉起引擎弹窗后，在本应用
  页面顶部（`android.R.id.content`，gravity TOP|CENTER_HORIZONTAL）叠加一个大号倒计时
  「🎙 请说话 3 → 2 → 1 → ✋ 停，等待结果…」，结果回调 / 用户取消 / 页面销毁时移除。
  引擎弹窗居中悬浮（MiBrain AsrActivity 约 Rect(279,698-801,1778)），顶部不被遮挡。
- 时序：引擎从拉起到真正收音约 120~300ms，倒计时首秒延长 `START_DELAY_MS=200ms`，
  3 秒数完（`SPEAK_SECONDS=3`）用户停顿 → 服务端约 1 秒判定结束 → 结果约 4.0~4.3s 到达，
  距 5.0s 硬限留约 1 秒余量。
- 接入点：`ScreenActivity.startVoice`（投屏页 🎤，覆盖层提示改为「数到 0 就停顿，等弹窗
  自动关闭；点这里可取消」）与 `SettingsActivity.startLocalTest`（测试按钮）；只对
  `ActivityVoiceRecognizer` 生效，服务式/云端/本地大模型路径不变（仍是点按结束）。
- 仍是单段 ≤3 秒的短指令体验；长听写请用云端/本地大模型模式，或后续做「分段连续听写」。

## 14. T62 增量：识别语言跟随界面语言（1.14-t62）

T53 的「语言跟随系统语言」升级为「跟随**当前界面语言**」：界面语言被手动指定（或跟随系统）后，
识别语言与之同步——core 新增 `SpeechLanguage`（`tagFor(mode)`/`iso`），`SpeechRecognitionConfig`
增加 uiLocale/unifyChineseToZhCn；BUILTIN 用 `SpeechLanguage.tagFor`（小米适配器中文统一
zh-CN）、云端转写用 `SpeechLanguage.iso`、本地大模型 prompt 本地化。深色模式与语言切换的
完整设计见本设计单元 design.md §6（T62），此处只记录语音相关增量。

## 15. T65 增量：流式识别——应用喂音破解 5 秒硬限（1.16-t65）

### 15.1 为什么界面式/服务式都解不了长语音

- MiBrain 云识别单会话 5 秒硬限（§12.3，`asr.recv_timeout=5` 引擎内写死，extra/系统
  设置均改不了）在两种路径上都存在：界面式弹窗与服务式会话走同一后端；
- 服务式另有 §12.1 的 HyperOS「引擎进程须在前台」麦克风墙，正常设备上根本起不来；
- 平台的会话时长类 extra（`EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS` 等）
  只对实现它们的服务有效，MiBrain 不读 → 无法调长。

### 15.2 平台解法：EXTRA_AUDIO_SOURCE + EXTRA_SEGMENTED_SESSION（API 33）

官方契约（RecognizerIntent 参考文档，2026-12 版）：
- `EXTRA_AUDIO_SOURCE`：调用方传入已打开的 `ParcelFileDescriptor`（音频管道），
  识别器读管道取音频，**不再自己开麦**；文档明示「extra 未设置或识别器不支持该特性
  时，识别器将自己打开麦克风」——这个降级行为正是自动回退的判定信号；
- `EXTRA_AUDIO_SOURCE_SAMPLING_RATE / ENCODING / CHANNEL_COUNT`：默认
  16000 / PCM_16BIT / 1，恰与本应用 WavEncoder 采音参数一致；
- `EXTRA_SEGMENTED_SESSION`（值为 `EXTRA_AUDIO_SOURCE`）：分段会话模式，
  **「会话仅在音频关闭时结束」** → 时长决定权在调用方，配合
  `onSegmentResults` / `onEndOfSegmentedSession` 分段回传，面向长听写。

### 15.3 实现：StreamingVoiceRecognizer

- 应用侧 `AudioRecord(VOICE_RECOGNITION, 16k, mono, PCM16)` 采音 →
  `ParcelFileDescriptor.createPipe()` 写端持续写入；`stop()` 置停止位，写线程退出
  循环并关闭写端（EOF）→ 引擎收尾回结果。会话上限 180 秒（到点自动收尾，与云端/
  本地大模型录音上限一致），收尾后内部再留 10 秒保险兜底回调；
- 结果聚合：`onSegmentResults` 分段累积 > `onResults` 首选文本 > 最后
  `onPartialResults`，任一先到先回；三个来源都空才报无结果；
- 自动回退：写端关闭前出现「无任何文本的错误」（如引擎自开麦撞 §12.1 权限墙
  `ERROR_INSUFFICIENT_PERMISSIONS`、引擎不支持喂音直接拒绝）→ 清理流式资源，
  用 `fallbackFactory`（工厂注入：界面式 → 服务式）重建适配器重跑本次会话，
  调用方无感，行为不劣化于 T60/T61；写端关闭后的错误视为正常无语音，按空结果返回；
- 可用性：仅 API 33+（常量/分段回调为 API 33 引入），低版本 tryCreate 返回 null
  走原链路。MiBrain 是否支持喂音未真机验证——不支持时回退路径保证不劣化，支持时
  即为无弹窗、无 5 秒限的长语音；
- 接入：工厂 XIAOMI 链变为 **流式 → 界面式 → 服务式**（`allowStreaming=false`
  可跳过流式，配置页语音测试用它保持引擎弹窗短测试体验）；投屏页语音覆盖层提示
  改「可长段连续说话，说完点击任意位置结束」，倒计时引导仅界面式触发；
- 长结果落点（用户需求）：识别文本 ≥40 字且当前在单行输入框时，先 `openMultiline()`
  进多行编辑界面再插入（可校对/续写后发送），短结果维持插入光标处；单行框
  >3 行自动弹多行的 TextWatcher 仍兜底；
- 云端/本地大模型录音上限 60 秒 → 180 秒同步放宽。

### 15.4 验证要点（真机）

1. 内置模式长语音（>5 秒连续说话）：流式生效时无弹窗、说完点停后整段文本进多行
   编辑界面；logcat 可见 StreamingVoice 标签；
2. 若 MiBrain 不支持喂音：AppLog 出现「流式识别不可用（insufficient-permissions/…），
   回退既有适配器」且界面式弹窗照常工作（T60/T61 体验）；
3. 配置页语音测试：仍是引擎弹窗 + 倒计时短测试（无流式）。

## 17. T76 增量：流式喂音真机判决——MiBrain 拒喂、Google 接喂但网络死

### 17.1 判决证据（小米 REDMI K80 · Android 16 · HyperOS OS3.0，AppLog 实录）

- **MiBrain 流式被拒**：每次会话发起约 40ms 即
  `onError=ERROR_INSUFFICIENT_PERMISSIONS`（AppLog「流式识别不可用
  （insufficient-permissions）」）→ 按设计自动回退界面式弹窗，5 秒硬限不变。
  即 §12.1 的 HyperOS 麦克风墙同样拦截喂音路径——引擎虽不必自开麦，但
  MiBrain 在会话建立时仍预检自身 RECORD_AUDIO 运行模式；
- **实验 A（adb appops 解锁）失败**：`appops set com.xiaomi.mibrain.speech
  RECORD_AUDIO allow` 只改包级运行模式；HyperOS 隐私层另有 uid 级
  `Uid mode: RECORD_AUDIO: foreground`（引擎进程须前台才许收音），adb 不可改
  → 包级放行后流式仍被拒。墙在 ROM，应用层与 adb 均无解；
- **实验 B（设置指定 Google 引擎 com.google.android.tts）**：流式喂音被
  GoogleTTSRecognitionService **接受**——无权限墙（喂音由本应用自开麦，
  不经过引擎前台要求，反向印证墙是 MiBrain/ROM 专属）；但约 5 秒后报
  `network` 失败（复测为 5s 空结果优雅收尾）→ Google ASR 后端在大陆网络
  （无代理）不可达。T65 §15.2 的官方喂音契约本身被真机验证成立。

### 17.2 结论

- 「内置引擎长语音」在本类设备（大陆网络 + HyperOS + MiBrain）当前无解：
  MiBrain 拒喂音（ROM 隐私墙，40ms 即拒）、Google 引擎接喂音但后端不可达
  （需代理网络或已装中文离线包）。两者都不是应用层可修，§15.3 的回退设计
  保证了不劣化（T60/T61 界面式体验）；
- 长语音（最长 180 秒）的现实路径是云端大模型转写 / 本地大模型模式
  （T59/T65）：应用自采音上传转写，完全不经过系统识别引擎。

### 17.3 本次改动：覆盖层提示跟随回退真实形态

- **根因**：工厂返回的是 StreamingVoiceRecognizer 包装器，T65 的覆盖层文案在
  start 时按「流式」固定为「可长段连续说话」；流式 40ms 被拒回退界面式后，
  提示不换——许诺长语音、实际会话落进引擎弹窗 5 秒硬限，用户预期与行为
  背离（本任务的用户报告「还是 5 秒限制」）；
- **修复**：StreamingVoiceRecognizer 新增 `onFallback(popup)` 通知；投屏页在
  回退生效时把提示切回界面式文案（「数到 0 停」）并启动 SpeakCountdown
  倒计时；回退到服务式（无弹窗）则保持「点按结束」文案；
- SpeechRecognizer 回调/引擎行为属平台路径，无 JVM 可测逻辑，按 T70/T75
  先例：契约文档 + 真机回归（长按文本框 → 弹窗出现 → 覆盖层提示为倒计时
  文案且倒数在走）。

> 迁移说明：本文件原位于 `docs/voice-adapter-design.md`，2026-12 按 docs/文档规范.md 迁入
> android-client 设计单元 details/（内容未改写，仅追加本章）。

## 16. T75 增量：跳板 Activity 主题必须为 AppCompat 系

### 16.1 事故（真机必现）
真机（REDMI K80 / HyperOS Android 16）投屏页点击「语音输入」必闪退，crash 缓冲每次点击一条：
`IllegalStateException: You need to use a Theme.AppCompat theme (or descendant) with this activity.`
崩溃点 `AppCompatDelegateImpl.createSubDecor → ensureSubDecor → onPostCreate`。

### 16.2 根因：三段历史叠加
- T60 落地界面式识别时，`SpeechActivityProxy` 是**平台 Activity**，清单给它平台透明主题
  `@android:style/Theme.Translucent.NoTitleBar`——当时合法。
- T62 起 `SpeechActivityProxy` 改继承 `BaseActivity`（→ `AppCompatActivity`，T66 Material 3
  组件的前置条件），清单主题没跟着改。
- AppCompatActivity 在 onPostCreate 建 subDecor 时强校验「activity 主题必须是 AppCompat 系」，
  平台主题直接抛 IllegalStateException。
- T62 验证矩阵跑在 API 29 模拟器：没有 MiBrain 的 RECOGNIZE_SPEECH 界面入口，
  `ActivityVoiceRecognizer.tryCreate` 返回 null 回退服务式，**跳板根本不会被拉起**，
  故未暴露；只有带引擎界面入口的真机会走到。

### 16.3 契约（防线）
- **任何继承 AppCompatActivity / BaseActivity 的 activity，其主题（清单 theme 或代码 setTheme）
  必须为 AppCompat 系（`Theme.AppCompat.*` / `Theme.Material3.*`）；平台主题
  （`@android:style/Theme.*`）一律不可用。**
- 跳板仍须透明无 UI：新增 `ProxyTranslucentCompat`（`Theme.AppCompat.DayNight.NoActionBar`
  + windowIsTranslucent + 透明背景 + 无 dim/无动画/无内容覆盖）；T84 起清单直接绑定
  `android:theme="@style/ProxyTranslucentCompat"`，`SpeechActivityProxy.onCreate`
  在 `super.onCreate` **之前** `setTheme` 保留为双保险。
- 机制：AppCompat 的主题校验读取**校验时刻**（onPostCreate）activity 的当前主题，
  setTheme 在 super.onCreate 前执行即生效；清单直接绑定则从窗口创建起就是 AppCompat 系。
  透明窗口属性同样在其后的 PhoneWindow generateLayout 读取——视觉与原平台透明主题等价。
- 平台行为无纯逻辑可抽，无 JVM 单测（同 T70 的处理）；回归靠真机：点语音应弹引擎识别
  界面而非闪退。

### 16.4 T84 补强：清单直接绑定 + 同步构建产物
- T75 只改了代码 `setTheme`，但 `dist/LAN-Mac-Controller-debug.apk` 停留在 T75 之前构建
  （APK 清单仍是平台透明主题、无 `ProxyTranslucentCompat` 资源）：装机版点语音 → 流式识别被
  MiBrain 拒绝（insufficient-permissions）→ 自动回退界面式 → 拉起 `SpeechActivityProxy` 时
  仍抛 AppCompat 主题校验异常，进程崩溃退回配对页（用户复测即此现象）。
- T84：清单主题直接绑定 `ProxyTranslucentCompat`（编译期资源校验），并 bump `versionCode 25` /
  `versionName 1.22-t84` 重建 `dist` APK 与 sidecar；此后发布流程都必须带最新 APK 产物。

## 18. T88 增量：引擎不串线 + 流式离线优先 + 5 秒硬限终审实验（1.24-t88）

### 18.1 背景（用户复述「还是 5 秒限制」+ 引擎切换要求）
用户确认语音闪退已修复（T84/T85 后语音可用），但仍受 5 秒收音限制；同时明确要求：
**小米 MiBrain 与 Google 引擎可切换、走适配器模式、互不混淆**。T65 的流式喂音
（EXTRA_AUDIO_SOURCE）在真机上从未生效过——本次拉取 MiBrain APK（HyperOS 3.0.309.0
内置 `MIUIXiaoAiSpeechEngine`，uid 10281）反汇编终审，并实测 Google 引擎全链路。

### 18.2 MiBrain 终审（反汇编 classes.dex/classes2.dex）
- `AsrActivity.h()`：`SpeechRecognizer.createSpeechRecognizer(ctx, pkg.asr.AsrService)`
  后 **`startListening(getIntent())` 把启动 Intent 原样透传给服务**——我们附加的任何
  extra 都能到达 `AsrService`，但：
- `AsrService.onStartListening` 只读 `phoneCallWakeUp`（boolean）与 `miref`（String）
  两个 extra；`asr.a.getRecognizerInfo` 另读 `needNlp` 与 `api_key/app_id/client_id/
  sign_secret/env/type`（AIVS API 凭证覆盖项）。**完全没有 EXTRA_AUDIO_SOURCE 处理**
  ——服务总自建 `AudioRecordTask` 开自己的麦克风，喂音管道被无视；
- 权限预检是引擎进程内 `checkSelfPermission(RECORD_AUDIO)` + CTA 检查；HyperOS 对
  MiBrain 的 RECORD_AUDIO 是 uid 级 foreground 模式（T76 实验 A 的 appops 包级放行
  无效），引擎进程不在前台即拒（流式路径 40ms 报 insufficient-permissions）；
- 5 秒硬限 = AIVS `TimeoutManager` 读 `AivsConfig.getInt("asr.recv_timeout", 5)`
  （引擎全局配置，intent/系统设置不可覆盖），DIALOG_START 定时器收到 RecognizeResult
  才取消。结论：**MiBrain 应用层无解 5 秒**，维持界面式弹窗（短句+停顿）体验。

### 18.3 Google 引擎终审（真机 logcat 实录，Speech Services 20261014 版）
- T76 实验 B 复核：不带 PREFER_OFFLINE 的流式喂音被
  `GoogleTTSRecognitionService` 接受，但走云端（大陆网络 `*.googleapis.com`/google.com
  全被墙，仅 gstatic/storage.googleapis.com 可达）约 5s 后失败；
- 新增 `EXTRA_PREFER_OFFLINE=true` 后：服务立刻切**离线 Soda 识别器**
  （`Initialize Soda [locale: zh-CN], [applicationDomain: AMBIENT_CONTINUOUS]`——正是
  长语音连续听写域，无 5 秒限制），但
  `SodaLPDirGenerator: Found matching installed packs: （空）`→
  `Returning no LP, as MDD does not support locale: zh-CN` → error 12
  （LANGUAGE_PACK_ERROR）。**MDD（Google 设备端模型分发）清单里根本没有 zh-CN 离线
  识别包**——「语音识别和语音合成」应用的语言包管理界面（`INSTALL_TTS_DATA` 可拉起）
  里 zh-CN 只有 TTS 合成语音（语音 I~IV），非识别模型；模型下载走 `*.googleapis.com`
  被墙。即：有代理网络且 MDD 提供该包的设备上，离线连续识别可用；本机不行；
- GoogleTTSActivity（RECOGNIZE_SPEECH 界面）= 云端「语音搜索」，大陆网络不可用
  （用户所见「目前不支持语音搜索功能」即此界面），仅作回退链占位。

### 18.4 本次改动
1. **流式离线优先**：`StreamingVoiceRecognizer` 按 `config.preferOffline`（本地识别
   模型模式固定 true）附加 `EXTRA_PREFER_OFFLINE`——装了对应离线包的引擎走本机识别，
   免云端网络与 5 秒限制；
2. **引擎不串线（适配器模式收紧）**：工厂按「设置指定引擎 > 小米系引擎」确定本次
   会话唯一引擎 pkg，`engineScopedChain` 构建 流式 → 界面式 → 服务式 回退链，三环
   全部按同一 pkg 解析；新增链尾 `EngineBoundRecognizer` 严格绑定该引擎组件（原链尾
   XiaomiVoiceRecognizer 指定组件解析失败会回绑小米系/默认引擎，存在串线隐患）。
   显式选 Google 引擎 → 弹窗/服务式都落 Google；默认（空）→ 整链 MiBrain，行为同前；
3. **可测性**：`StreamingVoiceRecognizer` 增 debug 构建专用 WAV 喂音钩子
   （`files/voice-test.wav` 存在时改从该 16k/mono/PCM16 文件按实时节奏喂音、用后即删，
   `adb push` + `run-as cp` 即可无人值守真机验证长语音）；`VoiceModelCatalog` 把
   checkRecognitionSupport 的 installed/pending 离线模型清单落 AppLog（诊断包可用性）。

### 18.5 真机验证（24117RK2CC · HyperOS 3.0.309.0 / Android 16）
- 显式 Google 引擎 + localmodel + zh-CN：流式 → Soda error 12（§18.3）→ 回退链全程
  Google（界面式 GoogleTTSActivity），**无 MiBrain 痕迹**；
- 默认内置模式：流式 MiBrain 拒（insufficient-permissions）→ 界面式 MiBrain 弹窗 →
  真实语音识别成功返回（4.2s），链路不落 Google，无闪退；
- 结论：本设备两类引擎的「>5 秒内置识别」均无应用层解（MiBrain 拒喂音+配置硬限、
  Google 无 zh-CN 离线包+云端被墙）；长语音走云端/本地大模型模式（180 秒，引擎无关）。
  有代理网络的设备装上 zh-CN Soda 包后，流式+离线优先即为可用的连续听写路径。

### 18.6 代理环境联测（2027-01-02，用户排除 dshbox 干扰后）
- 手机全局代理生效后（`www.google.com`/`play.googleapis.com` 等此前被墙域 204），
  **Google 云端流式识别首次真机打通**：builtin 模式显式指定 Google 引擎 + 流式喂音
  （WAV 钩子 3.4 秒短语音）→ `NetworkSpeechRecognizer`（S3 gRPC，经 VPN tun 网关
  172.19.0.1 建立 :443 连接）→ 返回文本「你好麦克风测试123」并自动插入输入框。T88
  的 `EXTRA_PREFER_OFFLINE` 与引擎锁定链路无回归；
- **实测两个代理侧缺陷**（Google 闭源栈，应用层不可修）：①「停止说话→写端关闭」后
  固定约 60 秒才收尾（EOF 信号未被即时转发到服务端，撞服务端非活动超时才出结果）；
  ②长语音（12.6 秒）在 ~68s 处直接报错（一次 `network`、一次 S3 gRPC `-83105`/code 5），
  流 teardown 时出现 `Received RST for invalid stream`——当前代理节点对 gRPC 双向长流
  的帧转发/关闭信号处理有缺陷，换节点可望改善；
- 离线路径与代理无关的终审：MDD 服务器清单依旧不含本设备 zh-CN 识别包
  （`Returning no LP, as MDD does not support locale: zh-CN`），语言包界面 zh-CN 仍只有
  TTS 合成语音（9.5MB）；cmn-Hans-CN3056 出现在 flag 候选配置中但 filegroup 过滤为空；
- 联测同时复核：MiBrain 默认链路（builtin + 空引擎）全程不受代理/Google 实验影响；
  「我的电脑」列表显示序/存储序/点击序一致（早期「点 9899 拨 9700」为 ScrollView
  滚动偏移下的旧坐标命中，测量假象，非代码缺陷）。

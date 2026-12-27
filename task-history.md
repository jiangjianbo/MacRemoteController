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

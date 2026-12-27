# LAN-Mac-Controller 设计文档体系（入口）

> 一句话定义：局域网内把 Mac 屏幕实时投给同网段的 Android/iOS 手机，手机可模拟鼠标、向 Mac 焦点窗口发送文字/命令，并支持语音输入转文字。
>
> 本目录是项目的设计文档体系，按 [文档规范](文档规范.md)（自相似结构文档体系）组织。
> 使用说明、快速开始、脚本命令等**面向使用者的内容**在仓库根目录 [README](../README.md)；
> 面向人和 AI 的设计事实一律以本目录为权威。

## 系统组成

| 端 | 技术 | 代码位置 | 设计单元 |
|---|---|---|---|
| Mac 端（Agent，服务端） | Swift 5.6 / SwiftPM，只用系统框架 | `mac/MacScreen/` | [system/subsystems/mac-agent](system/subsystems/mac-agent/overview.md) |
| Android 端（手机客户端） | Kotlin：`:core` 纯 JVM + `:app` Android | `android/MacScreenClient/` | [system/subsystems/android-client](system/subsystems/android-client/overview.md) |
| iOS 端（手机客户端） | Swift/SwiftUI：`CoreLogic` 纯 Swift + app（部署目标 iOS 16.0） | `ios/` | [system/subsystems/ios-client](system/subsystems/ios-client/overview.md) |

三端没有共享代码；跨端的共同事实只有一份权威定义——**通信协议**，由系统级文档定义、三端各自实现，并用互操作单测向量与端到端测试对齐。

## 设计文档总览（导航）

```
docs/
├── overview.md                ← 本文件：设计入口与导航
├── 文档规范.md                 ← 文档体系自身的组织规范
├── system/                    ← 系统级设计单元
│   ├── overview.md            ← 系统概览：定位、职责、边界、组成
│   ├── design.md              ← 系统概要设计：三端如何组织协作、连接生命周期、核心数据流
│   ├── details/
│   │   ├── protocol-frame.md      ← 帧协议与消息目录（跨端契约的权威定义）
│   │   ├── security.md            ← 安全边界：网段限制、配对与设备信任、握手加密
│   │   ├── session-lifecycle.md   ← 会话生命周期：鉴权时限、空闲断开、保活、背压、重连
│   │   └── interaction.md         ← 两端交互设计：配对/手势/文字/语音/文件分发的用户交互契约
│   └── subsystems/
│       ├── mac-agent/
│       │   ├── overview.md
│       │   ├── design.md
│       │   └── details/
│       │       ├── file-share.md          ← 扫码下载 APK 的文件分享 HTTP 服务
│       │       └── permissions-and-mock.md← TCC 权限归属规则与 Mock 降级策略
│       ├── android-client/
│       │   ├── overview.md
│       │   ├── design.md
│       │   └── details/
│       │       └── voice-adapter.md       ← 本地语音识别适配器（ROM 差异隔离）
│       └── ios-client/
│           ├── overview.md
│           └── design.md
└── （无 decisions/：项目级约束的权威位置是仓库根 AGENTS.md，见下）
```

## 项目级关键约束（控制点）的权威位置

按文档规范，跨设计单元的项目级约束放在项目级规范。本项目的项目级规范是仓库根目录 [AGENTS.md](../AGENTS.md)（人与 AI 的协作规范），以下关键约束以它为权威，此处仅索引：

1. **操作系统内置能力优先，不引第三方实现**（AGENTS.md §2，含两端能力对照表）；协议层是唯一例外——自研轻量二进制帧（AGENTS.md §4、本文档 [protocol-frame](system/details/protocol-frame.md)）。
2. **面向协议 + 依赖注入 + Mock 优先测试**：所有涉及系统 API 的组件必须有 Mock 实现，单测跑 Mock、不依赖真实权限/硬件（AGENTS.md §3）。
3. **纯逻辑与 IO 严格分离**：Swift 纯逻辑必须有单测；Kotlin `core` 模块禁止依赖 `android.*` 保证 JVM 可测。
4. **安全边界**：仅接受同网段/回环连接，公网一律拒绝；握手强制加密（[security.md](system/details/security.md)）。

## 设计树与交付序列的关系

两个维度严格分离（文档规范 §2.3、§9）：

- **设计树**（本目录）：描述系统如何分解，长期稳定，随交付逐步生长。
- **交付序列**（仓库根目录）：`task.md`（任务清单与当前批次）、`task-history.md`（已完成任务详录）、`操作日志.md`（执行日志）。每个任务（T 编号）是一个可集成验证的交付单元，可跨多个设计单元；任务文档引用设计文档，不复制设计内容。

设计变更时：先改本目录的权威文档，再让任务/代码跟随；反之实现中发现设计问题，先回头更新设计文档（文档规范 §12.4）。

## 推荐阅读路径

- **建立整体认知**：本文件 → [系统概览](system/overview.md) → 各端 overview。
- **实现跨端功能**（如新增协议消息）：[系统概要设计](system/design.md) → [协议帧与消息目录](system/details/protocol-frame.md) → 对应端 design.md。
- **排查某端问题**：直接进入该端 overview → design → 对应 details。
- **协作规范/工作流**（任务登记、测试命令、环境）：AGENTS.md。

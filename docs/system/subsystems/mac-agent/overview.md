# 子系统概览：Mac 端 Agent（MacScreenAgent + MacScreenCore）

> 上级：[系统概览](../../overview.md) ｜ 本级概要设计：[design.md](design.md)
>
> 代码位置：`mac/MacScreen/`（SwiftPM 工程，Swift 5.6，零第三方依赖，只用系统框架）

## 一句话定义

局域网内充当**服务端**的 Mac 常驻程序：捕获本机屏幕推流给手机，并把手机发来的命令注入为本机鼠标/键盘事件。

## 核心职责

1. **屏幕捕获推流**：CGDisplayStream 事件驱动捕获（画面变化才产帧，静止零轮询）→ VideoToolbox H.264 硬编（fps=速率上限，quality→码率，叠加手机视口约束，Annex-B 输出）→ 0x03 帧外发；Mock 捕获源产 0x02 JPEG 供 e2e/无权限降级。
2. **输入执行**：CGEvent 注入鼠标（点击/双击/右键/拖动/滚动）与键盘（文字/按键+修饰键）。
3. **窗口服务**：列出可见窗口、激活指定窗口（含全屏 Space 处理）。
4. **连接服务**：Bonjour 广播、TCP 帧协议服务端、LANGuard 准入、加密握手鉴权、会话与看门狗。
5. **配对与设备记忆**：令牌生成、配对二维码、设备目录登记、deviceToken 签发与直连校验。
6. **文件分享**：极小 HTTP 服务，手机扫码下载 APK/任意文件。
7. **调试日志落盘**：接收手机 upload-log，按设备写入 `logs/phone-logs/`。
8. **开机自启**：launchd LaunchAgents plist 管理（菜单栏开关）。
9. **防休眠**：已鉴权手机连接期间及断开后 n 分钟（默认 30）持有 IOKit 电源断言，避免空闲休眠/锁屏/屏保导致远控失效（菜单栏开关与时长配置）。

## 边界

- **不做语音识别**（语音在手机侧完成，Mac 只接收文本结果）。
- **不做公网服务**：所有网络服务（TCP/HTTP）共用同一局域网准入规则。
- **不做 WebRTC/跨网串流与观影级调优**：局域网 TCP + H.264（T64）定位「控制」场景的低开销实时画面（见系统边界）。
- 输入注入依赖 **辅助功能权限**、捕获依赖 **屏幕录制权限**（TCC）——权限归属规则与降级策略见 [details/permissions-and-mock.md](details/permissions-and-mock.md)。

## 主要组成

| 组件 | 位置 | 说明 |
|---|---|---|
| `MacScreenAgent` | `Sources/MacScreenAgent/main.swift` | 入口：菜单栏 UI 模式 / `--daemon` 后台模式 |
| `MacScreenCore` | `Sources/MacScreenCore/` | 全部逻辑的库（协议/网络/捕获/输入/配对/设置/日志），可单测 |
| `PhoneSimulator` | `Sources/PhoneSimulator/main.swift` | 模拟手机客户端的测试可执行（e2e 用） |

组件分解、数据流与运行模式见 [design.md](design.md)；详细设计：

- [details/file-share.md](details/file-share.md) —— 文件分享 HTTP 服务与更新源
- [details/sleep-prevention.md](details/sleep-prevention.md) —— 防休眠与空闲锁屏防护
- [details/permissions-and-mock.md](details/permissions-and-mock.md) —— TCC 权限归属与 Mock 降级
- 跨端契约（协议/安全/会话）以系统级文档为权威，本端是它们的**服务端实现**。

# 详细设计：TCC 权限归属规则与 Mock 降级策略

> 归属：Mac 端子系统。此机制无法自动化验证（TCC 弹窗不可脚本化），是 README「人工验证清单」的设计依据。

## 1. 涉及的系统权限

| 权限 | 用途 | 预检 |
|---|---|---|
| 屏幕录制（Screen Recording, TCC） | CGDisplayStream 事件驱动捕获（T64） | macOS 10.15+ `CGPreflightScreenCaptureAccess` |
| 辅助功能（Accessibility, TCC） | CGEvent 注入（鼠标/键盘） | 注入失败时错误上报 |

## 2. 权限归属规则（易错点，macOS 10.15+）

TCC 把屏幕录制授权**记在发起捕获的可执行文件身份**上，规则如下：

1. **从终端启动**（`start.sh` / 直接跑二进制）：权限归属**终端应用本身**——需在 系统设置 → 隐私与安全性 → 屏幕录制 勾选 Terminal/iTerm 等。
2. **Finder 双击 / launchd / `open *.app` 启动**：权限归属对应二进制（`dist/LAN-Mac-Controller.app` 或 `dist/MacScreenAgent`）。
3. **.app 包与裸二进制 TCC 身份不同**：从裸二进制切换到 .app 包（或反向）需重新授权。
4. **ad-hoc 签名每次重建都变化**：dist 产物是 ad-hoc 签名，**每次重新构建后二进制身份变化，屏幕录制授权需重新勾选一次**；免重签需用户自己的证书 `codesign --force --sign <身份>`。
5. 勾选授权后必须**完全退出并重启** Agent 才生效（TCC 状态在进程启动时读取）。

## 3. Mock 降级策略

捕获不可用时的行为（`CaptureController` 启动时预检 + 首帧失败兜底）：

| 场景 | 行为 |
|---|---|
| 缺屏幕录制权限（默认） | **自动降级 Mock**：MockFrameSource 产测试图（CGContext 画），日志给出 §2 的归属指引；`mock=true` 经 hello-ack / capture-state / screen-info 告知手机端 |
| `--no-mock-fallback` | 禁止降级，权限缺失直接报错退出语义 |
| `--mock-capture` / `--mock-input` | 显式强制 Mock（无权限环境开发调试 / e2e 用） |
| 缺辅助功能权限 | 输入注入失败按 `error{code,message}` 上报手机端（不降级画面） |

设计依据：降级让「无权限环境跑通全链路」（CI/模拟器/e2e）与「真机一次授权」共用同一套代码路径；mock 状态对手机端透明（UI 提示 mock 画面）。

## 4. 人工验证步骤（自动化覆盖不到）

1. 系统设置 → 屏幕录制 勾选目标身份（按 §2 判断归属）→ 完全重启 Agent → 真实画面出现在手机。
2. 重新构建后（ad-hoc 签名变化）复验一次授权。
3. 辅助功能授权后验证点击/文字注入实际落到 Mac。
4. `--no-mock-fallback` 下无权限启动应报错而非出测试图。

对应 README「人工验证清单」首条与「已知限制」的权限条目；本文件是那些条目的设计依据（出现规则冲突时以本文件为准并回改 README）。

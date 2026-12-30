# 详细设计：Mac 防休眠与空闲锁屏防护（SleepPreventer，T78）

> 归属：Mac 端子系统。跨端交互见 [interaction.md](../../../details/interaction.md)；会话鉴权/断开规则见 [session-lifecycle.md](../../../details/session-lifecycle.md)。

## 1. 目标与边界

手机远程控制依赖 Mac 处于可接收 CGEvent 的会话状态：一旦空闲休眠、显示器休眠触发锁屏或屏保，登录窗口/锁屏界面会丢弃注入事件（`CGEventPost` 在登录窗口/`SecureEventInput` 下无效），远控即不可用。

`SleepPreventer` 在**手机已鉴权连接期间**以及**全部断开后的 n 分钟内**（默认 n=30）持有系统电源断言，阻止空闲系统休眠、显示器休眠与随之而来的空闲锁屏/屏保；期间周期性声明用户活动（`IOPMAssertionDeclareUserActivity`）刷新空闲计时器。

边界：
- **无法阻止用户主动锁屏**（Ctrl+Cmd+Q / 菜单锁屏 / 合盖），这是系统安全语义；主动锁屏后需用户在 Mac 解锁或关闭「锁屏后远程」预期。
- 防休眠是**用户可关闭**的开关；默认开启、断开后保持 30 分钟，可在菜单栏修改。

## 2. 电源断言

真实实现 `IOKitPowerAssertionProvider`（`IOKit.pwr_mgt`）：

| 断言/调用 | 作用 |
|---|---|
| `kIOPMAssertionTypePreventUserIdleDisplaySleep` | 阻止显示器因空闲休眠（避免进入屏保/空闲锁屏） |
| `kIOPMAssertionTypePreventUserIdleSystemSleep` | 阻止系统因空闲休眠 |
| `IOPMAssertionDeclareUserActivity(kIOPMUserActiveLocal)` | 持有期间每 30s 声明本机用户活动，刷新空闲计时器 |

- 断言名称统一为 `MacScreen remote control`，创建失败记录日志但不崩溃（优雅降级）。
- 所有系统调用封装在 `PowerAssertionProvider` 协议后，单测使用 `MockPowerAssertionProvider`，不触碰真实电源状态。

## 3. 状态机

输入：
- 已鉴权会话数（由 `SessionRegistry.onAuthenticatedCountChanged` 推送；未完成 hello 的连接不计入）
- 设置：`preventSleepEnabled`（默认 `true`）、`sleepPreventMinutes`（默认 `30`，0 表示断开立即释放）

规则：
1. `enabled && connectedCount > 0`：立即获取断言，取消断开到期定时器，保持活动声明定时器。
2. 最后一个已鉴权会话断开：
   - `minutes <= 0` 或功能关闭 → 立即释放；
   - 否则保持断言，记录到期时间 `now + minutes*60`，调度到期定时器。
3. 到期前又有设备连接 → 取消到期定时器，继续持有。
4. 功能被关闭 → 立即释放并取消所有定时器。
5. 到期 → 释放断言并停止活动声明。

`SleepPreventer` 支持注入时钟 `now` 与手动触发 `evaluateNow()`，单测不依赖真实等待。

## 4. 接线

- `AgentRuntime` 创建 `SleepPreventer`，把 `registry.onAuthenticatedCountChanged` 接到 `sleepPreventer.setConnectedCount(_:)`，启动时先同步一次。
- 菜单栏新增「连接时防止 Mac 休眠」开关与「断开后保持防休眠」子菜单（立即 / 5 / 15 / 30 / 60 / 120 分钟），修改即写 `SettingsStore` 并调用 `sleepPreventer.settingsChanged()`。
- `AgentRuntime.stop()` 释放断言，避免退出后残留电源断言。

## 5. 测试

- `SleepPreventerTests`：连接获取两类断言；断开后默认 30 分钟内保持、到期释放；重连取消到期；关闭开关立即释放；0 分钟断开立即释放；Mock 记录 create/release/declare。
- `SettingsStoreTests`：默认 `preventSleepEnabled=true`、`sleepPreventMinutes=30`、clamp 范围。

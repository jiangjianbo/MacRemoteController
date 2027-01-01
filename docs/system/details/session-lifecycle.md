# 详细设计：会话生命周期（鉴权时限、保活、背压、重连、日志上报）

> 归属：系统级（两端共同遵守的会话行为契约）。消息格式见 [protocol-frame.md](protocol-frame.md)；准入与信任见 [security.md](security.md)。

## 1. 状态机与时间参数

```
TCP 连接 ──► AWAIT_HELLO ──(hello 信封校验通过)──► ACTIVE ──(45s 无活动)──► 断开
                │ 5s 内未完成 hello → 断开                      ▲
                │ 解密失败/令牌无效 → 明文 error + 断开          │
                └──────────────────────────────────────────────┘
                       ACTIVE 期间：手机 15s 一次 ping 保活
```

| 参数 | 值 | 说明 |
|---|---|---|
| hello 时限 | 5 秒 | 连接后必须完成加密 hello，否则断开（Mac `Session` 鉴权状态机） |
| 空闲断开 | 45 秒 | 「活动」= 手机发来的任何请求（手势/文字/ping）**加上服务端对订阅会话每 15s 的 heartbeat 控制帧**（T64：事件驱动捕获后静止画面无视频帧，保活由 heartbeat 承担）——手机挂机纯观看不会掉线 |
| 保活间隔 | 15 秒 | 双向：手机端定时 ping（Android `ScreenActivity` Handler / iOS 端同语义）；服务端对 `wantsVideo` 会话广播 `heartbeat`（T64） |

熄屏场景：Android 系统会推迟 Handler 定时器，ping 间隔可能超过 45s 导致连接被看门狗掐断——这是**预期行为**，由客户端重连逻辑兜底（§4），而非放宽服务端时限。

## 2. 视频订阅与降帧

- `subscribe{video:true}` 开启帧流；`active=false` 表示手机退后台，Mac 降帧省电。
- `viewportW`（手机视口宽 px）：Mac 按 **min(设置 maxWidth, viewportW)** 缩放输出，避免发送超出屏幕显示能力的像素。
- `set-capture{enabled?, fps?, quality?, maxWidth?}` 可随时调整；参数变化触发 `screen-info` 重下发（手机端按 base 重建状态行，避免分辨率重复拼接——T50）。
- **参数动态生效（T87）**：输出尺寸（`maxWidth`/视口导致的实际像素宽高）不变时，仅 `fps`/`quality` 变化由捕获源**原地更新**（限速间隔、编码器码率/期望帧率），不停止/重建 CGDisplayStream 与编码器；仅当 `maxWidth`/手机视口使输出尺寸变化，或源不支持动态更新时才重启源。
- **帧语义（T64 事件驱动）**：真实捕获 CGDisplayStream 仅在画面变化时产帧，`fps` 为**速率上限**（超限丢帧，实时流丢帧即最新帧）；静止画面零帧不空转。Mock 捕获源仍按节奏产 JPEG（e2e 与无权限降级用）。
- **背压**：发送队列最多积压 **3 帧**，超出丢最旧帧——慢客户端不拖垮捕获/编码流水线（H.264 编码器侧另有 pending≤3 的拥塞拒收）。一帧视频在注册表侧编码成 `ProtocolFrame` 一次后广播给所有订阅会话（T86），发送积压计数需跨线程安全读取。

## 3. 命令执行与回执

- 鉴权后的命令经 Mac `CommandRouter` 编排：坐标逆映射（归一化→屏幕像素）、窗口激活、CGEvent 注入、echo 回带（`ok{action, echo?}`）。
- **高频输入（T87）**：手机端发送侧可合并未发出的连续 `drag`/`move` 与相邻 `scroll` 增量（不跨 `down`/`up`/`click`/`double`/`right` 边界合并、不重排）；`mouse`/`scroll` 可带 `no-ack:true`，Mac 仍正常注入，成功时不回 `ok`，参数错误/注入失败仍回 `error`（带原 `id`）。同一批待发输入在客户端合并为一次连接写入。
- 错误统一回 `error{code,message}`；错误码为跨端契约（客户端本地化映射）。
- 会话注册由 `SessionRegistry` 管理（支持多设备并存；窗口激活等全局操作按会话独立应答）。订阅报文对 `wantsVideo`/`isViewerActive`/`viewportWidth` 的更新合并为一次观看者统计通知，避免同一 `subscribe` 触发多次捕获重算。

## 4. 断线与重连（客户端职责）

服务端只负责掐断空闲连接；恢复是客户端的职责（两端行为对齐）：

- **onResume 重连**：熄屏解锁回前台后立即重连并重新订阅（T35 根因：深睡时 ping 被系统推迟 → 45s 空闲断开 → 不重连则画面卡「等待画面」）。
- **onClosed 自动重连**：连接被断开后 2 秒自动重连一次。
- 帧流停滞检测：一段时间收不到帧也触发重订阅/重连。

## 5. 调试日志上报（upload-log，T55）

- 手机端 `AppLog` 缓冲本地日志（连接/语音引擎发现与绑定决策/识别错误码），连接期间**每 10 秒批量**发送 `upload-log{text}`。
- Mac 端 `PhoneLogStore` 按设备追加落盘：`logs/phone-logs/<设备名>-<deviceId 前8位>.log`，每批首行带时间戳与设备名；单批上限 **256KB**（超出整批丢弃）；单文件超 **1MB** 轮转为 `.old`。
- 功能未启用时 Mac 回 `error{code: log-upload-disabled}` 语义的响应，客户端静默停发。
- **I/O 优化（T87）**：Android 日志文件保持追加写入句柄（不逐行 open/close），Mac 端复用目录/文件句柄并在内存维护已写字节数；两端语义（批首时间戳、轮转、顺序、write-through 崩溃可补报）不变。Mac `Log` 改为串行异步写入并复用时间格式化器，不阻塞调用线程。
- 目的：排障无需 adb logcat，电脑端直接看文件。

## 6. 修改约束

1. 时限参数（5s/45s/15s/3 帧/256KB/1MB）变更需三端同步（服务端状态机 + 客户端保活/重连节奏 + 单测断言）。
2. 不得把「纯观看」变成会掉线的行为：任何新的活动判定不得遗漏「服务端 heartbeat 控制帧」（T64 前为心跳视频帧）。
3. 客户端重连策略不得退化为「仅手动重连」——熄屏恢复是主路径，不是异常路径。

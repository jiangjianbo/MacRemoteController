# 设计文档：调试日志上报与持久化补报（T55 + T71）

> 权威依据：AGENTS.md §4 协议表 `upload-log` 条目；本文记录 Android 端实现设计与
> 跨启动补报语义（T71）。Mac 端落盘行为见 mac-agent 设计单元（按设备追加
> `logs/phone-logs/<设备名>-<deviceId 前8位>.log`，超 1MB 轮转 .old，单批上限 256KB）。

## 1. 背景与目标

T55 的调试日志上报把 `AppLog` 内存环形缓冲（600 行）每 10 秒批量发往电脑端。两个缺口：

1. **崩溃即丢**：环形缓冲只在内存，配对后闪退（T70 真机案例）这类最需要日志的场景
   恰恰丢得最干净——进程死亡，缓冲消失；
2. **不连电脑就丢**：上报只在连接期间进行，会话之间的日志无人接收。

目标（用户需求）：「如果发现上次上报之后还有新日志，下次启动之后先补充上报，把日志报全」。

## 2. 设计：write-through 文件 + 上报游标

```
AppLog.i/w/e ──┬─ logcat
               ├─ 内存环形缓冲（600 行，仅 init 前兜底/诊断用）
               └─ filesDir/logs/app.log   （write-through 追加，崩溃不丢）
                        ▲
                        │ takePending() 从 cursor 起读 ≤64KB
SharedPreferences["applog"].upload_cursor（已上报字节偏移）──┘
```

- **write-through**：每条日志生成即追加落盘（T87 起复用追加 `FileOutputStream`，不逐行
  open/close；无缓冲延迟），崩溃钩子
  （`ClientApp.installCrashLogger` 调 `AppLog.e("Crash",…,throwable)`）写入的栈同样
  进文件——崩溃栈下次启动必然可补报；时间格式化在 `AppLog` 锁内复用同一 `SimpleDateFormat`，
  避免并发写日志时格式化器竞态；轮转前关闭旧写入句柄；
- **游标补报**：`takePending()` 语义从「取走内存缓冲」改为「从文件游标处取下一批，
  取后前移并持久化游标」——FIFO 先补旧账再发新账，跨启动/跨会话生效；调用方
  （`ScreenActivity.logFlushTask`，连接后 1s 首发然后每 10s）无需任何改动；
- **设置开关不变**：`debugLogUpload` 关闭时调用方不取批，游标原地不动，日志积压
  等下次开启；
- **UTF-8 边界**：批尾若截在多字节字符中间，解码器 REPORT 模式逐字节回退（≤3 字节）
  到边界，游标按「解码成功文本再编码的字节数」前移，绝不劈开字符；
- **丢失窗口（与 T55 一致，不劣化）**：发送无回执，游标取批即前移——「已取走但发送
  失败」的批次会丢；换来的是崩溃/被杀场景日志可补。

## 3. 轮转规则（init 时判定，避免写路径复杂化）

| 条件 | 行为 |
|---|---|
| app.log > 2MB 且 cursor ≥ size（全部上报过） | 软轮转：重命名 .old，cursor 归零 |
| app.log > 8MB（长期未连电脑） | 硬轮转：同上，.old 中未上报尾部放弃 |
| cursor > size（文件被外部清理等异常） | cursor 归零重发 |

## 4. 兼容与边界

- `AppLog.init(context)` 在 `ClientApp.onCreate` 最先调用；init 之前的内存日志补写进
  文件；init 未调用/文件不可用时 `takePending` 退回 T55 内存语义（legacy 兜底）；
- 单批 64KB（原 8KB）：补报吞吐 ×8；Mac 端 256KB payload 上限内（JSON 转义有放大，
  中文原样过 UTF-8，余量充足）；
- 协议无变化：仍是 `upload-log{text}` 逐批追加，Mac 端零改动。

## 5. 验证要点

1. 真机配对（曾闪退的 T70 场景）→ 进入投屏页不崩；
2. 闪退一次 → 重新打开并连接 → Mac 端 `logs/phone-logs/<设备>.log` 尾部应出现
   `E/Crash: 未捕获异常` 与完整栈；
3. 断开 Mac 后操作 App 一段时间再连 → 补出断开期间的日志（游标追平后回到实时节奏）。

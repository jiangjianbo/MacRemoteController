# 详细设计：通信协议 v1（帧格式与消息目录）

> 本文件是跨端协议契约的**唯一权威定义**。三端（Swift / Kotlin / Swift-iOS）各自实现，靠互操作单测向量与 e2e 对齐；AGENTS.md §4 保留同款摘要供协作速查，演进时两处同步更新。
>
> 归属：系统级（跨端契约）。会话时序规则见 [session-lifecycle.md](session-lifecycle.md)，安全与信任见 [security.md](security.md)。

## 1. 传输与帧格式

传输层为 TCP，一端监听（默认端口 **6607**，可通过设置/`--port` 覆盖；另端口=主端口+1 为文件分享 HTTP）。debug 构建端口冲突时可自动浮动，release 构建必须使用默认/配置端口。消息为「帧」，字节布局：

```
偏移  长度  内容
0    2     magic 'M''S' (0x4D 0x53)
2    1     kind: 0x01=JSON 控制, 0x02=JPEG 视频帧(Mock 捕获源), 0x03=H.264 Annex-B 访问单元(真实捕获源, T64)
3    1     flags 保留（必须 0）
4    4     payload 长度（uint32 小端）
8    N     payload
```

编解码要点：

- 多字节字段统一**小端**（协议层显式定宽字节序，两端互通不受架构影响）。
- 接收侧必须处理**粘包/分片**（按帧头逐步解析），坏魔法数/超长帧按错误处理并恢复同步（Mac 端 `ProtocolFrame`、Android `core/Protocol.kt`、iOS CoreLogic 各有单测与共用测试向量）。
- 0x02 视频帧的 payload 即 JPEG 字节，无额外封装（T64 起 Mock 捕获源专用，供 e2e 与无屏幕录制权限时的降级画面）。
- 0x03（T64）payload 为 **H.264 Annex-B 访问单元**：若干「4 字节起始码 00 00 00 01 + NAL」；VideoToolbox 输出 AVCC 由 Mac 端转 Annex-B，首个访问单元与每个关键帧（IDR）前内嵌 SPS(7)/PPS(8)，无 B 帧（`AllowFrameReordering=false`，顺序=渲染顺序）；不带时间戳，接收端按到达顺序以本机单调时钟打 PTS。Android 端 MediaCodec 从流内参数集直接初始化（无需 csd 单独下发）；Android `core/H264Au.kt` 与 Mac `H264AnnexB` 各有 NAL 扫描单测。

## 2. JSON 控制消息

UTF-8、单层 JSON 对象；请求带 `op`，响应原样回带 `op`；请求可带 `id`，响应原样带回 `id`。握手阶段的消息（hello/hello-ack）一律为加密信封（见 §3）；握手后的控制消息不含敏感字段，保持明文。

### 2.1 手机 → Mac

| op | 字段 | 语义 |
|---|---|---|
| `hello`（信封） | 内层 `{token, deviceName, deviceId?, deviceToken?, model?, osVersion?}` | **必须为连接后第一条消息**。token 与 deviceToken 至少其一；deviceId 为手机安装级 UUID；model/osVersion 为机型与系统版本（如 "Android 15 · HyperOS 2.0.1.0"，T51 起上报，登记进设备目录） |
| `ping` | — | 保活（见 [session-lifecycle](session-lifecycle.md)） |
| `get-status` | — | 请求 `status` |
| `subscribe` | `{video, active?, viewportW?}` | 订阅视频帧。`active=false`=退后台降帧；`viewportW`=手机视口宽 px，Mac 按 min(设置 maxWidth, viewportW) 缩放 |
| `set-capture` | `{enabled?, fps?, quality?, maxWidth?}` | 调整捕获参数/开关 |
| `list-windows` | — | 请求 `windows` |
| `activate-window` | `{windowId}` | 激活（聚焦）指定窗口 |
| `mouse` | `{action: click\|double\|right\|down\|move\|drag\|up, x, y, no-ack?}` | x,y 为 **0~1 归一化坐标**（相对 Mac 屏幕全幅）；`no-ack=true` 时成功注入不回 `ok`（用于连续拖动降回执流量），参数错误/注入失败仍回 `error`（带原 `id`）；缺省/false 保持原 `ok` 回执（T87） |
| `scroll` | `{dx, dy, no-ack?}` | 像素增量；**dy>0=向下滚（内容上移）、dx>0=向右滚**；客户端按画面 fit 逆变换实现「内容跟手」，Mac 端以 wheel 像素单位注入（T45）；`no-ack` 语义同 `mouse`（T87） |
| `type-text` | `{text, submit?}` | 向 Mac 焦点文本框注入文字；`submit=true` 追加 Return |
| `press-key` | `{key, modifiers?}` | 单键 + 可选修饰键 |
| `upload-log` | `{text}` | 手机调试日志批量上报（T55），规则见 [session-lifecycle.md](session-lifecycle.md) |

### 2.2 Mac → 手机

| op | 字段 | 语义 |
|---|---|---|
| `hello-ack` | `{ok, protocol, serverName, mock, deviceToken?, macModel?, apkVersion?, apkCode?, apkPort?, apkUrl?}` | 握手应答。deviceToken/macModel 仅在配对签发/设备记忆时下发；apkVersion/apkCode 为可更新 APK 的版本；下载地址二选一：debug Mac 经本地文件分享下发 `apkPort`（GET `/file`），release Mac 从 GitHub 最新 Release 取得 `apkUrl`（绝对 HTTPS 下载地址）。见 §5，老客户端无这些字段 |
| `error` | `{code, message}` | 错误；错误码是跨端契约，客户端按码本地化文案 |
| `pong` | — | ping 应答 |
| `status` | `{...}` | get-status 应答 |
| `windows` | `{list:[{id,title,appName,x,y,w,h,onScreen}]}` | 窗口列表 |
| `screen-info` | `{width,height,pixelWidth,pixelHeight,fps,quality,maxWidth,mock}` | 当前捕获参数（订阅/参数变化时下发） |
| `capture-state` | `{enabled,permission,mock}` | 捕获开关与权限状态 |
| `ok` | `{action, echo?}` | 命令确认（echo 原样回带请求中的回显字段） |
| `heartbeat` | — | 服务端保活（T64）：对有视频订阅的会话每 15s 广播一次并刷新服务端空闲看门狗。事件驱动捕获静止画面无视频帧，保活不再依赖心跳视频帧；客户端按 unknown op 安全忽略 |

除上述 JSON 控制消息外，Mac 以视频帧外发画面：真实捕获源为 kind=0x03 H.264 访问单元，Mock 捕获源为 kind=0x02 JPEG（背压规则见 [session-lifecycle.md](session-lifecycle.md)）。

## 3. 握手加密信封（T44）

配对密钥随二维码下发（`k=<64hex>` 即 32 字节密钥的 hex），**QR 是带外信道，密钥不走网络**。

- hello 与 hello-ack **一律**封装为信封：`{"op":"hello","enc":"v1","data": base64(12B nonce ‖ 密文 ‖ 16B tag)}`，算法 **AES-256-GCM**；`data` 内层为原始 JSON（token/deviceId/deviceToken 等敏感字段不出明文）。
- **不保留明文回退**：手机端无 pairKey 直接拒绝连接（提示重新扫码）；Mac 端解密失败按鉴权失败处理（明文 `error` + 断开）。
- 三端实现：Swift `HelloCipher`（CryptoKit）、Kotlin `core/HelloCipher`（javax.crypto）、iOS CoreLogic `HelloCipher`，格式一致并有跨实现互操作单测。
- 变异验证：e2e 中 ack 明文回退会被测试拦截。

## 4. QR 配对格式

```
macscreen://connect?host=<ip>&port=<port>&token=<32hex>&name=<名称>&k=<64hex 配对密钥>
```

手机端解析见 Android `core/SavedMac` 与 iOS CoreLogic `PairingUri`（两端格式一致）。

## 5. 版本兼容与 APK 分发字段

- 协议 v1 内演进采用**可选字段**：新增字段一律可缺省，老客户端忽略未知字段（hello-ack 的 deviceToken/macModel/apk* 即按此演进）。
- 高频连续手势（T87）：客户端可在发送侧**合并尚未发出的连续 `drag`/`move` 与相邻 `scroll` 增量**（`scroll` 上下文只合并相邻增量，`drag` 只保留最新坐标），合并不得跨 `down`/`up`/`click`/`double`/`right` 等离散边界改变先后顺序；协议消息格式不变，Mac 仍逐条注入。连续 `drag`/`scroll` 可带 `no-ack:true`，离散点击等保留 `ok` 回执。
- **APK 版本 sidecar**：`build.sh` 构建 APK 时用 aapt 提取 versionName/versionCode 写入 `dist/apk-version.json`；Release 附件同时发布 APK 与 `apk-version.json`。
- **更新源（T80）**：
  - **debug Mac**：从自身可执行文件同目录/向上查找构建产物 APK 与 sidecar，hello-ack 附带 `apkVersion/apkCode/apkPort`，手机经本地文件分享服务下载（T46）。
  - **release Mac**：后台查询 GitHub 最新 Release（`api.github.com/repos/jiangjianbo/MacRemoteController/releases/latest`），读取 `apk-version.json` 资产与 APK 资产下载地址，hello-ack 附带 `apkVersion/apkCode/apkUrl`；手机直接经该 URL 下载 APK。
  - **iOS**：不依赖 Mac 下发，连接后直接查询同一 GitHub 最新 Release，按 tag 版本号与本地 `CFBundleShortVersionString` 比较，有新版本时展示更新横幅并打开 Release 页面（当前发布产物为模拟器包，无 IPA）。
- Android 端 `ApkUpdater` 优先使用 `apkUrl`，否则用 `http://<Mac host>:<apkPort>/file`；按 `apkCode` 比较本地 versionCode 后提示更新。老 APK 不认识这些字段，自然降级为不提示。

## 6. 演进约束（修改本协议时必读）

1. 帧头布局与字节序**不可变更**（三端互操作向量钉死）；新增能力走「新 op / 新可选字段」。
2. 新增 op 时同步更新：本文件消息目录、三端消息层实现与单测、e2e 断言、AGENTS.md §4 摘要。
3. 敏感字段不得出明文：凡涉令牌/设备标识的消息继续走信封或不得加入。
4. 错误码新增需同步客户端本地化映射（Android `ErrorTexts` 等）。

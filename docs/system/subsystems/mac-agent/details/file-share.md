# 详细设计：文件分享 HTTP 服务（FileShareServer，T33/T46）

> 归属：Mac 端子系统。安全约束（LANGuard 共用）见系统级 [security.md](../../../details/security.md)；APK 版本字段的协议语义见 [protocol-frame.md](../../../details/protocol-frame.md) §5。

## 1. 定位与参数

手机侧无数据线/商店渠道时，经局域网直接从 Mac 下载构建产物（默认 APK，也可任意文件）。

- 独立极小 HTTP 服务，端口 = **主端口 + 1**（默认 6608）；`--no-fileshare` 关闭；找到可分享文件时才实际提供下载。
- `logs/agent-info.json` 的 `shareUrl`（`http://<ip>:6608/file`）与 `shareFile`（本机路径）记录当前状态。

## 2. HTTP 行为规格

- 仅支持 **`GET /file` 与 `HEAD /file`** 单一路径；其他路径一律 404。
- **分块流式发送**：256KB/块，不整读文件进内存（支持大 APK/任意文件）。
- 响应带 Content-Length；中文文件名经 **RFC 5987 `filename*=UTF-8''`** 编码下发，保证浏览器保存名正确。
- 分享目标切换即时生效（菜单栏「手机扫码下载 APK…」窗口内「选择文件…」可分享任意文件，选完文件名/大小/最后修改时间刷新、下载地址不变）。
- 下载窗口提示文字显示：文件名、大小、**最后修改时间（本地时区 yyyy-MM-dd HH:mm；读取失败显示「未知」）**、下载地址与同网段提醒。
- 每次 `GET /file` 记录「手机下载文件：<名称>（来自 <peer>）」与「文件发送完成：<名称>（<字节>）」日志（供排查更新下载是否到达 Mac）。

## 3. 安全约束

- 与主 TCP 服务**共用同一 LANGuard 策略**：仅回环/同网段放行，公网/异网段一律拒绝。
- 单文件语义：无目录列举、无路径参数，下载面恒为一个文件——不构成文件系统读取面。

## 4. APK 分发与版本提示链路（T46/T80）

```
build.sh 构建 APK
   └─ aapt 提取 versionName/versionCode → dist/apk-version.json（sidecar）

debug Mac（本地构建产物）
   └─ resolveDefaultShareFile：先查可执行文件同目录 APK，再向上查找 dist/ 与 Android 构建输出
   └─ 分享的是 APK 且 sidecar 存在 → hello-ack 附 apkVersion/apkCode/apkPort
   └─ 手机 ApkUpdater 经 http://<Mac>:<apkPort>/file 下载安装

release Mac（GitHub 最新 Release）
   └─ 后台查询 GitHub latest release，缓存版本与资产 URL（默认 10 分钟刷新）
   └─ hello-ack 附 apkVersion/apkCode/apkUrl（GitHub APK 资产直链）
   └─ 手机 ApkUpdater 直接经 apkUrl 下载安装
   └─ T83：GitHub 暂无可用结果（旧 Release 缺 sidecar / 查询失败）时回退本地文件分享 apkPort

iOS（独立检查）
   └─ 连接后查询 GitHub latest release，tag 版本 > 本地版本 → 顶部更新横幅 → 打开 Release 页
```

老客户端不认识 apk* 字段（可选字段演进），自然降级为不提示；本地与 GitHub 都无可用 sidecar/APK 时同样不下发；release Mac 的 GitHub 查询失败（旧 Release 缺 sidecar、网络失败、代理不可用）时，只要本地有 APK + sidecar 就回退本地文件分享 `apkPort` 下发。

**T85 代理与容错（release Mac GitHub 检查）**：
- 每次 GitHub 请求（latest Release API、sidecar 资产）先按环境变量选代理，优先级（https 目标）：
  `https_proxy` > `HTTPS_PROXY` > `https-proxy` > `HTTPS-PROXY` > `http_proxy` > `HTTP_PROXY` > `http-proxy`
  > `HTTP-PROXY` > `all_proxy` > `ALL_PROXY` > `all-proxy` > `ALL-PROXY`（http 目标把 http_* 提前）；
  支持 `http://host:port`、裸 `host:port`、`socks5://host:port`。命中 `no_proxy`/`NO_PROXY` 时不走代理。
- 未设置任何代理变量 → 直连（显式清空 URLSession 代理字典，不依赖系统代理）；
  环境变量代理请求失败 → 记录原因并自动回退直连；代理值非法/协议不支持 → 忽略并直连。
- 请求运行在后台队列，单次超时默认 10s；网络错误、HTTP 非 2xx、JSON 解析失败、sidecar/APK 缺失
  都只记日志并返回 nil（release 回退本地分享），**不阻塞启动、鉴权、投屏、输入或文件分享**；
  Android 下载失败同样只回调 UI 错误提示，不影响连接。
- **debug 构建不检查 GitHub**：Mac `#if DEBUG` 的 `BuildFlavor` 不创建 `GitHubUpdateSource`、不发起
  任何 GitHub 请求，只用本地文件分享；iOS Debug 配置连接后同样跳过 `checkForUpdate()`。
- 注意：Finder 双击 `.app` 时继承 launchd 用户环境而非终端 `.zshrc` 变量；需在启动 Agent 的上下文
  导出代理变量（或 `launchctl setenv https_proxy ...`）才能被读取。

**可观测性（T83/T85）**：日志全链路落盘并可在菜单栏「打开日志目录」定位——
- 未指定 `--log-file`（Finder 双击 `.app` / launchd）默认写入 `~/Library/Logs/LAN-Mac-Controller/agent.log`
  （手机日志同目录 `phone-logs/`）；`scripts/start.sh` 仍写仓库 `logs/agent.log`；
- Mac 启动记录本地分享 APK 版本/缺 sidecar 原因；release 每次检查 GitHub 记录请求 URL、代理选择
  （代理地址/来源变量、直连或命中 no_proxy）、单次请求失败/超时原因（网络/HTTP 状态/解析/缺
  `apk-version.json` 资产/内容非法）与成功版本；hello-ack 记录下发或未下发更新提示
  （版本、来源端口或 GitHub URL、目标设备）；`GET /file` 记录下载开始与完成；
- 手机端 `Update`/`ApkUpdater` 标签把收到的 apk* 字段、版本比较结果、下载地址、进度、完成/失败写入
  AppLog，连接后随 `upload-log` 落盘 Mac 端手机日志——电脑端可同时看到「Mac 检查/下发」与「手机
  收到/判定/下载」两侧记录。

## 5. 二维码入口

菜单栏弹出二维码窗口（CoreImage `CIQRCodeGenerator`），内容即下载 URL——手机浏览器扫码或访问该 URL 触发下载；窗口同时显示文件名、大小与最后修改时间；与配对二维码（`macscreen://connect?...`）是两个不同窗口，勿混淆。

## 6. 测试

- 单测：FileShare 回环下载集成测试（swift test 内含）。
- e2e：`scripts/e2e.sh` 含 HTTP 下载成功与 404 断言。
- 人工：手机浏览器扫码下载 APK 并安装，对照文件大小（README 人工验证清单）。

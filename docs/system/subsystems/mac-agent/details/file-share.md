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
- 分享目标切换即时生效（菜单栏「手机扫码下载 APK…」窗口内「选择文件…」可分享任意文件，选完文件名/大小刷新、下载地址不变）。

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

iOS（独立检查）
   └─ 连接后查询 GitHub latest release，tag 版本 > 本地版本 → 顶部更新横幅 → 打开 Release 页
```

老客户端不认识 apk* 字段（可选字段演进），自然降级为不提示；sidecar 缺失或 GitHub 查询失败时同样不下发。

## 5. 二维码入口

菜单栏弹出二维码窗口（CoreImage `CIQRCodeGenerator`），内容即下载 URL——手机浏览器扫码或访问该 URL 触发下载；与配对二维码（`macscreen://connect?...`）是两个不同窗口，勿混淆。

## 6. 测试

- 单测：FileShare 回环下载集成测试（swift test 内含）。
- e2e：`scripts/e2e.sh` 含 HTTP 下载成功与 404 断言。
- 人工：手机浏览器扫码下载 APK 并安装，对照文件大小（README 人工验证清单）。

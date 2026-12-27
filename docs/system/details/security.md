# 详细设计：安全边界（网段准入、配对与设备信任、握手加密）

> 归属：系统级（三端共同遵守的安全契约）。协议帧与信封格式见 [protocol-frame.md](protocol-frame.md)；会话时限见 [session-lifecycle.md](session-lifecycle.md)。

## 1. 局域网准入（LANGuard）

连接建立后、鉴权前执行；规则对主 TCP 服务与文件分享 HTTP 服务一致：

- 放行：回环地址；IPv4 同网段（本机接口地址推断子网，RFC1918 段）；IPv6 同 /64 链路本地。
- 拒绝：公网地址一律拒绝；异网段拒绝。
- 已知局限：网段推断基于本机接口地址，多网卡/VPN 场景以实际路由为准，但公网地址在任何场景都不放行。
- 实现：Mac 端 `MacScreenCore/Net/LANGuard.swift`（接口表可注入，有单测）；客户端无对应守卫（客户端只主动发起连接，服务端负责准入）。

## 2. 配对与设备信任（T43/T44）

### 2.1 令牌体系

| 令牌 | 载体 | 生命周期 |
|---|---|---|
| 配对令牌 token（32 位 hex） | Mac 端生成，随 QR 下发（带外信道） | 长期有效，握手主凭据 |
| 配对密钥 k（32 字节） | 随 QR 下发 | 握手信封 AES-256-GCM 加密用；不走网络 |
| 设备令牌 deviceToken | Mac 按 deviceId 签发，hello-ack 回传，手机端持久化 | 见 2.2 |

### 2.2 设备目录与直连规则

首次扫码配对成功后，Mac 按 `deviceId` 登记设备（设备名/机型/系统版本/lastSeen/lastHost）并签发专用 `deviceToken`；此后手机 hello 只带 deviceToken 即可免扫码直连（T51：model/osVersion 上报同样刷新目录并在菜单栏展示）。

- **直连授权 = 双要素**：deviceId 与上次令牌必须成对匹配；单纯 deviceId 无论信任与否都不能直连。
- **非信任设备**：deviceToken 有效期 **8 小时**，直连成功自动续期；过期后直连被拒，须重新扫码恢复。
- **受信任设备**：令牌过期不影响直连；菜单栏关闭该设备「信任」= 取消过期豁免。
- **删除设备** = 撤销其 deviceToken，必须重新扫码。
- 实现：Mac 端 `Pairing/DeviceDirectory.swift` + `Session.swift` 鉴权状态机；客户端 Android `core/SavedMac`、iOS CoreLogic `SavedMac` 持久化 deviceToken。

## 3. 握手加密语义（与协议文档的关系）

信封**格式**（字段、nonce/tag 布局）定义在 [protocol-frame.md §3](protocol-frame.md#3-握手加密信封t44)；本文件记录安全语义层面的约束：

1. 令牌、deviceId、deviceToken 在传输全程不出明文——hello/hello-ack 必封信封，无密钥无法握手。
2. 不保留明文回退路径（按用户要求，防降级攻击）；解密失败视同鉴权失败：明文 `error` + 断开。
3. 握手后的控制消息不含敏感字段（约定使然，新增 op 时必须遵守，见 [protocol-frame.md §6](protocol-frame.md#6-演进约束修改本协议时必读)）。
4. 45 秒空闲断开与 5 秒 hello 时限（见 [session-lifecycle.md](session-lifecycle.md)）同时限制了重放窗口与挂起连接的资源占用。

## 4. 威胁模型小结

- **公网/跨网段攻击者**：LANGuard 直接拒绝，握手都不会开始。
- **同网段窃听者**：令牌与设备标识经 AES-256-GCM 加密；视频帧与控制消息为明文（局域网内信任网段，且不含敏感凭据——这是明确的取舍，如需全流量加密属协议 v2 范畴）。
- **同网段伪造客户端**：无配对密钥无法完成加密握手；有密钥无有效令牌同样被拒。
- **被盗 QR**：QR 含地址+token+密钥，等同配对凭据；泄露时可经菜单栏删除设备/重新生成配对撤销旧凭据（设备目录删除=撤销令牌）。

## 5. 文件分享服务的安全约束

文件分享 HTTP（主端口+1）复用同一 LANGuard 策略；仅支持单一路径 `GET/HEAD /file`、仅分享当前设定的单个文件（无目录列举/遍历面）。服务规格见 [mac-agent details/file-share.md](../subsystems/mac-agent/details/file-share.md)。

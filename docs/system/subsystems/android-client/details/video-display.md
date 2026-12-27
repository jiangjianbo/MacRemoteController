# Android 视频渲染：TextureView 平台契约与防线（T70/T72/T73/T74）

> 本文档是**权威设计事实**：记录 H.264 TextureView 显示路径三次真机事故的平台契约与对应
> 回归防线（单测），改动 VideoPane / H264Display / SurfaceFrameGate 前必读。

## 1. 三次真机事故与平台契约

三次事故同根同源：对 TextureView 平台语义的错误假设，且都被「无声失败」放大——没有任何
错误日志，用户只看到「闪退」「一直等待画面」「画面严重变形」。真机（Xiaomi 24117RK2CC /
HyperOS / Android 16）验证是唯一能暴露它们的方式。

### 1.1 T70：TextureView 不支持背景 drawable

`View.setBackgroundColor` → `setBackground` → `TextureView.setBackgroundDrawable` 抛
`UnsupportedOperationException`。黑底必须由容器（VideoPane 自身 FrameLayout）提供；
TextureView 首帧前透明，露容器黑底，视觉不变。

### 1.2 T72：TextureView 只有被绘制过才有 SurfaceTexture

不可见（`INVISIBLE`/`GONE`）视图不参与绘制 → `onSurfaceTextureAvailable` 永不回调 →
surface 永不就绪。**任何「等 surface 再处理帧」的路径都必须有缓存兜底**：surface 为空时
帧进 [SurfaceFrameGate] 缓存并强制转可见，surface 回调补交——任何 AU 不得无声丢弃。
曾因「初始 INVISIBLE + surface 为空直接 return」形成死锁：能转可见的代码排在 surface
检查之后，永远执行不到（真机「一直等待画面」）。

### 1.3 T73：TextureView 先拉伸铺满视图，再套 transform 矩阵

矩阵的坐标基底是**已拉伸到视图尺寸的内容**，不是缓冲原始像素。X/Y 缩放必须分别乘
`bufW/viewW`、`bufH/viewH` 撤销预拉伸；均匀 scale 在宽高比不一致的视图上会把画面纵向
爆拉、横向相对压扁、平移错位（真机「顶部压到上三分之一、字横向压扁看不清、底部溢出屏幕」）。
修正后的显示模型：缓冲点 x 显示在 `scale*x + (view - buf*scale)/2 + pan` 处
（scale = fit×zoom），与 JPEG 通道及 [MouseMapper.normalizedZoomed] 触控逆映射**严格
同一模型**——点哪打哪不随通道改变。

## 2. 防线与测试映射（T74，纯 JVM 单测，`gradle :core:test`）

| 事故 | 纯逻辑落点 | 回归防线（测试） |
|---|---|---|
| T73 画面变形 | `H264Display.transformArgs` | H264DisplayTest：非等比视图必须非均匀缩放（T73 回归断言）、两方向有效缩放一致（不变形）、letterbox 满宽居中、zoom 倍数、**与 MouseMapper 触控映射往返交叉验证**（显示与点哪打哪永远同模型）、非法输入 |
| T72 等待画面/丢帧 | `SurfaceFrameGate` | SurfaceFrameGateTest：surface 就绪前帧进缓存不丢、就绪后一次性补交最新帧、就绪后直通、surface 销毁清缓存（不补陈帧）、未就绪不得提前抽走缓存 |
| T71 日志补报 | `CursorLogFile` | CursorLogFileTest：游标推进不重不漏、**跨实例（崩溃模拟）补报**、UTF-8 批尾半个汉字回退、游标越界归零、软轮转（追平才轮转）/硬轮转（强制）、单批上限 |
| T70 背景闪退 | —（纯 View 配置错误，无纯逻辑可抽） | 无 JVM 单测可达：契约由本文档与 VideoPane 注释固化，验证靠真机（见下） |

T71 的 Android 侧粘合（logcat 镜像/内存环/SharedPreferences 游标存储）留在 app 模块
`AppLog`，文件/游标逻辑全部委托 core，保证逻辑可测。

## 3. 真机验证步骤（无线调试）

1. `adb install -r` 安装 app，进入投屏页连接（配对或直连）。
2. `adb logcat -d | grep H264`：应见「解码器已启动（提示 WxH）」与「解码输出 WxH」，
   无 FATAL。
3. 画面区应显示 Mac 桌面：满宽 letterbox 居中、不变形；放大后点哪打哪（触控与显示同模型）。
4. 画面异常时看 Mac 端 `logs/phone-logs/<设备名>-<deviceId前8位>.log`（T71 补报，含 H264
   诊断行），无需复现即可取日志。

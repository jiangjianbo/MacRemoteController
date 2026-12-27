package com.macscreen.core.voice

/**
 * 本地语音识别适配器统一接口（T52 适配器模式）。
 * start 后开始聆听；识别结束（成功/失败/取消）回调 onResult，空串=无文本。
 */
interface VoiceRecognizer {
    fun start(onResult: (String) -> Unit)
    fun stop()
    fun destroy()
}

/**
 * 本地语音适配器种类：App 启动时按 ROM 画像选定，一次选定全程复用。
 */
enum class VoiceAdapterKind {
    /** 小米/红米/POCO（MIUI/HyperOS）：默认识别服务为自研 MiBrain，需专用兜底逻辑。 */
    XIAOMI,
    /** 其余设备：标准 SpeechRecognizer 路径（跟随系统语言、优先离线、严格诊断门禁）。 */
    GENERIC;

    /** 日志用显示名（core 无 Android 资源依赖）；设置页展示走 app 的 strings（adapter_* 文案）。 */
    fun label(): String = when (this) {
        XIAOMI -> "小米专用"
        GENERIC -> "标准通用"
    }
}

/**
 * 适配器选择（纯函数）：ROM 画像 → 适配器种类。
 * 小米系走 XIAOMI——其 isRecognitionAvailable 判定依赖 Google 语音组件，对自研
 * MiBrain 服务经常误报 false，不能沿用通用路径的严格门禁。
 */
object VoiceAdapterSelector {
    fun select(profile: RomProfile): VoiceAdapterKind =
        if (profile.isXiaomi) VoiceAdapterKind.XIAOMI else VoiceAdapterKind.GENERIC
}

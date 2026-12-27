package com.macscreen.core

/**
 * H.264 解码 surface 门控（T72 真机教训，勿回退）：TextureView 只有被绘制过才有
 * SurfaceTexture，surface 就绪前到达的帧**不能无声丢弃**——缓存最新 AU，surface 就绪后
 * 由调用方补交（首帧通常内嵌 SPS/PPS 可直接起解码器；中间帧被更新的帧覆盖属于安全丢弃，
 * 解码器等下一个关键帧自愈）。任何 AU 都必须要么被提交、要么进缓存——这是 T72「等待画面」
 * 死锁（帧无声消失）的回归防线。
 */
class SurfaceFrameGate {

    @Volatile private var ready = false
    private var pending: ByteArray? = null

    /** surface 是否已就绪。 */
    val isReady: Boolean get() = ready

    /** surface 就绪（TextureView onSurfaceTextureAvailable）。调用方随后应 [takePending] 补交缓存帧。 */
    fun onSurfaceReady() {
        ready = true
    }

    /** surface 销毁（视图分离/重建）：清缓存，避免补交陈帧。 */
    fun onSurfaceLost() {
        ready = false
        synchronized(this) { pending = null }
    }

    /**
     * 收到 AU：就绪时原样返回（调用方直接提交解码器）；未就绪时缓存最新帧并返回 null
     * （调用方应触发视图可见性，等 surface 就绪后 [takePending]）。
     */
    fun offer(au: ByteArray): ByteArray? = synchronized(this) {
        if (ready) return au
        pending = au
        null
    }

    /** surface 就绪后取待补交的最新缓存帧（一次性，取后清空）；未就绪保持缓存返回 null。 */
    fun takePending(): ByteArray? = synchronized(this) {
        if (!ready) return null   // 未就绪不得提前抽走缓存——帧必须等 surface 就绪后补交
        pending.also { pending = null }
    }
}

package com.macscreen.client

import android.content.Context
import com.macscreen.core.CloseReason
import com.macscreen.core.ConnectError
import com.macscreen.core.MacConnectException
import com.macscreen.core.voice.TranscribeException

/**
 * 技术错误 → 本地化提示（T62）。core 模块不依赖 Android 资源，异常/事件只带结构化的码与参数，
 * 由这里映射成当前界面语言的文案；码以外的原始 message 仅用于日志。
 */
internal object ErrorTexts {

    /** 连接 / 发送失败：结构化码优先，其余（套接字异常等）原样展示 message。 */
    fun connect(context: Context, e: Throwable): String =
        if (e is MacConnectException) connectError(context, e.code) else e.message ?: e.javaClass.simpleName

    private fun connectError(context: Context, code: ConnectError): String = when (code) {
        ConnectError.ALREADY_CONNECTED -> context.getString(R.string.connect_err_already_connected)
        ConnectError.PAIR_KEY_MISSING -> context.getString(R.string.err_need_pair_key)
        ConnectError.PAIR_KEY_INVALID -> context.getString(R.string.connect_err_pair_key_invalid)
        ConnectError.ACK_DECRYPT_FAILED -> context.getString(R.string.connect_err_ack_decrypt)
        ConnectError.AUTH_REJECTED -> context.getString(R.string.connect_err_auth_rejected)
        ConnectError.HANDSHAKE_TIMEOUT -> context.getString(R.string.connect_err_handshake_timeout)
        ConnectError.NOT_CONNECTED -> context.getString(R.string.connect_err_not_connected)
    }

    /** 连接断开原因。 */
    fun closed(context: Context, reason: CloseReason?): String = when (reason?.code) {
        CloseReason.PEER_CLOSED -> context.getString(R.string.close_peer_closed)
        CloseReason.READ_ERROR -> context.getString(R.string.close_read_error)
        CloseReason.PROCESS_ERROR ->
            context.getString(R.string.close_process_error_fmt, reason.detail ?: "")
        else -> context.getString(R.string.close_unknown)
    }

    /**
     * Mac 端 error 事件：已知码给本地化说明，未知码回退展示 Mac 的原始 message
     * （老版本 Mac 端 / 新增码，宁可显示中文原文也不吞掉信息）。
     */
    fun macError(context: Context, code: String, message: String): String = when (code) {
        "auth" -> context.getString(R.string.mac_err_auth)
        "forbidden" -> context.getString(R.string.mac_err_forbidden)
        "bad-request" -> context.getString(R.string.mac_err_bad_request)
        "unsupported-op" -> context.getString(R.string.mac_err_unsupported_op)
        "inject-failed" -> context.getString(R.string.mac_err_inject_failed)
        "bad-key" -> context.getString(R.string.mac_err_bad_key)
        "window-not-found" -> context.getString(R.string.mac_err_window_not_found)
        "log-upload-disabled" -> context.getString(R.string.mac_err_log_upload_disabled)
        else -> message
    }

    /** 转写（云端 / 本地大模型）失败。 */
    fun transcribe(context: Context, e: Throwable): String =
        if (e !is TranscribeException) e.message ?: e.javaClass.simpleName
        else when (e.code) {
            // HTTP 状态行本身语言无关且已含服务端细节，原样展示
            TranscribeException.Code.HTTP_STATUS -> e.message ?: ""
            TranscribeException.Code.EMPTY_RESPONSE -> context.getString(R.string.transcribe_empty_response)
            TranscribeException.Code.MISSING_FIELD ->
                context.getString(R.string.transcribe_missing_field_fmt, e.args.firstOrNull() ?: "")
            TranscribeException.Code.SERVICE_ERROR ->
                context.getString(R.string.transcribe_service_error_fmt, e.args.firstOrNull() ?: "")
            TranscribeException.Code.NO_MODEL -> context.getString(R.string.transcribe_no_model)
            TranscribeException.Code.BAD_RESPONSE ->
                context.getString(R.string.transcribe_bad_response_fmt, e.args.firstOrNull() ?: "")
        }
}

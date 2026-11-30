package com.example.yisheng.core

import org.json.JSONObject
import java.util.Base64

/** App 发给翻译会话的事件（已编码成 JSON 文本）。 */
object ClientEvents {
    /** 完整的会话配置（JSON 对象文本），由服务器在签发令牌时给出。 */
    fun sessionUpdate(sessionJson: String): String =
        """{"type":"session.update","session":$sessionJson}"""

    /** 一块 24kHz 单声道 PCM16 音频。 */
    fun appendAudio(pcm: ByteArray): String {
        // base64 不含需要转义的字符，直接拼接比走 JSON 库快得多（每秒 5 次）。
        val audio = Base64.getEncoder().encodeToString(pcm)
        return """{"type":"session.input_audio_buffer.append","audio":"$audio"}"""
    }

    /** 请求收尾：服务端会把剩余译音发完，再回 `session.closed`。 */
    const val CLOSE = """{"type":"session.close"}"""
}

/** 翻译会话发回的事件。 */
sealed interface ServerEvent {
    data object SessionCreated : ServerEvent

    /** 译音，24kHz 单声道 PCM16。 */
    class OutputAudio(val pcm: ByteArray) : ServerEvent

    /** 译文增量。 */
    data class OutputTranscript(val delta: String) : ServerEvent

    /** 原文转写增量。 */
    data class InputTranscript(val delta: String) : ServerEvent

    data object SessionClosed : ServerEvent

    data class Error(val code: String, val message: String) : ServerEvent

    /** 认不出的事件类型，忽略即可。 */
    data class Unknown(val type: String) : ServerEvent

    companion object {
        /** 解析失败或缺少必要字段时返回 null。 */
        fun decode(text: String): ServerEvent? {
            val json = runCatching { JSONObject(text) }.getOrNull() ?: return null
            val type = json.optString("type").ifEmpty { return null }
            // optString 对 JSON null 会返回字符串 "null"，所以先判断字段确实是字符串。
            val delta = (json.opt("delta") as? String)

            return when (type) {
                "session.created" -> SessionCreated
                "session.output_audio.delta" -> {
                    val pcm = delta?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }
                    pcm?.let(::OutputAudio)
                }
                "session.output_transcript.delta" -> delta?.let(::OutputTranscript)
                "session.input_transcript.delta" -> delta?.let(::InputTranscript)
                "session.closed" -> SessionClosed
                "error" -> {
                    val error = json.optJSONObject("error")
                    Error(
                        code = (error?.opt("code") as? String) ?: "unknown",
                        message = (error?.opt("message") as? String) ?: "",
                    )
                }
                else -> Unknown(type)
            }
        }
    }
}

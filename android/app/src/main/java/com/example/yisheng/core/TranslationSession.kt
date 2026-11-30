package com.example.yisheng.core

import kotlinx.coroutines.flow.Flow

/** 连接走的线路。 */
enum class Route {
    /** 手机直接连 OpenAI，延迟最低。 */
    DIRECT,

    /** 经自建服务器转发，OpenAI 不可直达的网络下使用。 */
    RELAY,
}

/** 用户在设置里选的线路偏好。 */
enum class RoutePreference(val key: String) {
    /** 先试直连，连不上自动改走中转。 */
    AUTOMATIC("automatic"),
    DIRECT("direct"),
    RELAY("relay");

    companion object {
        fun fromKey(key: String?): RoutePreference? = entries.firstOrNull { it.key == key }
    }
}

/** 建立一条翻译连接所需的全部信息。 */
data class TranslationEndpoint(
    val url: String,
    val bearerToken: String,
    val route: Route,
    /** 仅直连：连上后要发出的会话配置。中转路线由服务器代发。 */
    val sessionJson: String?,
)

sealed class TranslationError(detail: String? = null) : Exception(detail) {
    /** 登录令牌无效。 */
    data object Unauthorized : TranslationError() {
        private fun readResolve(): Any = Unauthorized
    }

    /** 今日额度用完。 */
    data object QuotaExceeded : TranslationError() {
        private fun readResolve(): Any = QuotaExceeded
    }

    /** 在限定时间内没有连上。 */
    data object Timeout : TranslationError() {
        private fun readResolve(): Any = Timeout
    }

    /** 网络不可达或连接中断。 */
    data class Unreachable(val detail: String) : TranslationError(detail)

    /** 握手被服务器以该 HTTP 状态码拒绝。 */
    data class Rejected(val status: Int) : TranslationError("HTTP $status")

    /** OpenAI 一侧出错（经中转转述）。 */
    data object Upstream : TranslationError() {
        private fun readResolve(): Any = Upstream
    }

    /** 翻译会话返回的错误事件。 */
    data class Server(val code: String, val detail: String) : TranslationError(detail)
}

/** 会话运行期间上报给调用方的事件。 */
sealed interface SessionEvent {
    data class SourceText(val delta: String) : SessionEvent
    data class TranslatedText(val delta: String) : SessionEvent

    /** 译音，24kHz 单声道 PCM16。 */
    class Audio(val pcm: ByteArray) : SessionEvent

    /** 会话结束。`error` 为 null 表示正常收尾。之后不会再有事件。 */
    data class Closed(val error: TranslationError?) : SessionEvent
}

/** 一条翻译会话。直连和中转共用同一实现，测试时可替换。 */
interface TranslationSession {
    /** 建立连接并等到服务端就绪。失败时抛出 [TranslationError]。 */
    suspend fun open(timeoutMillis: Long)

    /** 只能有一个消费者。 */
    val events: Flow<SessionEvent>

    /** 发送一块 PCM16 音频。不阻塞，保证按调用顺序送出。可在任意线程调用。 */
    fun sendAudio(pcm: ByteArray)

    /** 正常收尾：通知服务端并等它把剩余译音发完（最多等 [graceMillis]）。 */
    suspend fun finish(graceMillis: Long)

    /** 立即断开。 */
    fun cancel()
}

package com.example.yisheng.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/**
 * 基于 OkHttp WebSocket 的翻译会话。
 *
 * 直连时对端是 OpenAI，中转时对端是自建服务器；两者说的是同一套协议，
 * 区别只在 [TranslationEndpoint] 里的地址和令牌。
 */
class WebSocketTranslationSession(
    private val endpoint: TranslationEndpoint,
    private val client: OkHttpClient = ApiClient.defaultHttpClient,
    /** 单调时钟（纳秒），只用来判断错误事件离断开有多久；测试时可替换。 */
    private val nanoTime: () -> Long = System::nanoTime,
) : TranslationSession {

    private val channel = Channel<SessionEvent>(Channel.UNLIMITED)
    override val events: Flow<SessionEvent> = channel.receiveAsFlow()

    private val ready = CompletableDeferred<Unit>()
    private val lock = Any()
    private var closed = false

    /**
     * 服务端通过 error 事件说明的原因，以及收到它的时刻。
     *
     * error 事件有两种：致命的（随后马上断开，例如额度用完）和不致命的（会话照常继续，
     * 例如某个参数不被接受）。只有紧跟着断开的那一种才算这次会话结束的原因——
     * 否则一次无关紧要的警告会让后面每一次正常收尾都被当成失败，断线也不再重连。
     */
    private var pendingError: TranslationError? = null
    private var pendingErrorAt = 0L

    @Volatile
    private var socket: WebSocket? = null

    override suspend fun open(timeoutMillis: Long) {
        val request = Request.Builder()
            .url(endpoint.url)
            .header("Authorization", "Bearer ${endpoint.bearerToken}")
            .build()
        val socket = client.newWebSocket(request, Listener())
        this.socket = socket

        try {
            withTimeout(timeoutMillis) { ready.await() }
        } catch (_: TimeoutCancellationException) {
            socket.cancel()
            close(TranslationError.Timeout)
            throw TranslationError.Timeout
        } catch (error: TranslationError) {
            socket.cancel()
            close(error)
            throw error
        } catch (cancelled: CancellationException) {
            // 页面关掉等原因取消了连接：必须把正在握手的 socket 也关掉。
            // 否则它稍后连上了却没人管，会一直开着占用户的额度。
            socket.cancel()
            close(null, graceful = true)
            throw cancelled
        }

        endpoint.sessionJson?.let { socket.send(ClientEvents.sessionUpdate(it)) }
    }

    override fun sendAudio(pcm: ByteArray) {
        val socket = socket ?: return
        // 网络卡住时最多积压约 10 秒音频，再多就丢掉：同传宁可跳过也不要越积越晚。
        if (socket.queueSize() > MAX_QUEUED_BYTES) return
        socket.send(ClientEvents.appendAudio(pcm))
    }

    override suspend fun finish(graceMillis: Long) {
        socket?.send(ClientEvents.CLOSE)
        // 文档提示：必须等到 session.closed 再断开，否则会丢掉最后一段译音。
        var waited = 0L
        while (waited < graceMillis) {
            if (synchronized(lock) { closed }) return
            delay(50)
            waited += 50
        }
        cancel()
    }

    override fun cancel() {
        socket?.cancel()
        close(null, graceful = true)
    }

    private fun handle(event: ServerEvent) {
        when (event) {
            is ServerEvent.OutputAudio -> channel.trySend(SessionEvent.Audio(event.pcm))
            is ServerEvent.OutputTranscript -> channel.trySend(SessionEvent.TranslatedText(event.delta))
            is ServerEvent.InputTranscript -> channel.trySend(SessionEvent.SourceText(event.delta))
            ServerEvent.SessionClosed -> {
                socket?.close(1000, null)
                close(null, graceful = true)
            }
            // 致命的错误事件之后服务端会马上断开：先记下原因，断开时一并上报。
            is ServerEvent.Error -> synchronized(lock) {
                pendingError = errorFor(event.code, event.message)
                pendingErrorAt = nanoTime()
            }
            ServerEvent.SessionCreated, is ServerEvent.Unknown -> Unit
        }
    }

    /**
     * 只有第一次调用生效，保证 `Closed` 恰好发出一次。
     * @param graceful 正常收尾（收到 `session.closed`，或本端主动取消）。
     */
    private fun close(error: TranslationError?, graceful: Boolean = false) {
        val reason = synchronized(lock) {
            if (closed) return
            closed = true
            val recent = pendingError?.takeIf { nanoTime() - pendingErrorAt <= ERROR_LINGER_NANOS }
            if (graceful) null else recent ?: error
        }
        channel.trySend(SessionEvent.Closed(reason))
        channel.close()
    }

    private inner class Listener : WebSocketListener() {
        override fun onMessage(webSocket: WebSocket, text: String) {
            val event = ServerEvent.decode(text) ?: return
            if (!ready.isCompleted) {
                // 服务端连上后会先发一条 session.created；收到任何非错误消息都视为就绪。
                if (event is ServerEvent.Error) {
                    ready.completeExceptionally(errorFor(event.code, event.message))
                    return
                }
                ready.complete(Unit)
            }
            handle(event)
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
            finished(closeCodeError(code) ?: TranslationError.Unreachable("connection closed ($code)"))
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            finished(closeCodeError(code) ?: TranslationError.Unreachable("connection closed ($code)"))
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            finished(handshakeError(response) ?: TranslationError.Unreachable(t.message ?: t.javaClass.simpleName))
        }

        private fun finished(error: TranslationError) {
            // 还没就绪就断了：让 open() 抛出原因。已正常收尾的会话这里不会再生效。
            if (!ready.isCompleted) ready.completeExceptionally(error)
            close(error)
        }
    }

    private companion object {
        /** 约 50 块 200ms 的音频（每块 base64 后约 13KB）。 */
        const val MAX_QUEUED_BYTES = 650_000L

        /** error 事件之后这么久之内断开，才认为断开是它造成的。 */
        const val ERROR_LINGER_NANOS = 5_000_000_000L

        /** 与 server/src/realtime/relay.ts 约定的应用层关闭码。 */
        const val CLOSE_QUOTA = 4008
        const val CLOSE_UPSTREAM = 4502

        fun errorFor(code: String, message: String): TranslationError = when (code) {
            "quota_exceeded", "service_quota_exceeded" -> TranslationError.QuotaExceeded
            "upstream_error" -> TranslationError.Upstream
            else -> TranslationError.Server(code, message)
        }

        fun closeCodeError(code: Int): TranslationError? = when (code) {
            CLOSE_QUOTA -> TranslationError.QuotaExceeded
            CLOSE_UPSTREAM -> TranslationError.Upstream
            else -> null
        }

        /** 握手被 HTTP 状态码拒绝时的原因；不是这种情况返回 null。 */
        fun handshakeError(response: Response?): TranslationError? {
            val status = response?.code ?: return null
            return when {
                status == 101 -> null
                status == 401 || status == 403 -> TranslationError.Unauthorized
                // 同是 429，“额度用完”不该重试，“请求太频繁”稍后再试就好。
                // 握手失败时服务器把错误码放在响应头里说明是哪一种。
                status == 429 && response.header("X-Error-Code") == "rate_limited" -> TranslationError.Rejected(429)
                status == 429 -> TranslationError.QuotaExceeded
                status >= 400 -> TranslationError.Rejected(status)
                else -> null
            }
        }
    }
}

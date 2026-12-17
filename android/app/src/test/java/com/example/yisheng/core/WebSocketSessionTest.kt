package com.example.yisheng.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

class WebSocketSessionTest {
    private lateinit var server: MockWebServer
    private val received = CopyOnWriteArrayList<JSONObject>()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() = server.shutdown()

    private fun url() = server.url("/v1/realtime/translations").toString().replaceFirst("http", "ws")

    private fun session(sessionJson: String? = null) = WebSocketTranslationSession(
        TranslationEndpoint(url(), "token-123", Route.DIRECT, sessionJson)
    )

    /** 模仿翻译服务：连上先打招呼，收到音频回一段译文和译音，收到 close 就收尾。 */
    private fun translator(closeCode: Int? = null) = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            webSocket.send("""{"type":"session.created"}""")
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val event = JSONObject(text)
            received += event
            when (event.getString("type")) {
                "session.input_audio_buffer.append" -> {
                    if (closeCode != null) {
                        webSocket.close(closeCode, "bye")
                        return
                    }
                    webSocket.send("""{"type":"session.input_transcript.delta","delta":"hello"}""")
                    webSocket.send("""{"type":"session.output_transcript.delta","delta":"你好"}""")
                    webSocket.send("""{"type":"session.output_audio.delta","delta":"AQIDBA=="}""")
                }
                "session.close" -> {
                    webSocket.send("""{"type":"session.closed"}""")
                    webSocket.close(1000, null)
                }
            }
        }
    }

    @Test
    fun `完整的一轮：连接、发配置和音频、收译文译音、正常收尾`() = runBlocking {
        server.enqueue(MockResponse().withWebSocketUpgrade(translator()))
        val session = session(sessionJson = """{"model":"x"}""")

        session.open(timeoutMillis = 3_000)
        session.sendAudio(byteArrayOf(1, 2, 3, 4))
        session.finish(graceMillis = 3_000)
        val events = withTimeout(3_000) { session.events.toList() }

        assertEquals("Bearer token-123", server.takeRequest().getHeader("Authorization"))
        assertEquals(
            listOf("session.update", "session.input_audio_buffer.append", "session.close"),
            received.map { it.getString("type") },
        )
        assertEquals(SessionEvent.SourceText("hello"), events[0])
        assertEquals(SessionEvent.TranslatedText("你好"), events[1])
        assertTrue(events[2] is SessionEvent.Audio)
        // 正常收尾：最后一个事件是不带错误的 Closed，而且只有一个。
        assertEquals(SessionEvent.Closed(null), events.last())
        assertEquals(1, events.count { it is SessionEvent.Closed })
    }

    @Test
    fun `握手被拒时按状态码归类`() = runBlocking {
        suspend fun openAgainst(status: Int, errorCode: String? = null): TranslationError {
            server.enqueue(MockResponse().setResponseCode(status).apply {
                errorCode?.let { setHeader("X-Error-Code", it) }
            })
            try {
                session().open(timeoutMillis = 3_000)
            } catch (error: TranslationError) {
                return error
            }
            fail("应当抛出错误")
            throw IllegalStateException()
        }

        assertEquals(TranslationError.Unauthorized, openAgainst(401))
        assertEquals(TranslationError.QuotaExceeded, openAgainst(429))
        assertEquals(TranslationError.QuotaExceeded, openAgainst(429, "quota_exceeded"))
        // 同是 429，被限流时可以稍后重试，不能当成额度用完。
        assertEquals(TranslationError.Rejected(429), openAgainst(429, "rate_limited"))
        assertEquals(TranslationError.Rejected(409), openAgainst(409, "too_many_sessions"))
        assertEquals(TranslationError.Rejected(503), openAgainst(503))
    }

    @Test
    fun `连上后迟迟没有回应算超时`() = runBlocking {
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {}))
        try {
            session().open(timeoutMillis = 300)
            fail("应当抛出错误")
        } catch (error: TranslationError) {
            assertEquals(TranslationError.Timeout, error)
        }
    }

    @Test
    fun `连上就收到错误事件时，连接失败并带上原因`() = runBlocking {
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                webSocket.send("""{"type":"error","error":{"code":"upstream_error","message":"上游挂了"}}""")
            }
        }))
        try {
            session().open(timeoutMillis = 3_000)
            fail("应当抛出错误")
        } catch (error: TranslationError) {
            assertEquals(TranslationError.Upstream, error)
        }
    }

    @Test
    fun `服务器因额度用完断开时，关闭原因是额度用完`() = runBlocking {
        server.enqueue(MockResponse().withWebSocketUpgrade(translator(closeCode = 4008)))
        val session = session()
        session.open(timeoutMillis = 3_000)
        session.sendAudio(byteArrayOf(1, 2))

        val events = withTimeout(3_000) { session.events.toList() }
        assertEquals(SessionEvent.Closed(TranslationError.QuotaExceeded), events.last())
    }

    /** 连上后先发一条不致命的警告（会话照常继续），之后按 [onAudio] 处理音频。 */
    private fun warningThen(onAudio: (WebSocket) -> Unit = {}) = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            webSocket.send("""{"type":"session.created"}""")
            webSocket.send("""{"type":"error","error":{"code":"invalid_value","message":"unsupported parameter"}}""")
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            when (JSONObject(text).getString("type")) {
                "session.input_audio_buffer.append" -> onAudio(webSocket)
                "session.close" -> {
                    webSocket.send("""{"type":"session.closed"}""")
                    webSocket.close(1000, null)
                }
            }
        }
    }

    @Test
    fun `不致命的错误事件之后正常收尾，不算失败`() = runBlocking {
        server.enqueue(MockResponse().withWebSocketUpgrade(warningThen()))
        val session = session()
        session.open(timeoutMillis = 3_000)
        delay(200) // 等警告送到

        session.finish(graceMillis = 3_000)
        val events = withTimeout(3_000) { session.events.toList() }
        assertEquals(SessionEvent.Closed(null), events.last())
    }

    @Test
    fun `很久之前的错误事件不算这次断线的原因`() = runBlocking {
        server.enqueue(MockResponse().withWebSocketUpgrade(warningThen { it.close(1011, "boom") }))
        val clock = AtomicLong(0)
        val session = WebSocketTranslationSession(
            TranslationEndpoint(url(), "token-123", Route.RELAY, null), nanoTime = clock::get,
        )
        session.open(timeoutMillis = 3_000)
        delay(200) // 等警告送到

        // 十分钟后连接意外断开：应当报告连接原因（可重连），而不是那条旧警告（不可重连）。
        clock.set(600_000_000_000L)
        session.sendAudio(byteArrayOf(1, 2))
        val closed = withTimeout(3_000) { session.events.toList() }.last() as SessionEvent.Closed
        assertTrue("实际是 ${closed.error}", closed.error is TranslationError.Unreachable)
    }

    @Test
    fun `错误事件之后马上断开时，以错误事件为准`() = runBlocking {
        server.enqueue(MockResponse().withWebSocketUpgrade(warningThen { it.close(1011, "boom") }))
        val session = session()
        session.open(timeoutMillis = 3_000)
        delay(200)

        session.sendAudio(byteArrayOf(1, 2))
        val closed = withTimeout(3_000) { session.events.toList() }.last() as SessionEvent.Closed
        assertEquals(TranslationError.Server("invalid_value", "unsupported parameter"), closed.error)
    }

    @Test
    fun `连接途中被取消时，正在握手的连接也被关掉`() = runBlocking {
        val dropped = CountDownLatch(1)
        // 服务器接受了连接但一直不说话：客户端停在“等第一条消息”。
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = dropped.countDown()
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = dropped.countDown()
        }))
        val session = session()
        val opening = launch(Dispatchers.Default) { session.open(timeoutMillis = 30_000) }
        server.takeRequest(3, TimeUnit.SECONDS)
        delay(200)

        opening.cancelAndJoin()
        assertTrue("取消后连接仍然开着", dropped.await(3, TimeUnit.SECONDS))
    }
}

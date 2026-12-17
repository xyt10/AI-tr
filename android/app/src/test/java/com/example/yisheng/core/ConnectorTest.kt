package com.example.yisheng.core

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/** 不真正联网的会话：只记录被要求连哪条线路，并按设定成功或失败。 */
private class FakeSession(private val failure: TranslationError?) : TranslationSession {
    override val events: Flow<SessionEvent> = emptyFlow()
    override suspend fun open(timeoutMillis: Long) {
        failure?.let { throw it }
    }
    override fun sendAudio(pcm: ByteArray) = Unit
    override suspend fun finish(graceMillis: Long) = Unit
    override fun cancel() = Unit
}

class ConnectorTest {
    private lateinit var server: MockWebServer
    private var mintStatus = 200
    private var mintErrorCode = "upstream_error"
    private var mintRequests = 0

    /** 直连会话连接时抛出的错误；null 表示连得上。 */
    private var directError: TranslationError? = null
    private val routes = mutableListOf<Route>()
    private var clock = 1_000_000L

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path != "/realtime/client-secret") return MockResponse().setResponseCode(404)
                mintRequests++
                return if (mintStatus == 200) {
                    MockResponse().setBody(
                        """{"mintId":"m-1","clientSecret":"ek_abc","url":"wss://api.openai.com/v1/realtime/translations?model=x","session":{"model":"x"}}"""
                    )
                } else {
                    MockResponse().setResponseCode(mintStatus)
                        .setBody("""{"error":{"code":"$mintErrorCode","message":"不行"}}""")
                }
            }
        }
        server.start()
    }

    @After
    fun tearDown() = server.shutdown()

    private fun connector(): TranslationConnector {
        val api = ApiClient(server.url("/").toString(), InMemoryTokenStore(AuthTokens(fakeJwt(900), "r1")))
        return TranslationConnector(api, now = { clock }) { endpoint ->
            routes += endpoint.route
            FakeSession(if (endpoint.route == Route.DIRECT) directError else null)
        }
    }

    @Test
    fun `自动线路优先直连`() = runBlocking {
        val connection = connector().connect(OutputLanguage.CHINESE, RoutePreference.AUTOMATIC)
        assertEquals(Route.DIRECT, connection.route)
        assertEquals("m-1", connection.mintId)
        assertEquals(listOf(Route.DIRECT), routes)
    }

    @Test
    fun `直连到不了 OpenAI 时回落中转，冷却期内不再试直连`() = runBlocking {
        directError = TranslationError.Timeout
        val connector = connector()

        assertEquals(Route.RELAY, connector.connect(OutputLanguage.CHINESE, RoutePreference.AUTOMATIC).route)
        assertEquals(listOf(Route.DIRECT, Route.RELAY), routes)

        // 一分钟后再连：还在冷却期，直接走中转，不再签发直连凭据。
        clock += 60_000
        assertEquals(Route.RELAY, connector.connect(OutputLanguage.CHINESE, RoutePreference.AUTOMATIC).route)
        assertEquals(listOf(Route.DIRECT, Route.RELAY, Route.RELAY), routes)
        assertEquals(1, mintRequests)

        // 冷却期过后重新尝试直连。
        directError = null
        clock += 10 * 60_000
        assertEquals(Route.DIRECT, connector.connect(OutputLanguage.CHINESE, RoutePreference.AUTOMATIC).route)
    }

    @Test
    fun `服务器未开放直连时自动改走中转`() = runBlocking {
        mintStatus = 403
        mintErrorCode = "direct_disabled"
        val connection = connector().connect(OutputLanguage.CHINESE, RoutePreference.AUTOMATIC)
        assertEquals(Route.RELAY, connection.route)
        assertEquals(listOf(Route.RELAY), routes)
    }

    @Test
    fun `服务器未开放直连而用户指定直连时如实报错`() = runBlocking {
        mintStatus = 403
        mintErrorCode = "direct_disabled"
        try {
            connector().connect(OutputLanguage.CHINESE, RoutePreference.DIRECT)
            fail("应当抛出错误")
        } catch (error: ApiError) {
            assertEquals("direct_disabled", error.code)
        }
        assertTrue(routes.isEmpty())
    }

    @Test
    fun `额度用完不换线路重试`() = runBlocking {
        mintStatus = 429
        mintErrorCode = "quota_exceeded"
        try {
            connector().connect(OutputLanguage.CHINESE, RoutePreference.AUTOMATIC)
            fail("应当抛出错误")
        } catch (error: ApiError) {
            assertEquals("quota_exceeded", error.code)
        }
        assertTrue(routes.isEmpty())
    }

    @Test
    fun `指定中转时不签发直连凭据`() = runBlocking {
        val connection = connector().connect(OutputLanguage.ENGLISH, RoutePreference.RELAY)
        assertEquals(Route.RELAY, connection.route)
        assertEquals(null, connection.mintId)
        assertEquals(0, mintRequests)
    }

    @Test
    fun `指定直连时失败就是失败`() = runBlocking {
        directError = TranslationError.Timeout
        try {
            connector().connect(OutputLanguage.CHINESE, RoutePreference.DIRECT)
            fail("应当抛出错误")
        } catch (error: TranslationError) {
            assertEquals(TranslationError.Timeout, error)
        }
        assertEquals(listOf(Route.DIRECT), routes)
    }

    @Test
    fun `指定直连时 OpenAI 拒绝短期令牌，不当成登录失效`() = runBlocking {
        directError = TranslationError.Unauthorized
        try {
            connector().connect(OutputLanguage.CHINESE, RoutePreference.DIRECT)
            fail("应当抛出错误")
        } catch (error: TranslationError) {
            assertEquals(TranslationError.Rejected(401), error)
        }
        assertEquals(listOf(Route.DIRECT), routes)
    }
}

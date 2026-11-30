package com.example.yisheng.core

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList

/** 伪造一个指定剩余有效期的 access token（不验签，只有过期时间有意义）。 */
fun fakeJwt(expiresInSeconds: Long, nowMillis: Long = System.currentTimeMillis()): String {
    val encode = { text: String -> Base64.getUrlEncoder().withoutPadding().encodeToString(text.toByteArray()) }
    val exp = nowMillis / 1000 + expiresInSeconds
    return "${encode("""{"alg":"HS256"}""")}.${encode("""{"sub":"u1","exp":$exp}""")}.sig"
}

private const val USER = """{"id":"u1","email":"a@example.com","displayName":null,"hasPassword":true,"appleLinked":false}"""

class ApiClientTest {
    private lateinit var server: MockWebServer
    private val requests = CopyOnWriteArrayList<RecordedRequest>()

    /** 按路径回应；测试里按需替换。 */
    private var respond: (RecordedRequest) -> MockResponse = { MockResponse().setResponseCode(404) }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                return respond(request)
            }
        }
        server.start()
    }

    @After
    fun tearDown() = server.shutdown()

    private fun client(store: TokenStore) = ApiClient(server.url("/").toString(), store)

    private fun json(body: String, code: Int = 200) =
        MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)

    @Test
    fun `登录后保存令牌并返回用户`() = runBlocking {
        val store = InMemoryTokenStore()
        respond = { json("""{"user":$USER,"accessToken":"a1","refreshToken":"r1"}""") }

        val user = client(store).login("a@example.com", "password-1")

        assertEquals("u1", user.id)
        assertEquals("a@example.com", user.email)
        assertNull(user.displayName)
        assertEquals(AuthTokens("a1", "r1"), store.load())
        assertEquals("/auth/login", requests.single().path)
    }

    @Test
    fun `注册时只有填了邀请码才发送这个字段`() = runBlocking {
        respond = { json("""{"user":$USER,"accessToken":"a1","refreshToken":"r1"}""") }
        val api = client(InMemoryTokenStore())

        api.register("a@example.com", "password-1")
        api.register("a@example.com", "password-1", inviteCode = "open-sesame")

        assertFalse(JSONObject(requests[0].body.readUtf8()).has("inviteCode"))
        assertEquals("open-sesame", JSONObject(requests[1].body.readUtf8()).getString("inviteCode"))
    }

    @Test
    fun `服务器的业务错误带着错误码抛出`() = runBlocking {
        respond = { json("""{"error":{"code":"invite_required","message":"注册需要邀请码"}}""", 403) }
        try {
            client(InMemoryTokenStore()).register("a@example.com", "password-1")
            fail("应当抛出错误")
        } catch (error: ApiError) {
            assertEquals(403, error.status)
            assertEquals("invite_required", error.code)
            assertEquals("注册需要邀请码", error.message)
        }
    }

    @Test
    fun `连不上服务器时报网络错误`() = runBlocking {
        val api = client(InMemoryTokenStore())
        server.shutdown()
        try {
            api.login("a@example.com", "password-1")
            fail("应当抛出错误")
        } catch (error: ApiError) {
            assertTrue(error.isNetwork)
            assertEquals("network", error.code)
        }
    }

    @Test
    fun `令牌快过期时先刷新，多个请求同时发现也只刷新一次`() = runBlocking {
        val store = InMemoryTokenStore(AuthTokens(fakeJwt(expiresInSeconds = 5), "r1"))
        val fresh = fakeJwt(expiresInSeconds = 900)
        respond = { request ->
            when (request.path) {
                "/auth/refresh" -> {
                    Thread.sleep(150) // 让另外几个请求有机会撞上来
                    json("""{"accessToken":"$fresh","refreshToken":"r2"}""")
                }
                "/me" -> json("""{"user":$USER,"usage":{"usedSeconds":60,"limitSeconds":3600}}""")
                else -> MockResponse().setResponseCode(404)
            }
        }
        val api = client(store)

        val accounts = (1..4).map { async { api.account() } }.awaitAll()

        assertEquals(3540, accounts.first().usage.remainingSeconds)
        assertEquals(1, requests.count { it.path == "/auth/refresh" })
        assertEquals(AuthTokens(fresh, "r2"), store.load())
        assertTrue(requests.filter { it.path == "/me" }.all { it.getHeader("Authorization") == "Bearer $fresh" })
    }

    @Test
    fun `服务器不认还没过期的令牌时，刷新后重试一次`() = runBlocking {
        val old = fakeJwt(expiresInSeconds = 900)
        val fresh = fakeJwt(expiresInSeconds = 1800)
        val store = InMemoryTokenStore(AuthTokens(old, "r1"))
        respond = { request ->
            when {
                request.path == "/auth/refresh" -> json("""{"accessToken":"$fresh","refreshToken":"r2"}""")
                request.getHeader("Authorization") == "Bearer $old" ->
                    json("""{"error":{"code":"unauthorized","message":"登录已过期"}}""", 401)
                else -> json("""{"user":$USER,"usage":{"usedSeconds":0,"limitSeconds":3600}}""")
            }
        }

        assertEquals("u1", client(store).account().user.id)
        assertEquals(listOf("/me", "/auth/refresh", "/me"), requests.map { it.path })
    }

    @Test
    fun `刷新令牌也失效时清掉登录状态并通知`() = runBlocking {
        val store = InMemoryTokenStore(AuthTokens(fakeJwt(expiresInSeconds = -10), "r1"))
        respond = { json("""{"error":{"code":"unauthorized","message":"登录已失效"}}""", 401) }
        val api = client(store)
        var notified = 0
        api.onSessionExpired = { notified++ }

        try {
            api.account()
            fail("应当抛出错误")
        } catch (error: ApiError) {
            assertEquals("session_expired", error.code)
        }
        assertNull(store.load())
        assertEquals(1, notified)
    }

    @Test
    fun `没登录时不发请求`() = runBlocking {
        try {
            client(InMemoryTokenStore()).account()
            fail("应当抛出错误")
        } catch (error: ApiError) {
            assertEquals("not_signed_in", error.code)
        }
        assertTrue(requests.isEmpty())
    }

    @Test
    fun `签发直连凭据时原样保留会话配置`() = runBlocking {
        val store = InMemoryTokenStore(AuthTokens(fakeJwt(900), "r1"))
        respond = {
            json(
                """{"mintId":"m-1","clientSecret":"ek_abc","url":"wss://api.openai.com/v1/realtime/translations?model=x",
                   "session":{"model":"x","audio":{"output":{"language":"ja"}}}}"""
            )
        }
        val grant = client(store).mintClientSecret(OutputLanguage.JAPANESE)

        assertEquals("m-1", grant.mintId)
        assertEquals("ek_abc", grant.clientSecret)
        assertEquals("ja", JSONObject(grant.sessionJson).getJSONObject("audio").getJSONObject("output").getString("language"))
        assertEquals("ja", JSONObject(requests.single().body.readUtf8()).getString("language"))
    }

    @Test
    fun `中转地址按服务器协议换成 ws 或 wss`() {
        val store = InMemoryTokenStore()
        assertEquals(
            "ws://10.0.2.2:8787/realtime/relay?lang=zh",
            ApiClient("http://10.0.2.2:8787/", store).relayUrl(OutputLanguage.CHINESE),
        )
        assertEquals(
            "wss://api.example.com/realtime/relay?lang=en",
            ApiClient("https://api.example.com", store).relayUrl(OutputLanguage.ENGLISH),
        )
    }

    @Test
    fun `退出登录即使通知服务器失败也清掉本机令牌`() = runBlocking {
        val store = InMemoryTokenStore(AuthTokens(fakeJwt(900), "r1"))
        respond = { MockResponse().setResponseCode(500) }
        client(store).logout()
        assertNull(store.load())
        assertEquals("/auth/logout", requests.single().path)
    }
}

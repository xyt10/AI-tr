package com.example.yisheng.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * 与自建后端通信：登录、账号、签发传译凭据。
 * 负责在请求前后自动刷新登录令牌，调用方不需要关心令牌过期。
 */
class ApiClient(
    baseUrl: String,
    private val store: TokenStore,
    private val http: OkHttpClient = defaultHttpClient,
    private val now: () -> Long = System::currentTimeMillis,
) {
    @Volatile
    var baseUrl: String = baseUrl.trimEnd('/')
        set(value) {
            field = value.trimEnd('/')
        }

    /** 刷新令牌也失效（被踢下线、账号被删）时回调，App 据此回到登录页。可能在任意线程调用。 */
    @Volatile
    var onSessionExpired: (() -> Unit)? = null

    val hasStoredSession: Boolean get() = store.load() != null

    private val refreshMutex = Mutex()

    // region 登录

    suspend fun register(email: String, password: String, inviteCode: String? = null): User {
        val body = JSONObject().put("email", email).put("password", password)
        // 服务器设置了邀请码时才需要；没填就不发送这个字段。
        inviteCode?.let { body.put("inviteCode", it) }
        return adopt(send("POST", "auth/register", body, authorized = false))
    }

    suspend fun login(email: String, password: String): User {
        val body = JSONObject().put("email", email).put("password", password)
        return adopt(send("POST", "auth/login", body, authorized = false))
    }

    suspend fun requestPasswordReset(email: String) {
        send("POST", "auth/forgot", JSONObject().put("email", email), authorized = false)
    }

    suspend fun resetPassword(email: String, code: String, newPassword: String): User {
        val body = JSONObject().put("email", email).put("code", code).put("password", newPassword)
        return adopt(send("POST", "auth/reset", body, authorized = false))
    }

    /** 退出登录。即使通知服务器失败，本机令牌也会被清除。 */
    suspend fun logout() {
        store.load()?.let { tokens ->
            runCatching {
                send("POST", "auth/logout", JSONObject().put("refreshToken", tokens.refreshToken), authorized = false)
            }
        }
        store.clear()
    }

    private fun adopt(response: String): User {
        val json = parse(response)
        val user = runCatching {
            store.save(AuthTokens(json.getString("accessToken"), json.getString("refreshToken")))
            User.fromJson(json.getJSONObject("user"))
        }.getOrElse { throw ApiError.badResponse() }
        return user
    }

    // endregion

    // region 账号

    suspend fun account(): Account {
        val json = parse(send("GET", "me", null, authorized = true))
        return runCatching {
            val usage = json.getJSONObject("usage")
            Account(
                user = User.fromJson(json.getJSONObject("user")),
                usage = Usage(usage.getInt("usedSeconds"), usage.getInt("limitSeconds")),
            )
        }.getOrElse { throw ApiError.badResponse() }
    }

    suspend fun deleteAccount() {
        send("DELETE", "me", null, authorized = true)
        store.clear()
    }

    // endregion

    // region 传译

    suspend fun mintClientSecret(language: OutputLanguage): ClientSecretGrant {
        val body = JSONObject().put("language", language.code)
        val json = parse(send("POST", "realtime/client-secret", body, authorized = true))
        return runCatching {
            ClientSecretGrant(
                mintId = json.getString("mintId"),
                clientSecret = json.getString("clientSecret"),
                url = json.getString("url"),
                // session 字段要原样转发给 OpenAI。
                sessionJson = json.getJSONObject("session").toString(),
            )
        }.getOrElse { throw ApiError.badResponse() }
    }

    /** 直连会话结束后回报时长，用于每日额度统计。 */
    suspend fun reportUsage(mintId: String, seconds: Double) {
        val body = JSONObject().put("mintId", mintId).put("seconds", seconds)
        send("POST", "realtime/usage", body, authorized = true)
    }

    /** 中转路线的 WebSocket 地址（http→ws，https→wss）。 */
    fun relayUrl(language: OutputLanguage): String {
        val base = baseUrl
        val socketBase = if (base.startsWith("http://")) "ws://" + base.removePrefix("http://")
        else "wss://" + base.removePrefix("https://")
        return "$socketBase/realtime/relay?lang=${language.code}"
    }

    // endregion

    // region 令牌

    /** 返回一个至少还有一分钟有效期的 access token，必要时先刷新。 */
    suspend fun accessToken(): String {
        val tokens = store.load() ?: throw ApiError.notSignedIn()
        val expiry = Jwt.expiryMillis(tokens.accessToken)
        if (expiry != null && expiry - now() > 60_000) return tokens.accessToken
        return refresh(stale = tokens).accessToken
    }

    /**
     * 多个请求同时发现令牌过期时，只发起一次刷新：
     * 排队等到锁之后先看令牌是不是已经被前一个人换过了。
     */
    private suspend fun refresh(stale: AuthTokens): AuthTokens = refreshMutex.withLock {
        val current = store.load() ?: throw ApiError.notSignedIn()
        if (current.refreshToken != stale.refreshToken) return@withLock current

        try {
            val body = JSONObject().put("refreshToken", current.refreshToken)
            val json = parse(send("POST", "auth/refresh", body, authorized = false))
            val tokens = runCatching {
                AuthTokens(json.getString("accessToken"), json.getString("refreshToken"))
            }.getOrElse { throw ApiError.badResponse() }
            store.save(tokens)
            tokens
        } catch (error: ApiError) {
            if (error.status != 401) throw error
            store.clear()
            onSessionExpired?.invoke()
            throw ApiError.sessionExpired()
        }
    }

    // endregion

    // region 请求

    private fun parse(text: String): JSONObject =
        runCatching { JSONObject(text) }.getOrElse { throw ApiError.badResponse() }

    private suspend fun send(method: String, path: String, body: JSONObject?, authorized: Boolean): String {
        fun build(token: String?): Request {
            val builder = Request.Builder().url("$baseUrl/$path")
            val payload = body?.toString()?.toRequestBody(JSON)
            // DELETE 等方法没有请求体时，OkHttp 要求显式传 null。
            builder.method(method, payload ?: if (method == "POST") "".toRequestBody(null) else null)
            token?.let { builder.header("Authorization", "Bearer $it") }
            return builder.build()
        }

        if (!authorized) return perform(build(null))

        val used = store.load() ?: throw ApiError.notSignedIn()
        // 取令牌放在 try 外面：这一步自己失败（刷新令牌也失效）时不该再走下面的“刷新后重试”。
        val token = accessToken()
        return try {
            perform(build(token))
        } catch (error: ApiError) {
            if (error.status != 401) throw error
            // access token 在服务器看来已失效（例如时钟偏差）：强制刷新后重试一次。
            perform(build(refresh(stale = store.load() ?: used).accessToken))
        }
    }

    private suspend fun perform(request: Request): String = withContext(Dispatchers.IO) {
        val (status, text) = try {
            http.newCall(request).execute().use { it.code to (it.body?.string() ?: "") }
        } catch (error: IOException) {
            throw ApiError.network(error.message ?: "network error")
        }
        if (status in 200..299) return@withContext text

        val failure = runCatching { JSONObject(text).getJSONObject("error") }.getOrNull()
        val code = failure?.opt("code") as? String
        val message = failure?.opt("message") as? String
        if (code != null && message != null) throw ApiError(status, code, message)
        throw ApiError(status, "http_$status", "请求失败（$status）")
    }

    // endregion

    companion object {
        private val JSON = "application/json; charset=utf-8".toMediaType()

        val defaultHttpClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .writeTimeout(15, TimeUnit.SECONDS)
                // WebSocket 用心跳探测断线：手机切换网络时系统不一定会主动通知。
                .pingInterval(15, TimeUnit.SECONDS)
                .build()
        }
    }
}

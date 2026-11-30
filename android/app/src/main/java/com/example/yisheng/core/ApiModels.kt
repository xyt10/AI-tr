package com.example.yisheng.core

import org.json.JSONObject
import java.util.Base64

data class AuthTokens(val accessToken: String, val refreshToken: String)

data class User(
    val id: String,
    val email: String?,
    val displayName: String?,
    val hasPassword: Boolean,
    val appleLinked: Boolean,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("email", email ?: JSONObject.NULL)
        .put("displayName", displayName ?: JSONObject.NULL)
        .put("hasPassword", hasPassword)
        .put("appleLinked", appleLinked)

    companion object {
        fun fromJson(json: JSONObject): User = User(
            id = json.getString("id"),
            email = json.opt("email") as? String,
            displayName = json.opt("displayName") as? String,
            hasPassword = json.optBoolean("hasPassword"),
            appleLinked = json.optBoolean("appleLinked"),
        )
    }
}

data class Usage(val usedSeconds: Int, val limitSeconds: Int) {
    val remainingSeconds: Int get() = maxOf(0, limitSeconds - usedSeconds)
}

data class Account(val user: User, val usage: Usage)

/** 直连路线的一次性凭据。 */
data class ClientSecretGrant(
    val mintId: String,
    val clientSecret: String,
    val url: String,
    /** 连接后要作为 `session.update` 发出的会话配置（JSON 对象文本）。 */
    val sessionJson: String,
)

/** 服务器返回的业务错误，或到不了服务器的网络错误。 */
class ApiError(
    /** HTTP 状态码；网络层失败时为 0。 */
    val status: Int,
    val code: String,
    /** 服务器给出的中文说明。 */
    override val message: String,
) : Exception(message) {
    val isNetwork: Boolean get() = status == 0

    companion object {
        fun notSignedIn() = ApiError(401, "not_signed_in", "请先登录")
        fun sessionExpired() = ApiError(401, "session_expired", "登录已过期，请重新登录")
        fun network(detail: String) = ApiError(0, "network", detail)
        fun badResponse() = ApiError(502, "bad_response", "服务器返回了无法识别的数据")
    }
}

/** 登录令牌的持久化。实现必须线程安全。 */
interface TokenStore {
    fun load(): AuthTokens?
    fun save(tokens: AuthTokens)
    fun clear()
}

/** 只存在内存里，用于测试。 */
class InMemoryTokenStore(@Volatile private var tokens: AuthTokens? = null) : TokenStore {
    override fun load(): AuthTokens? = tokens
    override fun save(tokens: AuthTokens) {
        this.tokens = tokens
    }
    override fun clear() {
        tokens = null
    }
}

internal object Jwt {
    /** 不验签，只读出过期时间（毫秒时间戳），用来判断要不要提前刷新。 */
    fun expiryMillis(token: String): Long? {
        val parts = token.split(".")
        if (parts.size != 3) return null
        return runCatching {
            val payload = String(Base64.getUrlDecoder().decode(parts[1]), Charsets.UTF_8)
            val exp = JSONObject(payload).optDouble("exp")
            if (exp.isNaN()) null else (exp * 1000).toLong()
        }.getOrNull()
    }
}

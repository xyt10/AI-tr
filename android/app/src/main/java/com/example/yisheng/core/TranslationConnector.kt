package com.example.yisheng.core

/** 一条已经就绪的翻译连接。 */
class TranslationConnection(
    val session: TranslationSession,
    val route: Route,
    /** 仅直连：会话结束后用它向服务器回报时长。 */
    val mintId: String?,
)

/** 按线路偏好建立翻译连接：取凭据、连接、必要时从直连回落到中转。 */
class TranslationConnector(
    private val api: ApiClient,
    private val openTimeoutMillis: Long = 6_000,
    private val now: () -> Long = System::currentTimeMillis,
    private val makeSession: (TranslationEndpoint) -> TranslationSession = { WebSocketTranslationSession(it) },
) {
    /** “自动”模式下直连失败的时刻。之后一段时间内不再重试直连，避免每次开始都白等一次超时。 */
    @Volatile
    private var directFailedAt: Long? = null

    suspend fun connect(language: OutputLanguage, preference: RoutePreference): TranslationConnection =
        when (preference) {
            RoutePreference.DIRECT -> connectDirect(language)
            RoutePreference.RELAY -> connectRelay(language)
            RoutePreference.AUTOMATIC -> {
                val failedAt = directFailedAt
                if (failedAt != null && now() - failedAt < DIRECT_COOLDOWN_MILLIS) {
                    connectRelay(language)
                } else {
                    try {
                        connectDirect(language).also { directFailedAt = null }
                    } catch (error: Exception) {
                        if (!shouldFallBack(error)) throw error
                        directFailedAt = now()
                        connectRelay(language)
                    }
                }
            }
        }

    /** 网络环境变化（例如切换了 Wi-Fi）后调用，让“自动”重新尝试直连。 */
    fun resetRouteMemory() {
        directFailedAt = null
    }

    private suspend fun connectDirect(language: OutputLanguage): TranslationConnection {
        val grant = api.mintClientSecret(language)
        val session = makeSession(
            TranslationEndpoint(grant.url, grant.clientSecret, Route.DIRECT, grant.sessionJson)
        )
        try {
            session.open(openTimeoutMillis)
        } catch (_: TranslationError.Unauthorized) {
            // 直连时的 401 来自 OpenAI（短期令牌不被接受），不是用户的登录失效：
            // 不能让上层当成“请重新登录”，按一次普通的握手被拒处理（可以重试、可以回落中转）。
            throw TranslationError.Rejected(401)
        }
        return TranslationConnection(session, Route.DIRECT, grant.mintId)
    }

    private suspend fun connectRelay(language: OutputLanguage): TranslationConnection {
        val session = makeSession(
            TranslationEndpoint(api.relayUrl(language), api.accessToken(), Route.RELAY, sessionJson = null)
        )
        session.open(openTimeoutMillis)
        return TranslationConnection(session, Route.RELAY, mintId = null)
    }

    companion object {
        private const val DIRECT_COOLDOWN_MILLIS = 10 * 60 * 1000L

        /**
         * 只有“到不了 OpenAI”这一类失败才值得换中转再试；
         * 没登录、额度用完这类问题换线路也解决不了。
         */
        fun shouldFallBack(error: Throwable): Boolean = when (error) {
            is TranslationError.Timeout, is TranslationError.Unreachable, is TranslationError.Rejected -> true
            // connectDirect 已把 OpenAI 的 401 换成 Rejected；这里留着兜底。
            is TranslationError.Unauthorized -> true
            is TranslationError -> false
            // 502：服务器自己也连不上 OpenAI。direct_disabled：服务器没有开放直连。
            is ApiError -> error.status == 502 || error.code == "direct_disabled"
            else -> false
        }
    }
}

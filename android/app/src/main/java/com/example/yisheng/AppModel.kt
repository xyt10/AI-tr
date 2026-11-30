package com.example.yisheng

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.yisheng.core.ApiClient
import com.example.yisheng.core.ApiError
import com.example.yisheng.core.TranslationConnector
import com.example.yisheng.core.Usage
import com.example.yisheng.core.User
import com.example.yisheng.data.HistoryStore
import com.example.yisheng.data.KeystoreTokenStore
import com.example.yisheng.data.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File

/** 整个 App 的状态：登录状态、偏好、历史、网络客户端。只在主线程上使用。 */
class AppModel(context: Context) {
    sealed interface Phase {
        data object Launching : Phase
        data object SignedOut : Phase
        data class SignedIn(val user: User) : Phase
    }

    var phase: Phase by mutableStateOf(Phase.Launching)
        private set
    var usage: Usage? by mutableStateOf(null)
        private set

    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    val settings = SettingsStore(prefs)
    val history = HistoryStore(File(context.filesDir, "History"))
    val api = ApiClient(settings.serverUrl, KeystoreTokenStore(context))
    val connector = TranslationConnector(api)

    /** 跟随 App 进程的协程作用域。 */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val user: User? get() = (phase as? Phase.SignedIn)?.user

    init {
        api.onSessionExpired = { scope.launch { leave() } }
        scope.launch { bootstrap() }
    }

    private suspend fun bootstrap() {
        if (!api.hasStoredSession) {
            phase = Phase.SignedOut
            return
        }
        // 先用上次缓存的用户信息进入主页，再在后台核对：没网时也能打开 App 看历史记录。
        val cached = cachedUser
        cached?.let(::enter)
        try {
            val account = api.account()
            enter(account.user)
            usage = account.usage
        } catch (error: ApiError) {
            if (error.status == 401) leave() else if (cached == null) phase = Phase.SignedOut
        }
    }

    suspend fun signIn(email: String, password: String) {
        enter(api.login(email, password))
        refreshUsage()
    }

    suspend fun register(email: String, password: String, inviteCode: String?) {
        enter(api.register(email, password, inviteCode))
        refreshUsage()
    }

    suspend fun requestPasswordReset(email: String) = api.requestPasswordReset(email)

    suspend fun resetPassword(email: String, code: String, newPassword: String) {
        enter(api.resetPassword(email, code, newPassword))
        refreshUsage()
    }

    suspend fun signOut() {
        api.logout()
        leave()
    }

    suspend fun deleteAccount() {
        api.deleteAccount()
        history.eraseAll()
        leave()
    }

    suspend fun refreshUsage() {
        runCatching { api.account() }.onSuccess { usage = it.usage }
    }

    /** 仅调试版：改后端地址。会先退出当前账号。 */
    suspend fun changeServer(address: String) {
        if (user != null) signOut()
        settings.serverAddress = address
        api.baseUrl = settings.serverUrl
        connector.resetRouteMemory()
    }

    private fun enter(user: User) {
        if (this.user?.id != user.id) history.open(user.id)
        cachedUser = user
        phase = Phase.SignedIn(user)
    }

    private fun leave() {
        cachedUser = null
        usage = null
        history.close()
        phase = Phase.SignedOut
    }

    private var cachedUser: User?
        get() = prefs.getString(CACHED_USER, null)?.let { runCatching { User.fromJson(JSONObject(it)) }.getOrNull() }
        set(value) {
            prefs.edit().apply {
                if (value == null) remove(CACHED_USER) else putString(CACHED_USER, value.toJson().toString())
            }.apply()
        }

    private companion object {
        const val CACHED_USER = "cachedUser"
    }
}

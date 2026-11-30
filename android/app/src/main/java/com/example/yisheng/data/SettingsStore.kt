package com.example.yisheng.data

import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.yisheng.AppConfig
import com.example.yisheng.core.OutputLanguage
import com.example.yisheng.core.RoutePreference
import java.util.Locale

enum class SessionMode(val key: String) {
    /** 单向收听：听别人讲，译成我的语言。 */
    LISTEN("listen"),

    /** 双向对话：两个人面对面，各说各的语言。 */
    CONVERSATION("conversation"),
}

/** 用户偏好，存在 SharedPreferences 里。只在主线程上读写。 */
class SettingsStore(private val prefs: SharedPreferences) {
    private var modeState by mutableStateOf(
        SessionMode.entries.firstOrNull { it.key == prefs.getString(MODE, null) } ?: SessionMode.LISTEN
    )
    var mode: SessionMode
        get() = modeState
        set(value) {
            modeState = value
            put(MODE, value.key)
        }

    private var routeState by mutableStateOf(
        RoutePreference.fromKey(prefs.getString(ROUTE, null)) ?: RoutePreference.AUTOMATIC
    )
    var routePreference: RoutePreference
        get() = routeState
        set(value) {
            routeState = value
            put(ROUTE, value.key)
        }

    // 默认把内容译成手机的系统语言；系统语言不在支持列表里时用英语。
    private val preferred = OutputLanguage.fromCode(Locale.getDefault().language) ?: OutputLanguage.ENGLISH
    private val counterpart = if (preferred == OutputLanguage.ENGLISH) OutputLanguage.CHINESE else OutputLanguage.ENGLISH

    private var listenState by mutableStateOf(language(LISTEN_LANGUAGE, preferred))

    /** 收听模式：译成哪种语言。 */
    var listenLanguage: OutputLanguage
        get() = listenState
        set(value) {
            listenState = value
            put(LISTEN_LANGUAGE, value.code)
        }

    private var myState by mutableStateOf(language(MY_LANGUAGE, preferred))

    /** 对话模式：我说的语言。 */
    var myLanguage: OutputLanguage
        get() = myState
        set(value) {
            myState = value
            put(MY_LANGUAGE, value.code)
        }

    private var theirState by mutableStateOf(language(THEIR_LANGUAGE, counterpart))

    /** 对话模式：对方说的语言。 */
    var theirLanguage: OutputLanguage
        get() = theirState
        set(value) {
            theirState = value
            put(THEIR_LANGUAGE, value.code)
        }

    private var playVoiceState by mutableStateOf(prefs.getBoolean(PLAY_VOICE, true))

    /** 是否播放译音；关闭时只显示字幕。 */
    var playVoice: Boolean
        get() = playVoiceState
        set(value) {
            playVoiceState = value
            prefs.edit().putBoolean(PLAY_VOICE, value).apply()
        }

    private var serverAddressState by mutableStateOf(prefs.getString(SERVER_ADDRESS, "") ?: "")

    /** 调试版里手动填写的服务器地址；留空表示用编译时配置的地址。正式版不读取它。 */
    var serverAddress: String
        get() = serverAddressState
        set(value) {
            serverAddressState = value
            put(SERVER_ADDRESS, value)
        }

    private var inputKeyState by mutableStateOf(prefs.getString(INPUT_DEVICE, "") ?: "")

    /** 用户选用的输入设备；留空表示用手机自带的麦克风。 */
    var preferredInputKey: String
        get() = inputKeyState
        set(value) {
            inputKeyState = value
            put(INPUT_DEVICE, value)
        }

    private var outputKeyState by mutableStateOf(prefs.getString(OUTPUT_DEVICE, "") ?: "")

    /** 用户选用的输出设备；留空表示自动（接了耳机用耳机，否则用扬声器）。 */
    var preferredOutputKey: String
        get() = outputKeyState
        set(value) {
            outputKeyState = value
            put(OUTPUT_DEVICE, value)
        }

    val serverUrl: String
        get() {
            if (!AppConfig.allowsCustomServer) return AppConfig.defaultServerUrl
            return parseServerAddress(serverAddress) ?: AppConfig.defaultServerUrl
        }

    fun swapConversationLanguages() {
        val mine = myLanguage
        myLanguage = theirLanguage
        theirLanguage = mine
    }

    private fun language(key: String, fallback: OutputLanguage): OutputLanguage =
        OutputLanguage.fromCode(prefs.getString(key, null)) ?: fallback

    private fun put(key: String, value: String) = prefs.edit().putString(key, value).apply()

    companion object {
        private const val MODE = "mode"
        private const val ROUTE = "routePreference"
        private const val LISTEN_LANGUAGE = "listenLanguage"
        private const val MY_LANGUAGE = "myLanguage"
        private const val THEIR_LANGUAGE = "theirLanguage"
        private const val PLAY_VOICE = "playVoice"
        private const val SERVER_ADDRESS = "serverAddress"
        private const val INPUT_DEVICE = "preferredInput"
        private const val OUTPUT_DEVICE = "preferredOutput"

        /** 只接受带主机名的 http(s) 地址；返回去掉首尾空白和末尾斜杠的地址。 */
        fun parseServerAddress(text: String): String? {
            val trimmed = text.trim().trimEnd('/')
            val match = Regex("^(https?)://([^/\\s:?#]+)(:\\d{1,5})?(/\\S*)?$", RegexOption.IGNORE_CASE)
                .matchEntire(trimmed) ?: return null
            return if (match.groupValues[2].isNotEmpty()) trimmed else null
        }
    }
}

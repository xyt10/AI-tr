package com.example.yisheng.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.example.yisheng.AppModel
import com.example.yisheng.data.SessionMode
import com.example.yisheng.ui.components.BrandMark
import com.example.yisheng.ui.screens.AuthScreen
import com.example.yisheng.ui.screens.ConversationScreen
import com.example.yisheng.ui.screens.HistoryScreen
import com.example.yisheng.ui.screens.HomeScreen
import com.example.yisheng.ui.screens.ListenScreen
import com.example.yisheng.ui.screens.SettingsScreen
import com.example.yisheng.ui.theme.YishengTheme
import com.example.yisheng.ui.theme.colors
import kotlinx.coroutines.launch

private enum class Screen { HOME, LISTEN, CONVERSATION, HISTORY, SETTINGS }

/**
 * App 被系统回收后再打开时恢复到哪个页面。传译页不恢复，回到主页：
 * 否则用户只是点开 App，麦克风和计费就自己开始了。
 */
private val ScreenSaver = Saver<Screen, String>(
    save = { (if (it == Screen.LISTEN || it == Screen.CONVERSATION) Screen.HOME else it).name },
    restore = { name -> Screen.entries.firstOrNull { it.name == name } ?: Screen.HOME },
)

@Composable
fun AppRoot(app: AppModel) {
    YishengTheme {
        when (val phase = app.phase) {
            AppModel.Phase.Launching -> Box(
                Modifier.fillMaxSize().background(colors.canvas), contentAlignment = Alignment.Center,
            ) { BrandMark() }
            AppModel.Phase.SignedOut -> AuthScreen(app)
            // 换了账号就从主页重新开始，不保留上一个账号停留的页面。
            is AppModel.Phase.SignedIn -> key(phase.user.id) { SignedIn(app) }
        }
    }
}

@Composable
private fun SignedIn(app: AppModel) {
    var screen by rememberSaveable(stateSaver = ScreenSaver) { mutableStateOf(Screen.HOME) }
    val scope = rememberCoroutineScope()

    fun backHome() {
        screen = Screen.HOME
        // 传译结束后刷新一下今日用量。
        scope.launch { app.refreshUsage() }
    }

    when (screen) {
        Screen.HOME -> HomeScreen(
            app,
            onStart = { mode -> screen = if (mode == SessionMode.LISTEN) Screen.LISTEN else Screen.CONVERSATION },
            onHistory = { screen = Screen.HISTORY },
            onSettings = { screen = Screen.SETTINGS },
        )
        Screen.LISTEN -> ListenScreen(app, onClose = ::backHome)
        Screen.CONVERSATION -> ConversationScreen(app, onClose = ::backHome)
        Screen.HISTORY -> HistoryScreen(app, onBack = { screen = Screen.HOME })
        Screen.SETTINGS -> SettingsScreen(app, onBack = { screen = Screen.HOME })
    }
}

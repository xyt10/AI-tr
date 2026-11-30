package com.example.yisheng.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.yisheng.AppModel
import com.example.yisheng.R
import com.example.yisheng.session.ListenModel
import com.example.yisheng.session.TranslationChannel
import com.example.yisheng.ui.components.AudioDeviceSheet
import com.example.yisheng.ui.components.CircleIconButton
import com.example.yisheng.ui.components.ErrorBanner
import com.example.yisheng.ui.components.StatusPill
import com.example.yisheng.ui.components.Type
import com.example.yisheng.ui.components.VoiceOrb
import com.example.yisheng.ui.components.clockText
import com.example.yisheng.ui.theme.Spacing
import com.example.yisheng.ui.theme.colors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 收听模式：全屏实时字幕。译文大字居上，原文小字在下。 */
@Composable
fun ListenScreen(app: AppModel, onClose: () -> Unit) {
    val context = LocalContext.current
    val model = remember { ListenModel(app, context) }
    var choosingDevices by remember { mutableStateOf(false) }

    RequestMicrophone(model::start)
    KeepScreenOn()
    DisposableEffect(Unit) { onDispose { model.dispose() } }

    // 用 App 级的作用域收尾：页面关掉后保存历史这一步也要做完。
    fun end() {
        app.scope.launch {
            model.end()
            onClose()
        }
    }
    BackHandler { end() }

    val phase = model.phase
    Column(Modifier.fillMaxSize().background(colors.canvas).systemBarsPadding()) {
        if (phase == ListenModel.Phase.MicrophoneDenied) {
            MicrophoneDenied(onBack = onClose)
            return@Column
        }

        TopBar(model, onDevices = { choosingDevices = true })
        Captions(model, Modifier.weight(1f))
        SourceTicker(model)
        Controls(model, onEnd = ::end)
    }

    if (choosingDevices) AudioDeviceSheet(model.audio) { choosingDevices = false }
}

@Composable
private fun TopBar(model: ListenModel, onDevices: () -> Unit) {
    val phase = model.phase
    // 还没开始、或因麦克风等本地原因失败时，没有连接状态可言。
    val showsStatus = when (phase) {
        ListenModel.Phase.Preparing -> false
        is ListenModel.Phase.Failed -> model.status != TranslationChannel.Status.Idle
        else -> true
    }
    val elapsed by produceState(0.0, model) {
        while (true) {
            value = model.elapsedSeconds()
            delay(250)
        }
    }

    Box(Modifier.fillMaxWidth().padding(horizontal = Spacing.page, vertical = 12.dp)) {
        StatusPill(
            status = if (phase == ListenModel.Phase.Paused) null else model.status,
            modifier = Modifier.align(Alignment.CenterStart).alpha(if (showsStatus) 1f else 0f),
        )
        Text(
            clockText(elapsed), style = Type.footnoteMedium, color = colors.textSecondary,
            modifier = Modifier.align(Alignment.Center),
        )
        Row(Modifier.align(Alignment.CenterEnd), verticalAlignment = Alignment.CenterVertically) {
            CircleIconButton(
                icon = Icons.Rounded.Headphones,
                label = stringResource(R.string.audio_devices),
                onClick = onDevices,
                size = 36.dp,
                tint = colors.textSecondary,
                enabled = phase != ListenModel.Phase.Ending,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                model.language.nativeName, style = Type.footnoteMedium, color = colors.textSecondary,
                modifier = Modifier
                    .background(colors.surface, CircleShape)
                    .border(1.dp, colors.hairline, CircleShape)
                    .padding(horizontal = 12.dp, vertical = 7.dp),
            )
        }
    }
}

@Composable
private fun Captions(model: ListenModel, modifier: Modifier = Modifier) {
    val lines = model.translated
    val scroll = rememberScrollState()
    // 内容变长后（可滚动的距离变了）滚到底，最新的一行始终可见。
    // 以排版后的高度为准，而不是文字本身：文字刚变的那一刻新高度还没算出来。
    LaunchedEffect(scroll.maxValue) {
        scroll.scrollTo(scroll.maxValue)
    }

    // 内容少的时候贴着底部显示，和下方的原文、按钮挨在一起。
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.BottomStart) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(scroll)
                .padding(horizontal = Spacing.page, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            if (lines.isEmpty()) {
                EmptyHint(model)
            } else {
                lines.forEachIndexed { index, line ->
                    val latest = index == lines.lastIndex
                    // 最新一行最醒目，较早的内容逐渐淡出视线。
                    Text(
                        line.text, style = Type.live,
                        color = if (latest) colors.textPrimary else colors.textSecondary,
                        modifier = Modifier.alpha(if (latest) 1f else 0.6f),
                    )
                }
            }
        }
    }
}

@Composable
private fun EmptyHint(model: ListenModel) {
    val phase = model.phase
    if (phase is ListenModel.Phase.Failed) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.WarningAmber, contentDescription = null, tint = colors.textSecondary)
            Spacer(Modifier.width(10.dp))
            Text(phase.message.resolve(), style = Type.title, color = colors.textSecondary)
        }
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                stringResource(
                    if (model.status == TranslationChannel.Status.Connecting) R.string.connecting else R.string.listening
                ),
                style = Type.live, color = colors.textSecondary,
            )
            Text(stringResource(R.string.listen_hint), style = Type.subheadline, color = colors.textTertiary)
        }
    }
}

/** 原文：只显示最近的一句，供对照。 */
@Composable
private fun SourceTicker(model: ListenModel) {
    Box(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 40.dp)
            .padding(horizontal = Spacing.page)
            // 留出光球光晕扩散的位置。
            .padding(bottom = 22.dp),
        contentAlignment = Alignment.BottomStart,
    ) {
        Text(
            model.source.lastOrNull()?.text.orEmpty(),
            style = Type.footnote, color = colors.textSecondary,
            maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun Controls(model: ListenModel, onEnd: () -> Unit) {
    val phase = model.phase
    Column(Modifier.fillMaxWidth().padding(bottom = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        if (phase is ListenModel.Phase.Failed && model.translated.isNotEmpty()) {
            ErrorBanner(phase.message.resolve(), Modifier.padding(horizontal = Spacing.page).padding(bottom = 10.dp))
        }
        if (phase == ListenModel.Phase.Ending) {
            Text(
                stringResource(R.string.finishing), style = Type.footnoteMedium, color = colors.textSecondary,
                modifier = Modifier.padding(bottom = 6.dp),
            )
        }

        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            SideControl(
                caption = stringResource(if (model.playVoice) R.string.play_voice else R.string.captions_only),
                modifier = Modifier.weight(1f),
            ) {
                CircleIconButton(
                    icon = if (model.playVoice) Icons.Rounded.VolumeUp else Icons.Rounded.VolumeOff,
                    label = stringResource(if (model.playVoice) R.string.mute_voice else R.string.play_voice),
                    onClick = model::togglePlayVoice,
                )
            }

            val centerLabel = stringResource(
                when (phase) {
                    ListenModel.Phase.Running -> R.string.pause
                    is ListenModel.Phase.Failed -> R.string.retry
                    else -> R.string.resume
                }
            )
            val canToggle = phase != ListenModel.Phase.Ending && phase != ListenModel.Phase.Preparing
            Box(
                Modifier
                    .size(128.dp)
                    .clickable(enabled = canToggle, role = Role.Button, indication = null, interactionSource = null) {
                        model.togglePause()
                    }
                    .semantics { contentDescription = centerLabel },
                contentAlignment = Alignment.Center,
            ) {
                VoiceOrb(level = model.level, active = model.isLive, size = 128.dp)
                Icon(
                    imageVector = when (phase) {
                        ListenModel.Phase.Running -> Icons.Rounded.Pause
                        is ListenModel.Phase.Failed -> Icons.Rounded.Refresh
                        else -> Icons.Rounded.PlayArrow
                    },
                    contentDescription = null, tint = Color.White, modifier = Modifier.size(34.dp),
                )
            }

            SideControl(caption = stringResource(R.string.end), modifier = Modifier.weight(1f)) {
                CircleIconButton(
                    icon = Icons.Rounded.Close,
                    label = stringResource(R.string.end),
                    onClick = onEnd,
                    enabled = phase != ListenModel.Phase.Ending,
                )
            }
        }
    }
}

/** 两侧的小按钮，下面带一行说明。 */
@Composable
private fun SideControl(caption: String, modifier: Modifier = Modifier, button: @Composable () -> Unit) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        button()
        Spacer(Modifier.height(8.dp))
        Text(caption, style = Type.caption, color = colors.textSecondary)
    }
}

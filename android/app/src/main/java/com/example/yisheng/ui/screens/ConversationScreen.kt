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
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.yisheng.AppModel
import com.example.yisheng.R
import com.example.yisheng.session.ConversationModel
import com.example.yisheng.ui.components.AudioDeviceSheet
import com.example.yisheng.ui.components.CircleIconButton
import com.example.yisheng.ui.components.Type
import com.example.yisheng.ui.components.VoiceOrb
import com.example.yisheng.ui.theme.Spacing
import com.example.yisheng.ui.theme.colors
import kotlinx.coroutines.launch

/** 对话模式：手机平放在两人之间，上半屏倒过来给对面的人看。 */
@Composable
fun ConversationScreen(app: AppModel, onClose: () -> Unit) {
    val context = LocalContext.current
    val model = remember { ConversationModel(app, context) }
    var choosingDevices by remember { mutableStateOf(false) }

    RequestMicrophone(model::start)
    KeepScreenOn()
    DisposableEffect(Unit) { onDispose { model.dispose() } }

    // 开麦时轻振一下：排队开麦是自动开始的，说话人要靠它知道可以说了（提示音会被录进去，不用）。
    val haptics = LocalHapticFeedback.current
    LaunchedEffect(model.activeSide) {
        if (model.activeSide != null) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
    }

    fun end() {
        app.scope.launch {
            model.end()
            onClose()
        }
    }
    BackHandler { end() }

    Column(Modifier.fillMaxSize().background(colors.canvas).systemBarsPadding()) {
        if (model.phase == ConversationModel.Phase.MICROPHONE_DENIED) {
            MicrophoneDenied(onBack = onClose)
            return@Column
        }
        Pane(model, ConversationModel.Side.THEM, Modifier.weight(1f).rotate(180f))
        CenterBar(model, onEnd = ::end, onDevices = { choosingDevices = true })
        Pane(model, ConversationModel.Side.ME, Modifier.weight(1f))
    }

    if (choosingDevices) AudioDeviceSheet(model.audio) { choosingDevices = false }
}

/** 两个半屏之间的分隔条：结束按钮、设备、语言对、状态。 */
@Composable
private fun CenterBar(model: ConversationModel, onEnd: () -> Unit, onDevices: () -> Unit) {
    val ending = model.phase == ConversationModel.Phase.ENDING
    HorizontalDivider(color = colors.hairline)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = Spacing.page, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier
                .alpha(if (ending) 0.4f else 1f)
                .clip(CircleShape)
                .background(colors.surface)
                .border(1.dp, colors.hairline, CircleShape)
                .clickable(enabled = !ending, role = Role.Button, onClick = onEnd)
                .heightIn(min = 36.dp)
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.Close, contentDescription = null, tint = colors.textPrimary, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.end), style = Type.footnoteMedium, color = colors.textPrimary)
        }
        Spacer(Modifier.width(12.dp))
        CircleIconButton(
            icon = Icons.Rounded.Headphones,
            label = stringResource(R.string.audio_devices),
            onClick = onDevices,
            size = 36.dp,
            tint = colors.textSecondary,
            enabled = !ending,
        )
        Spacer(Modifier.weight(1f))

        val error = model.errorMessage
        when {
            ending -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = colors.textSecondary)
            error != null -> Text(
                error.resolve(), style = Type.caption, color = colors.danger,
                textAlign = TextAlign.End, maxLines = 2, modifier = Modifier.padding(start = 12.dp),
            )
            else -> Row(verticalAlignment = Alignment.CenterVertically) {
                Text(model.theirLanguage.nativeName, style = Type.footnoteMedium, color = colors.textSecondary)
                Icon(
                    Icons.Rounded.SwapVert, contentDescription = null, tint = colors.textSecondary,
                    modifier = Modifier.padding(horizontal = 6.dp).size(16.dp),
                )
                Text(model.myLanguage.nativeName, style = Type.footnoteMedium, color = colors.textSecondary)
            }
        }
    }
    HorizontalDivider(color = colors.hairline)
}

/** 一方的半屏：对方说的话（已译成这一方的语言）大字显示，自己说的原话小字显示。 */
@Composable
private fun Pane(model: ConversationModel, side: ConversationModel.Side, modifier: Modifier = Modifier) {
    val language = model.language(side)
    val active = model.activeSide == side
    val turns = model.turns
    // 这一方最近听到的一句，用来突出显示。
    val lastHeardId = turns.lastOrNull { it.speaker != side && it.translation.isNotEmpty() }?.id

    val scroll = rememberScrollState()
    // 内容变长后滚到底；以排版后的高度为准（见收听页的同一处说明）。
    LaunchedEffect(scroll.maxValue) {
        scroll.scrollTo(scroll.maxValue)
    }

    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.BottomStart) {
            Column(
                Modifier.fillMaxWidth().verticalScroll(scroll).padding(horizontal = Spacing.page, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                turns.forEach { turn ->
                    if (turn.speaker == side) {
                        // 自己说的话：识别出的原文，次要样式，靠右。
                        if (turn.source.isNotEmpty()) {
                            Text(
                                turn.source, style = Type.subheadline, color = colors.textSecondary,
                                textAlign = TextAlign.End, modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    } else if (turn.translation.isNotEmpty()) {
                        // 对方说的话：译文，大字。
                        Text(
                            turn.translation,
                            style = Type.title.copy(fontSize = 22.sp, lineHeight = 30.sp, fontWeight = FontWeight.SemiBold),
                            color = colors.textPrimary,
                            modifier = Modifier.fillMaxWidth().alpha(if (turn.id == lastHeardId) 1f else 0.55f),
                        )
                    }
                }
            }
        }

        // 提示语用这一方自己的语言显示，对面的人不需要懂 App 的界面语言。
        val waiting = model.pendingSide == side
        val prompt = when {
            active -> language.listening
            waiting -> language.waitingForVoice
            else -> language.tapToSpeak
        }
        Box(
            Modifier
                .padding(top = 6.dp)
                .size(112.dp)
                .clickable(
                    enabled = model.phase == ConversationModel.Phase.READY,
                    role = Role.Button, indication = null, interactionSource = null,
                ) { model.toggle(side) }
                .semantics { contentDescription = prompt },
            contentAlignment = Alignment.Center,
        ) {
            if (active) {
                VoiceOrb(level = model.level, active = true, size = 112.dp)
            } else {
                Box(Modifier.size(74.dp).background(colors.surface, CircleShape).border(1.dp, colors.hairline, CircleShape))
                if (waiting) {
                    // 排队中：转圈表示译音播完就会自动开麦。
                    CircularProgressIndicator(Modifier.size(86.dp), strokeWidth = 3.dp, color = colors.brand)
                }
            }
            Icon(
                if (active) Icons.Rounded.Stop else Icons.Rounded.Mic,
                contentDescription = null,
                tint = if (active) Color.White else colors.brand,
                modifier = Modifier.size(30.dp),
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(
            prompt,
            style = Type.footnoteMedium,
            color = colors.textSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = Spacing.page),
        )
        Spacer(Modifier.height(14.dp))
    }
}

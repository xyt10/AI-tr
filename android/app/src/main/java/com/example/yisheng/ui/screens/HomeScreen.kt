package com.example.yisheng.ui.screens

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Hearing
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.example.yisheng.AppModel
import com.example.yisheng.R
import com.example.yisheng.data.SessionMode
import com.example.yisheng.ui.components.LanguageChip
import com.example.yisheng.ui.components.PrimaryButton
import com.example.yisheng.ui.components.Type
import com.example.yisheng.ui.components.card
import com.example.yisheng.ui.theme.Radius
import com.example.yisheng.ui.theme.Spacing
import com.example.yisheng.ui.theme.colors

/** 主页：选模式、选语言、开始。 */
@Composable
fun HomeScreen(
    app: AppModel,
    onStart: (SessionMode) -> Unit,
    onHistory: () -> Unit,
    onSettings: () -> Unit,
) {
    val settings = app.settings
    LaunchedEffect(Unit) { app.refreshUsage() }

    val usage = app.usage
    val outOfQuota = usage != null && usage.remainingSeconds <= 0
    val canStart = !outOfQuota &&
        (settings.mode != SessionMode.CONVERSATION || settings.myLanguage != settings.theirLanguage)

    Column(Modifier.fillMaxSize().background(colors.canvas).systemBarsPadding()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.End,
        ) {
            ToolbarButton(Icons.Rounded.History, stringResource(R.string.history), onHistory)
            ToolbarButton(Icons.Rounded.Settings, stringResource(R.string.settings), onSettings)
        }

        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier
                    .widthIn(max = 560.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = Spacing.page)
                    .padding(top = 8.dp, bottom = 24.dp),
            ) {
                Text(stringResource(R.string.app_name), style = Type.display, color = colors.textPrimary)
                Spacer(Modifier.height(6.dp))
                Text(stringResource(R.string.home_subtitle), style = Type.subheadline, color = colors.textSecondary)

                Spacer(Modifier.height(Spacing.section))
                ModeCard(
                    icon = Icons.Rounded.Hearing,
                    title = stringResource(R.string.mode_listen),
                    subtitle = stringResource(R.string.mode_listen_desc),
                    selected = settings.mode == SessionMode.LISTEN,
                ) { settings.mode = SessionMode.LISTEN }
                Spacer(Modifier.height(Spacing.item))
                ModeCard(
                    icon = Icons.Rounded.Forum,
                    title = stringResource(R.string.mode_conversation),
                    subtitle = stringResource(R.string.mode_conversation_desc),
                    selected = settings.mode == SessionMode.CONVERSATION,
                ) { settings.mode = SessionMode.CONVERSATION }

                Spacer(Modifier.height(Spacing.section))
                Column(Modifier.fillMaxWidth().card(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    if (settings.mode == SessionMode.LISTEN) {
                        FieldLabel(stringResource(R.string.translate_into))
                        LanguageChip(stringResource(R.string.translate_into), settings.listenLanguage) {
                            settings.listenLanguage = it
                        }
                        Text(stringResource(R.string.source_auto), style = Type.footnote, color = colors.textTertiary)
                    } else {
                        Row(verticalAlignment = Alignment.Bottom) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                FieldLabel(stringResource(R.string.i_speak))
                                LanguageChip(stringResource(R.string.i_speak), settings.myLanguage) { settings.myLanguage = it }
                            }
                            val swap = stringResource(R.string.swap_languages)
                            Box(
                                Modifier
                                    .padding(horizontal = 4.dp)
                                    .size(44.dp)
                                    .clip(CircleShape)
                                    .clickable(role = Role.Button) { settings.swapConversationLanguages() }
                                    .semantics { contentDescription = swap },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(Icons.Rounded.SwapHoriz, contentDescription = null, tint = colors.textSecondary)
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                FieldLabel(stringResource(R.string.they_speak))
                                LanguageChip(stringResource(R.string.they_speak), settings.theirLanguage) {
                                    settings.theirLanguage = it
                                }
                            }
                        }
                        if (settings.myLanguage == settings.theirLanguage) {
                            Text(stringResource(R.string.same_language_warning), style = Type.footnote, color = colors.warning)
                        }
                    }
                }
            }
        }

        Column(
            Modifier
                .widthIn(max = 560.dp)
                .fillMaxWidth()
                .align(Alignment.CenterHorizontally)
                .padding(horizontal = Spacing.page)
                .padding(top = 12.dp, bottom = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            PrimaryButton(
                text = stringResource(
                    if (settings.mode == SessionMode.LISTEN) R.string.start_listening else R.string.start_conversation
                ),
                onClick = { onStart(settings.mode) },
                enabled = canStart,
                icon = Icons.Rounded.GraphicEq,
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = when {
                    usage == null -> " "
                    outOfQuota -> stringResource(R.string.quota_used_up)
                    else -> stringResource(R.string.minutes_left, usage.remainingSeconds / 60)
                },
                style = Type.footnote,
                color = if (outOfQuota) colors.warning else colors.textTertiary,
            )
        }
    }
}

@Composable
private fun FieldLabel(text: String) {
    Text(text, style = Type.footnoteMedium, color = colors.textSecondary)
}

@Composable
private fun ToolbarButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    Box(
        Modifier
            .size(48.dp)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = colors.brand)
    }
}

@Composable
private fun ModeCard(icon: ImageVector, title: String, subtitle: String, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(Radius.card)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surface)
            .border(
                width = if (selected) 1.5.dp else 1.dp,
                color = if (selected) colors.brand.copy(alpha = 0.6f) else colors.hairline,
                shape = shape,
            )
            .clickable(role = Role.RadioButton, onClick = onClick)
            .semantics { this.selected = selected }
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val tile = RoundedCornerShape(16.dp)
        Box(
            Modifier
                .size(52.dp)
                .clip(tile)
                .then(if (selected) Modifier.background(colors.gradient) else Modifier.background(colors.canvas)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = if (selected) Color.White else colors.textSecondary)
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = Type.headline, color = colors.textPrimary)
            Text(subtitle, style = Type.subheadline, color = colors.textSecondary)
        }
        Spacer(Modifier.width(12.dp))
        Icon(
            if (selected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
            contentDescription = null,
            tint = if (selected) colors.brand else colors.textTertiary.copy(alpha = 0.6f),
        )
    }
}

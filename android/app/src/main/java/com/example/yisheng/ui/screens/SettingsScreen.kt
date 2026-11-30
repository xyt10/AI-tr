package com.example.yisheng.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.yisheng.AppConfig
import com.example.yisheng.AppModel
import com.example.yisheng.R
import com.example.yisheng.core.RoutePreference
import com.example.yisheng.ui.ErrorText
import com.example.yisheng.ui.UiText
import com.example.yisheng.ui.components.GroupDivider
import com.example.yisheng.ui.components.RowGroup
import com.example.yisheng.ui.components.SectionFooter
import com.example.yisheng.ui.components.SectionHeader
import com.example.yisheng.ui.components.Type
import com.example.yisheng.ui.theme.colors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(app: AppModel, onBack: () -> Unit) {
    val settings = app.settings
    val scope = rememberCoroutineScope()
    var editingServer by remember { mutableStateOf(false) }
    var confirmingSignOut by remember { mutableStateOf(false) }
    var confirmingDeletion by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<UiText?>(null) }

    LaunchedEffect(Unit) { app.refreshUsage() }
    BackHandler(onBack = onBack)

    Column(Modifier.fillMaxSize().background(colors.canvas).systemBarsPadding()) {
        TopBar(stringResource(R.string.settings), onBack)
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 32.dp)
        ) {
            SectionHeader(stringResource(R.string.account))
            RowGroup {
                app.user?.let { user ->
                    ValueRow(stringResource(R.string.account), user.email ?: user.displayName ?: "—")
                }
                app.usage?.let { usage ->
                    GroupDivider()
                    Column(Modifier.padding(bottom = 14.dp)) {
                        // 和主页的“今日剩余 N 分钟”用同一种取整，两处的数字才对得上。
                        val limit = usage.limitSeconds / 60
                        val used = limit - usage.remainingSeconds / 60
                        ValueRow(stringResource(R.string.used_today), stringResource(R.string.usage_minutes, used, limit))
                        LinearProgressIndicator(
                            progress = {
                                if (usage.limitSeconds > 0) (usage.usedSeconds.toFloat() / usage.limitSeconds).coerceIn(0f, 1f) else 0f
                            },
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).height(4.dp),
                            color = colors.brand, trackColor = colors.hairline, strokeCap = StrokeCap.Round,
                            gapSize = 0.dp, drawStopIndicator = {},
                        )
                    }
                }
            }

            SectionHeader(stringResource(R.string.interpreting))
            RowGroup {
                RouteRow(settings.routePreference) { settings.routePreference = it }
                GroupDivider()
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.play_voice), style = Type.body, color = colors.textPrimary, modifier = Modifier.weight(1f))
                    Switch(
                        checked = settings.playVoice,
                        onCheckedChange = { settings.playVoice = it },
                        colors = SwitchDefaults.colors(
                            checkedTrackColor = colors.brand, checkedThumbColor = Color.White,
                            uncheckedTrackColor = colors.hairline, uncheckedBorderColor = Color.Transparent,
                            uncheckedThumbColor = Color.White,
                        ),
                    )
                }
            }
            SectionFooter(
                stringResource(
                    when (settings.routePreference) {
                        RoutePreference.AUTOMATIC -> R.string.route_automatic_desc
                        RoutePreference.DIRECT -> R.string.route_direct_desc
                        RoutePreference.RELAY -> R.string.route_relay_desc
                    }
                )
            )

            if (AppConfig.allowsCustomServer) {
                SectionHeader(stringResource(R.string.server))
                RowGroup {
                    Box(Modifier.clickable { editingServer = true }) {
                        ValueRow(
                            stringResource(R.string.server_address),
                            settings.serverUrl.substringAfter("://"),
                            valueColor = colors.textPrimary,
                        )
                    }
                }
                SectionFooter(stringResource(R.string.server_debug_only))
            }

            SectionHeader(stringResource(R.string.about))
            RowGroup { ValueRow(stringResource(R.string.version), AppConfig.versionText) }
            SectionFooter(stringResource(R.string.privacy_note))

            Spacer(Modifier.height(12.dp))
            RowGroup {
                ActionRow(stringResource(R.string.sign_out), colors.brand) { confirmingSignOut = true }
                GroupDivider()
                ActionRow(stringResource(R.string.delete_account), colors.danger, enabled = !deleting) {
                    confirmingDeletion = true
                }
            }
            error?.let { SectionFooter(it.resolve()) }
        }
    }

    if (editingServer) ServerSettingsSheet(app) { editingServer = false }

    if (confirmingSignOut) {
        ConfirmDialog(
            message = stringResource(R.string.sign_out_confirm),
            confirm = stringResource(R.string.sign_out),
            onDismiss = { confirmingSignOut = false },
        ) {
            confirmingSignOut = false
            app.scope.launch { app.signOut() }
        }
    }
    if (confirmingDeletion) {
        ConfirmDialog(
            message = stringResource(R.string.delete_account_confirm),
            confirm = stringResource(R.string.delete_account_permanently),
            onDismiss = { confirmingDeletion = false },
        ) {
            confirmingDeletion = false
            deleting = true
            error = null
            scope.launch {
                try {
                    app.deleteAccount()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    error = ErrorText.of(failure)
                }
                deleting = false
            }
        }
    }
}

@Composable
private fun ValueRow(label: String, value: String, valueColor: Color = colors.textSecondary) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = Type.body, color = colors.textPrimary)
        Spacer(Modifier.width(16.dp))
        Text(
            value, style = Type.body, color = valueColor, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.End,
        )
    }
}

@Composable
private fun ActionRow(text: String, color: Color, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick).heightIn(min = 56.dp).padding(horizontal = 20.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(text, style = Type.body, color = color)
    }
}

@Composable
private fun RouteRow(selection: RoutePreference, onSelect: (RoutePreference) -> Unit) {
    var expanded by remember { mutableStateOf(false) }

    @Composable
    fun label(route: RoutePreference) = stringResource(
        when (route) {
            RoutePreference.AUTOMATIC -> R.string.route_automatic
            RoutePreference.DIRECT -> R.string.route_direct
            RoutePreference.RELAY -> R.string.route_relay
        }
    )

    Row(
        Modifier.fillMaxWidth().clickable { expanded = true }.heightIn(min = 56.dp).padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(R.string.route), style = Type.body, color = colors.textPrimary, modifier = Modifier.weight(1f))
        Box {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(label(selection), style = Type.body, color = colors.brand)
                Icon(Icons.Rounded.UnfoldMore, contentDescription = null, tint = colors.brand, modifier = Modifier.size(18.dp))
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }, containerColor = colors.surface) {
                RoutePreference.entries.forEach { route ->
                    DropdownMenuItem(
                        text = { Text(label(route), style = Type.body, color = colors.textPrimary) },
                        onClick = {
                            onSelect(route)
                            expanded = false
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun ConfirmDialog(message: String, confirm: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.surface,
        text = { Text(message, style = Type.body, color = colors.textPrimary) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(confirm, color = colors.danger) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel), color = colors.textSecondary) } },
    )
}

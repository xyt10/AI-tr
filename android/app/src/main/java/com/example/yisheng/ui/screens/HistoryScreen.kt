package com.example.yisheng.ui.screens

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.Hearing
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.yisheng.AppModel
import com.example.yisheng.R
import com.example.yisheng.data.SessionMode
import com.example.yisheng.data.SessionRecord
import com.example.yisheng.ui.components.Type
import com.example.yisheng.ui.components.clockText
import com.example.yisheng.ui.theme.Radius
import com.example.yisheng.ui.theme.Spacing
import com.example.yisheng.ui.theme.colors
import java.text.DateFormat
import java.util.Date

/** 页面顶部的标题栏：返回、标题、右侧的操作按钮。 */
@Composable
fun TopBar(title: String, onBack: () -> Unit, actions: @Composable () -> Unit = {}) {
    Box(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp)) {
        BarButton(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back), Modifier.align(Alignment.CenterStart), onBack)
        Text(
            title, style = Type.headline, color = colors.textPrimary, maxLines = 1,
            modifier = Modifier.align(Alignment.Center).padding(horizontal = 96.dp),
        )
        Row(Modifier.align(Alignment.CenterEnd)) { actions() }
    }
}

@Composable
fun BarButton(icon: ImageVector, label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier
            .size(44.dp)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = colors.textPrimary)
    }
}

private fun dateText(millis: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(millis))

/** 历史记录：列表，点开看双语全文。 */
@Composable
fun HistoryScreen(app: AppModel, onBack: () -> Unit) {
    var openId by rememberSaveable { mutableStateOf<String?>(null) }
    val records = app.history.records
    val open = records.firstOrNull { it.id == openId }

    BackHandler { if (open != null) openId = null else onBack() }

    Column(Modifier.fillMaxSize().background(colors.canvas).systemBarsPadding()) {
        if (open != null) {
            HistoryDetail(open, onBack = { openId = null }, onDelete = {
                openId = null
                app.history.delete(open.id)
            })
            return@Column
        }

        TopBar(stringResource(R.string.history), onBack)
        if (records.isEmpty()) {
            Column(
                Modifier.fillMaxSize().padding(Spacing.page),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(Icons.Rounded.History, contentDescription = null, tint = colors.textTertiary, modifier = Modifier.size(52.dp))
                Spacer(Modifier.height(16.dp))
                Text(stringResource(R.string.history_empty_title), style = Type.title, color = colors.textPrimary)
                Spacer(Modifier.height(8.dp))
                Text(
                    stringResource(R.string.history_empty_desc),
                    style = Type.subheadline, color = colors.textSecondary, textAlign = TextAlign.Center,
                )
            }
        } else {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(Spacing.item),
            ) {
                items(records, key = { it.id }) { record ->
                    HistoryRow(record) { openId = record.id }
                }
            }
        }
    }
}

@Composable
private fun HistoryRow(record: SessionRecord, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Radius.card))
            .background(colors.surface)
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    if (record.mode == SessionMode.LISTEN) Icons.Rounded.Hearing else Icons.Rounded.Forum,
                    contentDescription = null, tint = colors.brand, modifier = Modifier.size(14.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    "${dateText(record.startedAt)} · ${clockText(record.durationSeconds)}",
                    style = Type.footnote, color = colors.textSecondary,
                )
            }
            Text(record.preview, style = Type.body, color = colors.textPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(8.dp))
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = colors.textTertiary)
    }
}

@Composable
private fun HistoryDetail(record: SessionRecord, onBack: () -> Unit, onDelete: () -> Unit) {
    val context = LocalContext.current
    TopBar(dateText(record.startedAt), onBack) {
        BarButton(Icons.Rounded.Share, stringResource(R.string.share)) {
            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, record.plainText)
            context.startActivity(Intent.createChooser(send, null))
        }
        BarButton(Icons.Rounded.DeleteOutline, stringResource(R.string.delete), onClick = onDelete)
    }
    SelectionContainer {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(Spacing.page),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            record.turns.forEach { turn ->
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    turn.speaker?.let { speaker ->
                        Text(
                            stringResource(if (speaker == SessionRecord.Speaker.ME) R.string.me else R.string.them),
                            style = Type.caption, color = colors.brand,
                        )
                    }
                    if (turn.translation.isNotEmpty()) {
                        Text(turn.translation, style = Type.bodyMedium, color = colors.textPrimary)
                    }
                    if (turn.source.isNotEmpty()) {
                        Text(turn.source, style = Type.subheadline, color = colors.textSecondary)
                    }
                }
            }
        }
    }
}

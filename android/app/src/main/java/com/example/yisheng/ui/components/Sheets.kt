package com.example.yisheng.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Hearing
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.example.yisheng.R
import com.example.yisheng.audio.AudioPort
import com.example.yisheng.core.OutputLanguage
import com.example.yisheng.session.SessionAudio
import com.example.yisheng.ui.theme.Radius
import com.example.yisheng.ui.theme.Spacing
import com.example.yisheng.ui.theme.colors

/** 底部弹出的面板，带标题。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Sheet(title: String, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.canvas,
        contentColor = colors.textPrimary,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = Spacing.page)
                .padding(bottom = 24.dp)
        ) {
            Text(
                title, style = Type.headline, color = colors.textPrimary,
                modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = 16.dp),
            )
            content()
        }
    }
}

/** 一组白底圆角的行，行与行之间有分隔线。 */
@Composable
fun RowGroup(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Radius.card))
            .background(colors.surface)
    ) { content() }
}

@Composable
fun GroupDivider() {
    HorizontalDivider(Modifier.padding(start = 20.dp), color = colors.hairline)
}

@Composable
fun SectionHeader(text: String) {
    Text(
        text, style = Type.footnoteMedium, color = colors.textSecondary,
        modifier = Modifier.padding(start = 8.dp, top = 20.dp, bottom = 8.dp),
    )
}

@Composable
fun SectionFooter(text: String) {
    Text(
        text, style = Type.footnote, color = colors.textSecondary,
        modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
    )
}

/** 显示当前语言的小胶囊，点开是语言列表。 */
@Composable
fun LanguageChip(title: String, selection: OutputLanguage, onSelect: (OutputLanguage) -> Unit) {
    var picking by remember { mutableStateOf(false) }
    Row(
        Modifier
            .clip(CircleShape)
            .background(colors.canvas)
            .clickable(role = Role.Button) { picking = true }
            // 固定高度：不同文字（中文、拉丁字母、天城文）的行高不一样，并排的两个按钮要一样高。
            .height(44.dp)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(selection.nativeName, style = Type.headline, color = colors.textPrimary)
        Spacer(Modifier.width(6.dp))
        Icon(Icons.Rounded.ExpandMore, contentDescription = null, tint = colors.textSecondary, modifier = Modifier.size(20.dp))
    }
    if (picking) {
        Sheet(title = title, onDismiss = { picking = false }) {
            RowGroup {
                OutputLanguage.entries.forEachIndexed { index, language ->
                    if (index > 0) GroupDivider()
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable {
                                onSelect(language)
                                picking = false
                            }
                            .heightIn(min = 56.dp)
                            .padding(horizontal = 20.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(language.nativeName, style = Type.bodyMedium, color = colors.textPrimary)
                            // 界面语言下的名称；和本名相同时（如中文界面里的“中文”）不重复显示。
                            val localized = language.localizedName()
                            if (!localized.equals(language.nativeName, ignoreCase = true)) {
                                Text(localized, style = Type.footnote, color = colors.textSecondary)
                            }
                        }
                        if (language == selection) {
                            Icon(Icons.Rounded.Check, contentDescription = null, tint = colors.brand)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun portName(port: AudioPort): String = port.productName ?: stringResource(
    when (port.kind) {
        AudioPort.Kind.PHONE_MIC -> R.string.device_phone_mic
        AudioPort.Kind.SPEAKER -> R.string.device_speaker
        AudioPort.Kind.WIRED -> R.string.device_wired
        AudioPort.Kind.USB -> R.string.device_usb
        AudioPort.Kind.BLUETOOTH -> R.string.device_bluetooth
        AudioPort.Kind.HEARING_AID -> R.string.device_hearing_aid
    }
)

private fun portIcon(kind: AudioPort.Kind): ImageVector = when (kind) {
    AudioPort.Kind.PHONE_MIC -> Icons.Rounded.Smartphone
    AudioPort.Kind.SPEAKER -> Icons.Rounded.VolumeUp
    AudioPort.Kind.WIRED -> Icons.Rounded.Headphones
    AudioPort.Kind.USB -> Icons.Rounded.Usb
    AudioPort.Kind.BLUETOOTH -> Icons.Rounded.Bluetooth
    AudioPort.Kind.HEARING_AID -> Icons.Rounded.Hearing
}

/** 选择音频输入和输出设备的面板。 */
@Composable
fun AudioDeviceSheet(audio: SessionAudio, onDismiss: () -> Unit) {
    Sheet(title = stringResource(R.string.audio_devices), onDismiss = onDismiss) {
        SectionHeader(stringResource(R.string.input))
        RowGroup {
            if (audio.inputs.isEmpty()) {
                Box(Modifier.heightIn(min = 56.dp).padding(horizontal = 20.dp), contentAlignment = Alignment.CenterStart) {
                    Text(stringResource(R.string.no_input_devices), style = Type.body, color = colors.textSecondary)
                }
            }
            audio.inputs.forEachIndexed { index, port ->
                if (index > 0) GroupDivider()
                DeviceRow(
                    icon = portIcon(port.kind), name = portName(port),
                    selected = port.key == audio.currentInput?.key,
                ) { audio.selectInput(port) }
            }
        }
        SectionFooter(stringResource(R.string.input_footer))

        SectionHeader(stringResource(R.string.output))
        RowGroup {
            val locked = audio.outputLockedToInput
            val current = audio.currentOutput
            if (locked) {
                // 选了蓝牙麦克风：声音只能从同一副耳机出，这里只显示它。
                if (current != null) {
                    DeviceRow(portIcon(current.kind), portName(current), selected = true, enabled = false) {}
                }
            } else {
                DeviceRow(
                    icon = Icons.Rounded.Tune,
                    name = stringResource(R.string.automatic),
                    detail = if (audio.outputIsAutomatic) current?.let { portName(it) } else null,
                    selected = audio.outputIsAutomatic,
                ) { audio.selectOutput(null) }
                audio.outputs.forEach { port ->
                    GroupDivider()
                    DeviceRow(
                        icon = portIcon(port.kind), name = portName(port),
                        selected = !audio.outputIsAutomatic && port.key == current?.key,
                    ) { audio.selectOutput(port) }
                }
            }
        }
        SectionFooter(stringResource(R.string.output_footer))
        Spacer(Modifier.height(4.dp))
    }
}

@Composable
private fun DeviceRow(
    icon: ImageVector,
    name: String,
    selected: Boolean,
    detail: String? = null,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .heightIn(min = 56.dp)
            .alpha(if (enabled) 1f else 0.7f)
            .padding(horizontal = 20.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = colors.textSecondary, modifier = Modifier.size(22.dp))
        Column(Modifier.weight(1f)) {
            Text(name, style = Type.bodyMedium, color = colors.textPrimary)
            if (detail != null) Text(detail, style = Type.footnote, color = colors.textSecondary)
        }
        if (selected) Icon(Icons.Rounded.Check, contentDescription = null, tint = colors.brand)
    }
}

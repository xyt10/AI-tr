package com.example.yisheng.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.Canvas
import com.example.yisheng.R
import com.example.yisheng.core.Route
import com.example.yisheng.session.TranslationChannel
import com.example.yisheng.ui.theme.Radius
import com.example.yisheng.ui.theme.colors
import androidx.compose.ui.res.stringResource

/** 常用字号，和 iOS 版的层级对应。 */
object Type {
    val display = TextStyle(fontSize = 34.sp, fontWeight = FontWeight.Bold, lineHeight = 40.sp)
    val title = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, lineHeight = 26.sp)
    val headline = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.SemiBold, lineHeight = 22.sp)
    val body = TextStyle(fontSize = 16.sp, lineHeight = 23.sp)
    val bodyMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Medium, lineHeight = 23.sp)
    val subheadline = TextStyle(fontSize = 15.sp, lineHeight = 21.sp)
    val footnote = TextStyle(fontSize = 13.sp, lineHeight = 18.sp)
    val footnoteMedium = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Medium, lineHeight = 18.sp)
    val caption = TextStyle(fontSize = 12.sp, lineHeight = 16.sp)

    /** 实时字幕的大字。 */
    val live = TextStyle(fontSize = 27.sp, fontWeight = FontWeight.SemiBold, lineHeight = 36.sp)
}

/** 白底圆角卡片。 */
@Composable
fun Modifier.card(): Modifier {
    val shape = RoundedCornerShape(Radius.card)
    return this
        .background(colors.surface, shape)
        .border(1.dp, colors.hairline, shape)
        .padding(20.dp)
}

/** 主按钮：渐变胶囊。 */
@Composable
fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
    icon: ImageVector? = null,
) {
    val active = enabled && !loading
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(56.dp)
            .alpha(if (enabled) 1f else 0.45f)
            .clip(CircleShape)
            .background(colors.gradient)
            .clickable(enabled = active, role = Role.Button, onClick = onClick),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (loading) {
            CircularProgressIndicator(Modifier.size(22.dp), color = Color.White, strokeWidth = 2.5.dp)
        } else {
            if (icon != null) {
                Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(8.dp))
            }
            Text(text, style = Type.headline, color = Color.White)
        }
    }
}

/** 次要按钮：描边胶囊。 */
@Composable
fun SecondaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(56.dp)
            .clip(CircleShape)
            .background(colors.surface)
            .border(1.dp, colors.hairline, CircleShape)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = Type.headline, color = colors.textPrimary)
    }
}

/** 带图标的输入框。 */
@Composable
fun InputField(
    icon: ImageVector,
    placeholder: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    isSecure: Boolean = false,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
) {
    val shape = RoundedCornerShape(Radius.control)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 54.dp)
            .background(colors.surface, shape)
            .border(1.dp, colors.hairline, shape)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = colors.textSecondary, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(12.dp))
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) {
                Text(placeholder, style = Type.body, color = colors.textTertiary, maxLines = 1)
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                textStyle = Type.body.copy(color = colors.textPrimary),
                cursorBrush = SolidColor(colors.brand),
                visualTransformation = if (isSecure) PasswordVisualTransformation() else VisualTransformation.None,
                keyboardOptions = keyboardOptions,
                keyboardActions = keyboardActions,
            )
        }
    }
}

/** 圆形图标按钮（传译页面上的控制键）。 */
@Composable
fun CircleIconButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 56.dp,
    tint: Color = colors.textPrimary,
    enabled: Boolean = true,
) {
    Box(
        modifier = modifier
            .size(size)
            .alpha(if (enabled) 1f else 0.4f)
            .clip(CircleShape)
            .background(colors.surface)
            .border(1.dp, colors.hairline, CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(size * 0.42f))
    }
}

/** 连接状态的小胶囊。`status` 为 null 时显示“已暂停”。 */
@Composable
fun StatusPill(status: TranslationChannel.Status?, modifier: Modifier = Modifier) {
    val (dot, text) = when (status) {
        null, TranslationChannel.Status.Idle -> colors.textTertiary to stringResource(R.string.status_paused)
        TranslationChannel.Status.Connecting -> colors.warning to stringResource(R.string.status_connecting)
        TranslationChannel.Status.Reconnecting -> colors.warning to stringResource(R.string.status_reconnecting)
        is TranslationChannel.Status.Failed -> colors.danger to stringResource(R.string.status_disconnected)
        is TranslationChannel.Status.Live -> Color(0xFF34C759) to stringResource(
            if (status.route == Route.DIRECT) R.string.status_live_direct else R.string.status_live_relay
        )
    }
    Row(
        modifier = modifier
            .background(colors.surface, CircleShape)
            .border(1.dp, colors.hairline, CircleShape)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(7.dp).background(dot, CircleShape))
        Spacer(Modifier.width(6.dp))
        Text(text, style = Type.footnoteMedium, color = colors.textSecondary, maxLines = 1)
    }
}

/** 页面内的错误提示条。 */
@Composable
fun ErrorBanner(message: String, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = colors.danger, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(message, style = Type.footnote, color = colors.danger)
    }
}

/** App 的标志：渐变圆角方块里的声波。 */
@Composable
fun BrandMark(modifier: Modifier = Modifier, size: Dp = 72.dp) {
    val gradient = colors.gradient
    Canvas(modifier.size(size).clip(RoundedCornerShape(size * 0.28f)).background(gradient)) {
        // 七根圆头竖条，高度错落。
        val heights = floatArrayOf(0.16f, 0.36f, 0.24f, 0.56f, 0.30f, 0.44f, 0.16f)
        val gap = this.size.width * 0.085f
        val startX = center.x - gap * (heights.size - 1) / 2
        heights.forEachIndexed { index, fraction ->
            val x = startX + gap * index
            val half = this.size.height * fraction / 2
            drawLine(
                color = Color.White,
                start = Offset(x, center.y - half),
                end = Offset(x, center.y + half),
                strokeWidth = this.size.width * 0.045f,
                cap = StrokeCap.Round,
            )
        }
    }
}

/** 没有涟漪效果的点击，用在自己画了按下状态的大块区域上。 */
@Composable
fun Modifier.plainClickable(enabled: Boolean = true, onClick: () -> Unit): Modifier =
    clickable(
        interactionSource = remember { MutableInteractionSource() },
        indication = ripple(bounded = true),
        enabled = enabled,
        onClick = onClick,
    )

/** 秒数 → “分:秒”。 */
fun clockText(seconds: Double): String {
    val total = seconds.toInt().coerceAtLeast(0)
    return "%d:%02d".format(total / 60, total % 60)
}

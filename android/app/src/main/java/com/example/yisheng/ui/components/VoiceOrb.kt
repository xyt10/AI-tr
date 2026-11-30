package com.example.yisheng.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.yisheng.ui.theme.colors

/** 随声音起伏的光球。[level] 为 0..1 的音量，[active] 为 false 时静止变灰。 */
@Composable
fun VoiceOrb(level: Float, modifier: Modifier = Modifier, active: Boolean = true, size: Dp = 120.dp) {
    val boost by animateFloatAsState(
        targetValue = if (active) level.coerceIn(0f, 1f) else 0f,
        animationSpec = spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessMediumLow),
        label = "orb-level",
    )
    val transition = rememberInfiniteTransition(label = "orb")
    // 没有声音时也保留缓慢的“呼吸”，表示仍在聆听。
    val breath by transition.animateFloat(
        initialValue = 0f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2000), RepeatMode.Reverse), label = "orb-breath",
    )
    val angle by transition.animateFloat(
        initialValue = 0f, targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(9000, easing = LinearEasing)), label = "orb-spin",
    )

    val brand = colors.brand
    val brandAlt = colors.brandAlt
    val inactive = colors.textTertiary.copy(alpha = 0.35f)

    Canvas(modifier.size(size).clearAndSetSemantics { }) {
        val radius = this.size.minDimension / 2
        val pulse = if (active) breath * 0.04f else 0f
        val core = radius * (0.66f + boost * 0.12f + pulse)

        if (active) {
            // 外圈光晕：音量越大越向外扩散。
            val glow = radius * (1.02f + boost * 0.26f + pulse)
            drawCircle(
                brush = Brush.radialGradient(
                    colorStops = arrayOf(
                        0f to brand.copy(alpha = 0.42f),
                        0.62f to brandAlt.copy(alpha = 0.26f),
                        1f to Color.Transparent,
                    ),
                    center = center, radius = glow,
                ),
                radius = glow,
            )
        }

        drawCircle(
            brush = if (active) {
                Brush.linearGradient(
                    listOf(brand, brandAlt),
                    start = Offset(center.x - core, center.y - core),
                    end = Offset(center.x + core, center.y + core),
                )
            } else Brush.linearGradient(listOf(inactive, inactive)),
            radius = core,
        )

        if (active) {
            // 缓慢转动的高光，让球体看起来是“活”的。首尾同色，转一圈回到起点时才不会出现一条硬边。
            rotate(angle) {
                drawCircle(
                    brush = Brush.sweepGradient(
                        listOf(
                            Color.White.copy(alpha = 0.18f), Color.Transparent,
                            Color.White.copy(alpha = 0.08f), Color.Transparent,
                            Color.White.copy(alpha = 0.18f),
                        ),
                        center = center,
                    ),
                    radius = core,
                    blendMode = BlendMode.Plus,
                )
            }
        }
    }
}

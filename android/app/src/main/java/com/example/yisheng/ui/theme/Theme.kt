package com.example.yisheng.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import android.app.Activity
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** 整个 App 的配色。和 iOS 版保持一致：大面积中性色，强调色只用于主按钮和光球。 */
@Immutable
data class YishengColors(
    val canvas: Color,
    val surface: Color,
    val brand: Color,
    val brandAlt: Color,
    val hairline: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textTertiary: Color,
    val danger: Color,
    val warning: Color,
) {
    /** 靛蓝到青的渐变，只用在主按钮、选中的图标和光球上。 */
    val gradient: Brush get() = Brush.linearGradient(listOf(brand, brandAlt))
}

private val Light = YishengColors(
    canvas = Color(0xFFF6F6F9),
    surface = Color(0xFFFFFFFF),
    brand = Color(0xFF4F46E5),
    brandAlt = Color(0xFF06B6D4),
    hairline = Color(0x14000000),
    textPrimary = Color(0xFF0B0B0F),
    textSecondary = Color(0xFF6B6B76),
    textTertiary = Color(0xFFA6A6B0),
    danger = Color(0xFFE5383B),
    warning = Color(0xFFE08A00),
)

private val Dark = YishengColors(
    canvas = Color(0xFF0C0C11),
    surface = Color(0xFF18181F),
    brand = Color(0xFF8187FF),
    brandAlt = Color(0xFF22D3EE),
    hairline = Color(0x1FFFFFFF),
    textPrimary = Color(0xFFFFFFFF),
    textSecondary = Color(0xFFA0A0AB),
    textTertiary = Color(0xFF6B6B76),
    danger = Color(0xFFFF6B6B),
    warning = Color(0xFFFFB340),
)

val LocalYishengColors = staticCompositionLocalOf { Light }

object Spacing {
    /** 页面左右留白。 */
    val page = 24.dp
    val section = 28.dp
    val item = 12.dp
}

object Radius {
    val card = 24.dp
    val control = 18.dp
}

@Composable
fun YishengTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val colors = if (dark) Dark else Light
    val scheme = if (dark) {
        darkColorScheme(
            primary = colors.brand, onPrimary = Color.White,
            background = colors.canvas, onBackground = colors.textPrimary,
            surface = colors.surface, onSurface = colors.textPrimary,
            surfaceContainerLow = colors.canvas, surfaceContainer = colors.surface,
            surfaceContainerHigh = colors.surface, surfaceContainerHighest = colors.surface,
            onSurfaceVariant = colors.textSecondary, outline = colors.hairline, error = colors.danger,
        )
    } else {
        lightColorScheme(
            primary = colors.brand, onPrimary = Color.White,
            background = colors.canvas, onBackground = colors.textPrimary,
            surface = colors.surface, onSurface = colors.textPrimary,
            surfaceContainerLow = colors.canvas, surfaceContainer = colors.surface,
            surfaceContainerHigh = colors.surface, surfaceContainerHighest = colors.surface,
            onSurfaceVariant = colors.textSecondary, outline = colors.hairline, error = colors.danger,
        )
    }
    // 状态栏和导航栏上的图标颜色跟着深浅色走。系统切换深浅色时页面不会重建，所以要在这里更新。
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
    }

    CompositionLocalProvider(LocalYishengColors provides colors) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}

/** 取当前配色的简写。 */
val colors: YishengColors
    @Composable get() = LocalYishengColors.current

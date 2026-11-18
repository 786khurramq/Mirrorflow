package com.mirrorflow.design

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

/** "Midnight Flow + Spectrum" palette. */
object Flow {
    val Midnight = Color(0xFF060A18)
    val Navy = Color(0xFF0B1230)
    val DeepNavy = Color(0xFF0E1638)
    val Surface = Color(0xFF131C42)
    val SurfaceHigh = Color(0xFF1A2453)
    val Outline = Color(0x332C3A78)
    val Violet = Color(0xFF8B5CF6)
    val Blue = Color(0xFF3B82F6)
    val Cyan = Color(0xFF22D3EE)
    val Text = Color(0xFFE9EDFF)
    val TextDim = Color(0xFF9AA3C7)
    val Success = Color(0xFF34D399)
    val Warning = Color(0xFFFBBF24)
    val Danger = Color(0xFFF87171)

    val Spectrum = Brush.linearGradient(listOf(Violet, Blue, Cyan))
    val SpectrumColors = listOf(Violet, Blue, Cyan)

    // Light theme counterparts
    val LightBg = Color(0xFFF3F5FC)
    val LightSurface = Color(0xFFFFFFFF)
    val LightText = Color(0xFF0D1433)
    val LightTextDim = Color(0xFF59618A)
}

@Immutable
data class FlowColors(
    val background: Color,
    val backgroundAlt: Color,
    val surface: Color,
    val surfaceHigh: Color,
    val outline: Color,
    val text: Color,
    val textDim: Color,
    val isDark: Boolean,
)

val DarkFlowColors = FlowColors(Flow.Midnight, Flow.Navy, Flow.Surface, Flow.SurfaceHigh, Flow.Outline, Flow.Text, Flow.TextDim, true)
val LightFlowColors = FlowColors(Flow.LightBg, Color(0xFFE6EAFA), Flow.LightSurface, Color(0xFFF0F2FB), Color(0x1F1A2453), Flow.LightText, Flow.LightTextDim, false)

val LocalFlowColors = staticCompositionLocalOf { DarkFlowColors }
/** Larger type scale for the 10-foot TV UI. */
val LocalTenFoot = staticCompositionLocalOf { false }

private fun style(size: TextUnit, weight: FontWeight, spacing: Float = 0f, line: TextUnit = TextUnit.Unspecified) =
    TextStyle(fontFamily = FontFamily.SansSerif, fontSize = size, fontWeight = weight, letterSpacing = spacing.sp, lineHeight = line)

private fun typography(scale: Float) = Typography(
    displayLarge = style((54 * scale).sp, FontWeight.SemiBold, -1f),
    displayMedium = style((42 * scale).sp, FontWeight.SemiBold, -0.5f),
    headlineLarge = style((32 * scale).sp, FontWeight.SemiBold, -0.3f),
    headlineMedium = style((26 * scale).sp, FontWeight.SemiBold),
    titleLarge = style((21 * scale).sp, FontWeight.SemiBold),
    titleMedium = style((17 * scale).sp, FontWeight.Medium),
    bodyLarge = style((16 * scale).sp, FontWeight.Normal, line = (23 * scale).sp),
    bodyMedium = style((14 * scale).sp, FontWeight.Normal, line = (20 * scale).sp),
    labelLarge = style((15 * scale).sp, FontWeight.SemiBold, 0.2f),
    labelMedium = style((12 * scale).sp, FontWeight.Medium, 0.4f),
)

@Composable
fun MirrorFlowTheme(dark: Boolean = true, tenFoot: Boolean = false, content: @Composable () -> Unit) {
    val colors = if (dark) DarkFlowColors else LightFlowColors
    val scheme: ColorScheme = if (dark) darkColorScheme(
        primary = Flow.Blue, onPrimary = Color.White, secondary = Flow.Violet, tertiary = Flow.Cyan,
        background = Flow.Midnight, onBackground = Flow.Text, surface = Flow.Surface, onSurface = Flow.Text,
        surfaceVariant = Flow.SurfaceHigh, onSurfaceVariant = Flow.TextDim, outline = Flow.Outline, error = Flow.Danger,
    ) else lightColorScheme(
        primary = Flow.Blue, onPrimary = Color.White, secondary = Flow.Violet, tertiary = Color(0xFF0891B2),
        background = Flow.LightBg, onBackground = Flow.LightText, surface = Flow.LightSurface, onSurface = Flow.LightText,
        surfaceVariant = Color(0xFFE6EAFA), onSurfaceVariant = Flow.LightTextDim, error = Color(0xFFDC2626),
    )
    CompositionLocalProvider(LocalFlowColors provides colors, LocalTenFoot provides tenFoot) {
        MaterialTheme(colorScheme = scheme, typography = typography(if (tenFoot) 1.25f else 1f), content = content)
    }
}

package com.mirrorflow.design

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.sin

/** Deep midnight background with two slow-drifting, low-alpha spectrum glows. */
@Composable
fun FlowBackground(modifier: Modifier = Modifier, animate: Boolean = true, content: @Composable BoxScope.() -> Unit) {
    val c = LocalFlowColors.current
    val t by if (animate) rememberInfiniteTransition(label = "flow").animateFloat(
        0f, 6.2831855f, infiniteRepeatable(tween(40_000, easing = LinearEasing), RepeatMode.Restart), label = "t",
    ) else remember { androidx.compose.runtime.mutableFloatStateOf(0.8f) }
    val glowAlpha = if (c.isDark) 0.22f else 0.12f
    Box(
        modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(c.background, c.backgroundAlt)))
            .drawBehind {
                val r = size.maxDimension * 0.6f
                val p1 = Offset(size.width * (0.15f + 0.08f * cos(t)), size.height * (0.1f + 0.06f * sin(t)))
                val p2 = Offset(size.width * (0.9f + 0.06f * sin(t * 0.7f)), size.height * (0.85f + 0.05f * cos(t)))
                drawCircle(Brush.radialGradient(listOf(Flow.Violet.copy(alpha = glowAlpha), Color.Transparent), p1, r), r, p1)
                drawCircle(Brush.radialGradient(listOf(Flow.Cyan.copy(alpha = glowAlpha * 0.8f), Color.Transparent), p2, r * 0.9f), r * 0.9f, p2)
            },
        content = content,
    )
}

/** Subtle glass surface card. Focus-aware so it doubles as a TV remote target when [onClick] is set. */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    selected: Boolean = false,
    padding: PaddingValues = PaddingValues(18.dp),
    corner: Dp = 22.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = LocalFlowColors.current
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (focused) 1.03f else if (pressed) 0.98f else 1f, label = "s")
    val shape = RoundedCornerShape(corner)
    val borderBrush = when {
        focused || selected -> Flow.Spectrum
        else -> Brush.linearGradient(listOf(c.outline, c.outline))
    }
    var m = modifier.scale(scale).clip(shape)
        .background(Brush.verticalGradient(listOf(c.surface.copy(alpha = if (c.isDark) 0.78f else 1f), c.surface.copy(alpha = if (c.isDark) 0.6f else 0.95f))))
        .border(if (focused || selected) 2.dp else 1.dp, borderBrush, shape)
    if (onClick != null) m = m.clickable(source, indication = null, role = Role.Button, onClick = onClick)
    Column(m.padding(padding), content = content)
}

/** Primary spectrum button with a focus glow for D-pad navigation. */
@Composable
fun SpectrumButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    secondary: Boolean = false,
    large: Boolean = false,
) {
    val c = LocalFlowColors.current
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (focused) 1.05f else if (pressed) 0.97f else 1f, label = "s")
    val shape = RoundedCornerShape(if (large) 22.dp else 16.dp)
    val bg: Brush = when {
        !enabled -> Brush.linearGradient(listOf(c.surfaceHigh, c.surfaceHigh))
        secondary -> Brush.linearGradient(listOf(c.surfaceHigh, c.surfaceHigh))
        else -> Brush.linearGradient(listOf(Flow.Violet, Flow.Blue, Flow.Cyan.copy(alpha = 0.95f)))
    }
    val textColor = if (secondary || !enabled) c.text.copy(alpha = if (enabled) 1f else 0.4f) else Color.White
    Row(
        modifier
            .scale(scale)
            .drawBehind {
                if (focused) drawRoundRect(
                    Brush.linearGradient(Flow.SpectrumColors.map { it.copy(alpha = 0.45f) }),
                    topLeft = Offset(-6.dp.toPx(), -6.dp.toPx()),
                    size = Size(size.width + 12.dp.toPx(), size.height + 12.dp.toPx()),
                    cornerRadius = CornerRadius(26.dp.toPx()),
                )
            }
            .clip(shape)
            .background(bg)
            .border(if (focused) 2.dp else 0.dp, if (focused) Color.White.copy(alpha = 0.85f) else Color.Transparent, shape)
            .clickable(source, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = if (large) 28.dp else 20.dp, vertical = if (large) 20.dp else 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) {
            Icon(icon, null, tint = textColor, modifier = Modifier.size(if (large) 26.dp else 20.dp))
            Spacer(Modifier.width(10.dp))
        }
        Text(text, color = textColor, style = if (large) MaterialTheme.typography.titleLarge else MaterialTheme.typography.labelLarge)
    }
}

enum class StatusTone { Good, Warn, Bad, Idle, Active }

@Composable
fun StatusPill(text: String, tone: StatusTone, modifier: Modifier = Modifier, pulse: Boolean = false) {
    val c = LocalFlowColors.current
    val color = when (tone) {
        StatusTone.Good -> Flow.Success; StatusTone.Warn -> Flow.Warning; StatusTone.Bad -> Flow.Danger
        StatusTone.Idle -> c.textDim; StatusTone.Active -> Flow.Cyan
    }
    val alpha by if (pulse) rememberInfiniteTransition(label = "p").animateFloat(
        0.35f, 1f, infiniteRepeatable(tween(1100), RepeatMode.Reverse), label = "a",
    ) else remember { androidx.compose.runtime.mutableFloatStateOf(1f) }
    Row(
        modifier.clip(CircleShape).background(color.copy(alpha = 0.12f)).padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(color.copy(alpha = alpha)))
        Spacer(Modifier.width(8.dp))
        Text(text, color = color, style = MaterialTheme.typography.labelMedium)
    }
}

/** MirrorFlow mark: a phone and a screen joined by a spectrum flow line. */
@Composable
fun MirrorFlowLogo(modifier: Modifier = Modifier.size(48.dp)) {
    Canvas(modifier) {
        val w = size.width; val h = size.height
        val stroke = Stroke(width = w * 0.06f, cap = StrokeCap.Round)
        // TV
        drawRoundRect(Flow.Spectrum, topLeft = Offset(w * 0.30f, h * 0.18f), size = Size(w * 0.64f, h * 0.44f),
            cornerRadius = CornerRadius(w * 0.08f), style = stroke)
        drawLine(Flow.Cyan, Offset(w * 0.52f, h * 0.74f), Offset(w * 0.74f, h * 0.74f), strokeWidth = w * 0.06f, cap = StrokeCap.Round)
        // Phone
        drawRoundRect(Brush.verticalGradient(listOf(Flow.Violet, Flow.Blue)), topLeft = Offset(w * 0.06f, h * 0.36f),
            size = Size(w * 0.24f, h * 0.46f), cornerRadius = CornerRadius(w * 0.06f), style = stroke)
        // Flow arc
        val p = Path().apply {
            moveTo(w * 0.20f, h * 0.30f)
            cubicTo(w * 0.28f, h * 0.06f, w * 0.48f, h * 0.10f, w * 0.56f, h * 0.36f)
        }
        drawPath(p, Brush.linearGradient(listOf(Flow.Violet, Flow.Cyan)), style = Stroke(w * 0.05f, cap = StrokeCap.Round))
    }
}

@Composable
fun Wordmark(modifier: Modifier = Modifier, logoSize: Dp = 40.dp) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        MirrorFlowLogo(Modifier.size(logoSize))
        Spacer(Modifier.width(12.dp))
        Text("Mirror", style = MaterialTheme.typography.headlineMedium, color = LocalFlowColors.current.text)
        Text("Flow", style = MaterialTheme.typography.headlineMedium.copy(brush = Flow.Spectrum, fontWeight = FontWeight.Bold))
    }
}

@Composable
fun StatTile(label: String, value: String, modifier: Modifier = Modifier) {
    val c = LocalFlowColors.current
    Column(modifier.clip(RoundedCornerShape(16.dp)).background(c.surfaceHigh.copy(alpha = 0.7f)).padding(14.dp)) {
        Text(label.uppercase(), style = MaterialTheme.typography.labelMedium, color = c.textDim)
        Spacer(Modifier.size(4.dp))
        Text(value, style = MaterialTheme.typography.titleLarge, color = c.text)
    }
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(text.uppercase(), modifier.padding(top = 8.dp, bottom = 8.dp), style = MaterialTheme.typography.labelMedium, color = LocalFlowColors.current.textDim)
}

/** A selectable chip row item, focusable for TV remotes. */
@Composable
fun FlowChip(text: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val c = LocalFlowColors.current
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val bg by animateColorAsState(if (selected) Flow.Blue.copy(alpha = 0.22f) else c.surfaceHigh.copy(alpha = 0.6f), label = "bg")
    // Focus (remote cursor) must read differently from "selected": it scales up with a thicker spectrum border.
    val scale by animateFloatAsState(if (focused) 1.08f else 1f, label = "s")
    val shape = RoundedCornerShape(14.dp)
    Box(
        modifier.scale(scale).clip(shape).background(bg)
            .border(if (focused) 3.dp else if (selected) 2.dp else 1.dp, if (focused) Flow.Spectrum else if (selected) Brush.linearGradient(listOf(Flow.Blue, Flow.Blue)) else Brush.linearGradient(listOf(c.outline, c.outline)), shape)
            .clickable(source, indication = null, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge, color = if (enabled) c.text else c.textDim)
    }
}

/** Focusable plain container, used for TV list rows. */
fun Modifier.tvFocusable(): Modifier = this.focusable()

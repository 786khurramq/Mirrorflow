package com.mirrorflow.sender.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mirrorflow.design.Flow
import com.mirrorflow.design.FlowBackground
import com.mirrorflow.design.GlassCard
import com.mirrorflow.design.LocalFlowColors
import com.mirrorflow.design.StatusPill
import com.mirrorflow.design.StatusTone
import com.mirrorflow.sender.ConnState
import com.mirrorflow.sender.ReceiverConnection

@Composable
fun Page(title: String, onBack: (() -> Unit)?, subtitle: String? = null, scroll: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    val c = LocalFlowColors.current
    FlowBackground {
        Column(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
            Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 16.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (onBack != null) IconButton(onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = c.text) } else Spacer(Modifier.width(12.dp))
                Column(Modifier.padding(start = 4.dp)) {
                    Text(title, style = MaterialTheme.typography.headlineMedium, color = c.text)
                    if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = c.textDim)
                }
            }
            val m = Modifier.fillMaxSize().padding(horizontal = 18.dp).let { if (scroll) it.verticalScroll(rememberScrollState()) else it }
            Column(m) {
                Spacer(Modifier.height(14.dp))
                content()
                Spacer(Modifier.height(32.dp))
            }
        }
    }
}

@Composable
fun IconTile(icon: ImageVector, title: String, subtitle: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val c = LocalFlowColors.current
    GlassCard(modifier, onClick = onClick) {
        Box(Modifier.size(42.dp).clip(RoundedCornerShape(13.dp)).background(Flow.Spectrum), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = Color.White, modifier = Modifier.size(24.dp))
        }
        Spacer(Modifier.height(12.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, color = c.text)
        Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = c.textDim, maxLines = 2)
    }
}

@Composable
fun ConnectionCard(conn: ReceiverConnection, selected: Boolean, onSelect: () -> Unit, onClose: () -> Unit) {
    val c = LocalFlowColors.current
    val state by conn.state.collectAsStateWithLifecycle()
    val rtt by conn.rttMs.collectAsStateWithLifecycle()
    GlassCard(Modifier.fillMaxWidth(), onClick = onSelect, selected = selected, padding = androidx.compose.foundation.layout.PaddingValues(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Tv, null, tint = Flow.Cyan, modifier = Modifier.size(28.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(conn.welcome?.receiverName ?: conn.target.name, style = MaterialTheme.typography.titleMedium, color = c.text)
                Text(stateText(state) + if (state is ConnState.Connected && rtt > 0) " · ${rtt} ms" else "", style = MaterialTheme.typography.bodyMedium, color = c.textDim, maxLines = 2)
            }
            StateDot(state)
            IconButton(onClose) { Icon(Icons.Rounded.Close, "Disconnect", tint = c.textDim) }
        }
    }
}

fun stateText(s: ConnState) = when (s) {
    ConnState.Connecting -> "Connecting securely…"
    is ConnState.AwaitingApproval -> "Accept on the TV"
    is ConnState.Connected -> "Connected"
    is ConnState.Reconnecting -> "Reconnecting (try ${s.attempt})…"
    is ConnState.Failed -> s.message
    ConnState.Closed -> "Disconnected"
}

@Composable
fun StateDot(s: ConnState) {
    when (s) {
        is ConnState.Connected -> StatusPill("Live", StatusTone.Good)
        ConnState.Connecting, is ConnState.Reconnecting, is ConnState.AwaitingApproval -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = Flow.Cyan)
        is ConnState.Failed -> StatusPill("Error", StatusTone.Bad)
        ConnState.Closed -> Box(Modifier.size(10.dp).clip(CircleShape).background(LocalFlowColors.current.textDim))
    }
}

@Composable
fun Hint(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier.padding(vertical = 6.dp), style = MaterialTheme.typography.bodyMedium, color = LocalFlowColors.current.textDim)
}

@Composable
fun NeedConnection(go: (String) -> Unit) {
    GlassCard(Modifier.fillMaxWidth()) {
        Text("Not connected to a TV", style = MaterialTheme.typography.titleMedium, color = LocalFlowColors.current.text)
        Hint("Connect to a MirrorFlow Receiver first. Scan its QR code or pick it from Nearby.")
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            com.mirrorflow.design.SpectrumButton("Scan QR", { go(Routes.SCAN) })
            com.mirrorflow.design.SpectrumButton("Nearby", { go(Routes.NEARBY) }, secondary = true)
        }
    }
}

fun Modifier.clickableNoRipple(onClick: () -> Unit) = this.clickable(onClick = onClick)

package com.mirrorflow.sender.ui

import android.media.MediaFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mirrorflow.design.Flow
import com.mirrorflow.design.FlowChip
import com.mirrorflow.design.GlassCard
import com.mirrorflow.design.LocalFlowColors
import com.mirrorflow.design.SectionLabel
import com.mirrorflow.design.SpectrumButton
import com.mirrorflow.protocol.Fingerprints
import com.mirrorflow.sender.Check
import com.mirrorflow.sender.Diagnostics
import com.mirrorflow.sender.Encoders
import com.mirrorflow.sender.QualityMode
import com.mirrorflow.sender.SenderHub
import com.mirrorflow.sender.SenderPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
private fun SwitchRow(title: String, hint: String?, value: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    val c = LocalFlowColors.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = c.text)
            if (hint != null) Hint(hint)
        }
        Switch(value, onChange, enabled = enabled, colors = SwitchDefaults.colors(checkedTrackColor = Flow.Blue))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun QualityScreen(hub: SenderHub, onBack: () -> Unit) {
    val c = LocalFlowColors.current
    val p by hub.settings.values.collectAsStateWithLifecycle()
    fun set(b: (SenderPrefs) -> SenderPrefs) = hub.settings.update(b)
    val hevcAvailable = remember { Encoders.find(MediaFormat.MIMETYPE_VIDEO_HEVC) != null }

    Page("Quality", onBack, subtitle = "Applies the next time you start mirroring") {
        QualityMode.entries.forEach { q ->
            GlassCard(Modifier.fillMaxWidth(), onClick = { set { it.copy(quality = q) } }, selected = p.quality == q) {
                Text(q.label, style = MaterialTheme.typography.titleMedium, color = c.text)
                Hint("${q.detail} · ${q.shortSide}p · up to ${q.bitrateMbps} Mbps")
            }
            Spacer(Modifier.height(8.dp))
        }
        SectionLabel("Resolution")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(0 to "From mode", 720 to "720p", 1080 to "1080p", 1440 to "1440p").forEach { (v, l) -> FlowChip(l, p.resolution == v, { set { it.copy(resolution = v) } }) }
        }
        Hint("The TV's own limit applies too. 1440p mirroring needs a strong phone encoder and 5 GHz Wi-Fi. 4K is for Media Cast: live 4K mirroring isn't offered because phone encoders and Wi-Fi can't sustain it at low latency.")
        SectionLabel("Frame rate")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(0 to "From mode", 30 to "30 fps", 60 to "60 fps").forEach { (v, l) -> FlowChip(l, p.fps == v, { set { it.copy(fps = v) } }) }
        }
        SectionLabel("Codec")
        SwitchRow("Use HEVC (H.265)", if (hevcAvailable) "Sharper at the same bitrate. Used only if every selected TV can decode it." else "This phone has no hardware HEVC encoder.",
            p.hevc && hevcAvailable, enabled = hevcAvailable) { v -> set { it.copy(hevc = v) } }
        SwitchRow("Phone audio", "Android 10+. Media and game audio only.", p.audio) { v -> set { it.copy(audio = v) } }
    }
}

@Composable
fun DiagnosticsScreen(hub: SenderHub, onBack: () -> Unit) {
    val context = LocalContext.current
    val c = LocalFlowColors.current
    val scope = rememberCoroutineScope()
    var checks by remember { mutableStateOf<List<Check>?>(null) }
    var running by remember { mutableStateOf(false) }
    val log by hub.log.collectAsStateWithLifecycle()
    fun run() { running = true; scope.launch { checks = withContext(Dispatchers.IO) { Diagnostics.run(context, hub) }; running = false } }
    androidx.compose.runtime.DisposableEffect(Unit) { hub.discovery.start(); onDispose { hub.discovery.stop() } }
    LaunchedEffect(Unit) { kotlinx.coroutines.delay(1500); run() }

    Page("Connection Diagnostics", onBack, subtitle = "Find out why a TV isn't showing up or stutters") {
        SpectrumButton(if (running) "Checking…" else "Run checks again", { if (!running) run() }, Modifier.fillMaxWidth(), enabled = !running)
        Spacer(Modifier.height(12.dp))
        checks?.forEach { ch ->
            GlassCard(Modifier.fillMaxWidth(), padding = androidx.compose.foundation.layout.PaddingValues(14.dp)) {
                Row {
                    val (icon, tint) = when (ch.status) {
                        Check.Status.Ok -> Icons.Rounded.CheckCircle to Flow.Success
                        Check.Status.Warn -> Icons.Rounded.Warning to Flow.Warning
                        Check.Status.Fail -> Icons.Rounded.Error to Flow.Danger
                        Check.Status.Info -> Icons.Rounded.Info to Flow.Cyan
                    }
                    Icon(icon, null, tint = tint, modifier = Modifier.size(22.dp))
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(ch.title, style = MaterialTheme.typography.titleMedium, color = c.text)
                        Text(ch.detail, style = MaterialTheme.typography.bodyMedium, color = c.textDim)
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
        SectionLabel("Event log")
        GlassCard(Modifier.fillMaxWidth()) {
            if (log.isEmpty()) Hint("No events yet.")
            log.take(40).forEach { Text(it, style = MaterialTheme.typography.labelMedium, color = c.textDim) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(hub: SenderHub, onBack: () -> Unit) {
    val c = LocalFlowColors.current
    val p by hub.settings.values.collectAsStateWithLifecycle()
    var name by remember { mutableStateOf(p.deviceName) }

    Page("Settings", onBack) {
        SectionLabel("This device")
        OutlinedTextField(name, { name = it.take(40) }, label = { Text("Name shown on the TV") }, singleLine = true, modifier = Modifier.fillMaxWidth(), colors = fieldColors())
        Spacer(Modifier.height(8.dp))
        SpectrumButton("Save name", { hub.settings.update { it.copy(deviceName = name.trim().ifEmpty { it.deviceName }) } }, secondary = true, enabled = name.trim() != p.deviceName)
        SectionLabel("Appearance")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("dark" to "Midnight", "light" to "Light", "system" to "System").forEach { (v, l) -> FlowChip(l, p.theme == v, { hub.settings.update { it.copy(theme = v) } }) }
        }
        Spacer(Modifier.height(8.dp))
        SwitchRow("Keep screen on in MirrorFlow", null, p.keepScreenOn) { v -> hub.settings.update { it.copy(keepScreenOn = v) } }

        SectionLabel("Remembered TVs")
        if (p.known.isEmpty()) Hint("None yet.")
        p.known.forEach { k ->
            GlassCard(Modifier.fillMaxWidth(), padding = androidx.compose.foundation.layout.PaddingValues(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(k.name, style = MaterialTheme.typography.titleMedium, color = c.text)
                        Text("${k.host} · code ${Fingerprints.shortCode(k.fingerprint)}${if (k.deviceToken != null) " · trusted" else ""}", style = MaterialTheme.typography.bodyMedium, color = c.textDim)
                    }
                    SpectrumButton("Forget", { hub.settings.forget(k.fingerprint) }, secondary = true)
                }
            }
            Spacer(Modifier.height(8.dp))
        }
        Spacer(Modifier.height(4.dp))
        SpectrumButton("Disconnect all TVs", { hub.disconnectAll() }, Modifier.fillMaxWidth(), secondary = true)

        SectionLabel("Privacy")
        GlassCard(Modifier.fillMaxWidth()) {
            Hint("MirrorFlow has no accounts, no cloud servers, no analytics and no ads. Everything stays on your local network. Screen content is encrypted (TLS) between your phone and the TV and is never recorded. The camera is used only to read QR codes. Microphone permission is used only by Android's playback-capture API for phone audio during mirroring.")
        }
        val ctx = LocalContext.current
        val version = remember { runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "" }
        Hint("MirrorFlow $version · device ID ${p.deviceId.take(6)}…")
    }
}

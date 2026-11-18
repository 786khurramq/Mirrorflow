package com.mirrorflow.receiver.ui

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.Settings
import android.text.format.DateUtils
import android.text.format.Formatter
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.MaterialTheme
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mirrorflow.design.Flow
import com.mirrorflow.design.FlowBackground
import com.mirrorflow.design.FlowChip
import com.mirrorflow.design.GlassCard
import com.mirrorflow.design.LocalFlowColors
import com.mirrorflow.design.SectionLabel
import com.mirrorflow.design.SpectrumButton
import com.mirrorflow.design.StatusPill
import com.mirrorflow.design.StatusTone
import com.mirrorflow.protocol.Fingerprints
import com.mirrorflow.receiver.Decoders
import com.mirrorflow.receiver.ReceivedFiles
import com.mirrorflow.receiver.ReceiverHub
import com.mirrorflow.receiver.ReceiverSettings

@Composable
internal fun ManageScaffold(title: String, subtitle: String, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val c = LocalFlowColors.current
    val back = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { back.requestFocus() } }
    FlowBackground(animate = false) {
        Column(Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 28.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SpectrumButton("Back", onBack, Modifier.focusRequester(back), icon = Icons.AutoMirrored.Rounded.ArrowBack, secondary = true)
                Spacer(Modifier.width(20.dp))
                Column {
                    Text(title, style = MaterialTheme.typography.headlineLarge, color = c.text)
                    Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = c.textDim)
                }
            }
            Spacer(Modifier.height(18.dp))
            content()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun <T> ChoiceRow(label: String, options: List<Pair<String, T>>, selected: T, onSelect: (T) -> Unit) {
    val c = LocalFlowColors.current
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.width(260.dp), style = MaterialTheme.typography.titleMedium, color = c.text)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            options.forEach { (text, value) -> FlowChip(text, value == selected, { onSelect(value) }) }
        }
    }
}

@Composable
internal fun Toggle(label: String, value: Boolean, hint: String? = null, onChange: (Boolean) -> Unit) {
    ChoiceRow(label, listOf("On" to true, "Off" to false), value, onChange)
    if (hint != null) Text(hint, Modifier.padding(start = 260.dp, bottom = 4.dp), style = MaterialTheme.typography.bodyMedium, color = LocalFlowColors.current.textDim)
}

@Composable
fun SettingsScreen(hub: ReceiverHub, onBack: () -> Unit) {
    val s by hub.settings.values.collectAsStateWithLifecycle()
    val net by hub.net.collectAsStateWithLifecycle()
    val log by hub.log.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val c = LocalFlowColors.current
    fun set(block: (ReceiverSettings.Values) -> ReceiverSettings.Values) = hub.settings.update(block)
    var name by remember { mutableStateOf(s.receiverName) }

    ManageScaffold("Settings", "Quality limits apply to the next connection", onBack) {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(bottom = 40.dp)) {
            item {
                SectionLabel("Receiver")
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Receiver name", Modifier.width(260.dp), style = MaterialTheme.typography.titleMedium, color = c.text)
                    TvTextField(
                        name, { name = it.take(40) }, Modifier.width(420.dp),
                        onCommit = { set { it.copy(receiverName = name) }; hub.refreshPairing() },
                        onCancel = { name = s.receiverName },
                    )
                    Spacer(Modifier.width(12.dp))
                    SpectrumButton("Save", { set { it.copy(receiverName = name) }; hub.refreshPairing() }, secondary = true)
                }
            }
            item {
                SectionLabel("Mirroring quality (maximum the phone may send)")
                ChoiceRow("Resolution", listOf("720p" to 720, "1080p" to 1080, "1440p" to 1440, "2160p" to 2160), s.maxShortSide) { v -> set { it.copy(maxShortSide = v) } }
                Text("Live mirroring above 1080p depends on the phone's encoder and Wi-Fi; 4K is intended for media casting.",
                    Modifier.padding(start = 260.dp), style = MaterialTheme.typography.bodyMedium, color = c.textDim)
                ChoiceRow("Frame rate", listOf("30 fps" to 30, "60 fps" to 60), s.maxFps) { v -> set { it.copy(maxFps = v) } }
                ChoiceRow("Bandwidth", listOf("4 Mbps" to 4, "8 Mbps" to 8, "12 Mbps" to 12, "20 Mbps" to 20, "40 Mbps" to 40), s.maxBitrateMbps) { v -> set { it.copy(maxBitrateMbps = v) } }
                Toggle("Low-latency decoding", s.lowLatencyDecoder, "Uses the decoder's low-latency mode where available. Turn off if you see corruption.") { v -> set { it.copy(lowLatencyDecoder = v) } }
                Toggle("Play phone audio", s.audioEnabled) { v -> set { it.copy(audioEnabled = v) } }
                ChoiceRow("Default picture", listOf("Fit" to 0, "Fill" to 1, "Stretch" to 2), s.aspectMode) { v -> set { it.copy(aspectMode = v) } }
            }
            item { AirPlaySettingsSection(hub) }
            item {
                SectionLabel("Security & privacy")
                Toggle("Ask every time", s.alwaysAsk, "When off, devices you chose \"Always allow\" for connect without a prompt.") { v -> set { it.copy(alwaysAsk = v) } }
                Toggle("Privacy mode", s.privacyMode, "Hides the QR code and PIN until revealed, asks for every connection and turns off the browser portal.") { v -> set { it.copy(privacyMode = v) } }
                Toggle("Browser portal", s.portalEnabled, "Lets phones without the app send files by scanning the QR code with the camera.") { v -> set { it.copy(portalEnabled = v) } }
                Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    SpectrumButton("New PIN & QR now", { hub.credentials.rotateAll(); hub.refreshPairing() }, secondary = true)
                    SpectrumButton("Reset receiver identity", {
                        hub.disconnectAll(); hub.identity.regenerate(s.receiverName); hub.history.revokeAll(); hub.revokeResumeTokens()
                        hub.portal?.revokeAll(); hub.refreshPairing()
                        Toast.makeText(context, "New identity created. Restart the receiver to apply it to new connections; all devices must pair again.", Toast.LENGTH_LONG).show()
                    }, secondary = true)
                }
            }
            item {
                SectionLabel("Startup & idle")
                Toggle("Start receiver at boot", s.startOnBoot, "Keeps the receiver discoverable after a restart.") { v -> set { it.copy(startOnBoot = v) } }
                ChoiceRow("Screen saver", listOf("Off" to 0, "2 min" to 2, "5 min" to 5, "10 min" to 10), s.screensaverMinutes) { v -> set { it.copy(screensaverMinutes = v) } }
                val overlayOk = Build.VERSION.SDK_INT < 29 || Settings.canDrawOverlays(context)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Open automatically on request", Modifier.width(260.dp), style = MaterialTheme.typography.titleMedium, color = c.text)
                    if (overlayOk) StatusPill("Allowed", StatusTone.Good)
                    else SpectrumButton("Allow \"display over other apps\"", { openOverlaySettings(context) }, secondary = true)
                }
                if (!overlayOk) Text("Needed for MirrorFlow to come to the front when a phone connects while another app is open. " +
                    "If the TV has no such setting, run: adb shell appops set ${context.packageName} SYSTEM_ALERT_WINDOW allow",
                    Modifier.padding(start = 260.dp), style = MaterialTheme.typography.bodyMedium, color = c.textDim)
            }
            item {
                SectionLabel("Diagnostics")
                GlassCard {
                    DiagLine("Network", if (net.connected) "${net.transport} · ${net.ipv4}" else "Not connected")
                    DiagLine("VPN", if (net.vpn) "Active, may block local devices" else "None")
                    DiagLine("Control port (TLS)", "${hub.controlPort}")
                    DiagLine("Browser portal", if (hub.portal != null) "http://${net.ipv4 ?: "?"}:${hub.portalPort}" else "Off")
                    DiagLine("Security code", Fingerprints.shortCode(hub.identity.fingerprint))
                    DiagLine("Active connections", "${hub.sessionCount()}")
                    DiagLine("Device", "${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE}")
                    DiagLine("HEVC decoding", if (Decoders.supportsHevc()) "Hardware" else "Not available")
                }
                Spacer(Modifier.height(8.dp))
                GlassCard {
                    Text("Video decoders", style = MaterialTheme.typography.titleMedium, color = c.text)
                    Decoders.describe().take(14).forEach { Text(it, style = MaterialTheme.typography.bodyMedium, color = c.textDim) }
                }
                Spacer(Modifier.height(8.dp))
                GlassCard {
                    Text("Recent events", style = MaterialTheme.typography.titleMedium, color = c.text)
                    if (log.isEmpty()) Text("No events yet", color = c.textDim)
                    log.take(25).forEach { Text(it, style = MaterialTheme.typography.bodyMedium, color = c.textDim) }
                }
            }
        }
    }
}

/**
 * Text field for D-pad remotes. A plain Material text field grabs focus as soon as the remote lands on it and then
 * consumes Up/Down (cursor movement), trapping navigation. Here the field is a normal focusable control until the
 * user presses OK; only then does it become an editable text field with the keyboard. Done saves, Up/Down leaves
 * editing (keeping the text for Save), Back cancels the edit. Focus returns to the field afterwards.
 */
@Composable
internal fun TvTextField(value: String, onValueChange: (String) -> Unit, modifier: Modifier = Modifier, onCommit: () -> Unit, onCancel: () -> Unit) {
    val c = LocalFlowColors.current
    var editing by remember { mutableStateOf(false) }
    var restoreFocus by remember { mutableStateOf(false) }
    val displayFocus = remember { FocusRequester() }
    val editFocus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    fun leave(cancel: Boolean) {
        if (cancel) onCancel()
        keyboard?.hide()
        editing = false
        restoreFocus = true
    }
    val shape = RoundedCornerShape(6.dp)
    if (editing) {
        BackHandler { leave(cancel = true) }
        OutlinedTextField(
            value, onValueChange, singleLine = true,
            modifier = modifier.focusRequester(editFocus).onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (e.key) {
                    Key.DirectionUp, Key.DirectionDown -> { leave(cancel = false); true }
                    Key.Back, Key.Escape -> { leave(cancel = true); true }
                    else -> false
                }
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { onCommit(); leave(cancel = false) }),
            colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Flow.Cyan, unfocusedBorderColor = c.outline, focusedTextColor = c.text, unfocusedTextColor = c.text),
        )
        LaunchedEffect(Unit) { runCatching { editFocus.requestFocus() }; keyboard?.show() }
    } else {
        val source = remember { MutableInteractionSource() }
        val focused by source.collectIsFocusedAsState()
        Row(
            modifier.height(56.dp).focusRequester(displayFocus)
                .clip(shape)
                .background(if (focused) Flow.Cyan.copy(alpha = 0.10f) else Color.Transparent)
                .border(if (focused) 2.dp else 1.dp, if (focused) Flow.Cyan else c.outline, shape)
                .clickable(source, indication = null, role = Role.Button) { editing = true }
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(value, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = c.text, maxLines = 1)
            if (focused) Text("OK to edit", style = MaterialTheme.typography.labelMedium, color = Flow.Cyan)
        }
        LaunchedEffect(restoreFocus) { if (restoreFocus) { runCatching { displayFocus.requestFocus() }; restoreFocus = false } }
    }
}

@Composable
internal fun DiagLine(k: String, v: String) {
    val c = LocalFlowColors.current
    Row(Modifier.padding(vertical = 3.dp)) {
        Text(k, Modifier.width(240.dp), style = MaterialTheme.typography.bodyLarge, color = c.textDim)
        Text(v, style = MaterialTheme.typography.bodyLarge, color = c.text)
    }
}

private fun openOverlaySettings(context: Context) {
    val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }.onFailure {
        Toast.makeText(context, "This TV has no overlay settings screen. Use the adb command shown below.", Toast.LENGTH_LONG).show()
    }
}

@Composable
fun HistoryScreen(hub: ReceiverHub, onBack: () -> Unit) {
    val devices by hub.history.devices.collectAsStateWithLifecycle()
    val c = LocalFlowColors.current
    ManageScaffold("Connection history", "Trusted devices connect without a PIN. Revoke trust at any time.", onBack) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            SpectrumButton("Revoke all trust", { hub.history.revokeAll(); hub.revokeResumeTokens() }, secondary = true)
            SpectrumButton("Clear history", { hub.history.clear(); hub.revokeResumeTokens() }, secondary = true)
        }
        Spacer(Modifier.height(14.dp))
        if (devices.isEmpty()) Text("No devices have connected yet.", style = MaterialTheme.typography.bodyLarge, color = c.textDim)
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 40.dp)) {
            items(devices, key = { it.deviceId }) { d ->
                GlassCard(Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(d.name, style = MaterialTheme.typography.titleLarge, color = c.text)
                            Text("${platformLabel(d.platform)} · last ${DateUtils.getRelativeTimeSpanString(d.lastSeen)} · ${d.connections} connection(s) · ${d.lastResult}",
                                style = MaterialTheme.typography.bodyMedium, color = c.textDim)
                        }
                        if (d.trustedTokenHash != null) {
                            StatusPill("Trusted", StatusTone.Good)
                            Spacer(Modifier.width(12.dp))
                            SpectrumButton("Revoke", { hub.history.revoke(d.deviceId) }, secondary = true)
                            Spacer(Modifier.width(12.dp))
                        }
                        SpectrumButton("Forget", { hub.history.forget(d.deviceId) }, secondary = true)
                    }
                }
            }
        }
    }
}

@Composable
fun FilesScreen(hub: ReceiverHub, onBack: () -> Unit) {
    val items by hub.files.items.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val c = LocalFlowColors.current
    ManageScaffold("Received files", "Sent from phones and browsers. Stored only on this TV until you delete them.", onBack) {
        if (items.isNotEmpty()) SpectrumButton("Delete all", { hub.files.clear() }, secondary = true)
        Spacer(Modifier.height(14.dp))
        if (items.isEmpty()) Text("Nothing received yet. Use File Share in the app, or scan the QR code with a phone camera.",
            style = MaterialTheme.typography.bodyLarge, color = c.textDim)
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 40.dp)) {
            items(items, key = { it.id }) { f ->
                GlassCard(Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(f.name, style = MaterialTheme.typography.titleLarge, color = c.text, maxLines = 1)
                            Text("${Formatter.formatShortFileSize(context, f.size)} · ${f.mime} · from ${f.from} · ${DateUtils.getRelativeTimeSpanString(f.time)}",
                                style = MaterialTheme.typography.bodyMedium, color = c.textDim)
                        }
                        val media = f.mime.startsWith("image/") || f.mime.startsWith("video/") || f.mime.startsWith("audio/")
                        if (media) { SpectrumButton("Play", { hub.cast.playLocal(f) }); Spacer(Modifier.width(10.dp)) }
                        SpectrumButton("Save to Downloads", { saveToDownloads(context, hub, f) }, secondary = true)
                        Spacer(Modifier.width(10.dp))
                        SpectrumButton("Delete", { hub.files.delete(f.id) }, secondary = true)
                    }
                }
            }
        }
    }
}

private fun saveToDownloads(context: Context, hub: ReceiverHub, f: ReceivedFiles.Item) {
    if (Build.VERSION.SDK_INT < 29) { Toast.makeText(context, "Saving to Downloads needs Android 10 or newer.", Toast.LENGTH_LONG).show(); return }
    runCatching {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, f.name)
            put(MediaStore.Downloads.MIME_TYPE, f.mime)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)!!
        resolver.openOutputStream(uri)!!.use { out -> hub.files.file(f).inputStream().use { it.copyTo(out) } }
        values.clear(); values.put(MediaStore.Downloads.IS_PENDING, 0); resolver.update(uri, values, null, null)
    }.onSuccess { Toast.makeText(context, "Saved to Downloads", Toast.LENGTH_SHORT).show() }
        .onFailure { Toast.makeText(context, "Couldn't save: ${it.message}", Toast.LENGTH_LONG).show() }
}

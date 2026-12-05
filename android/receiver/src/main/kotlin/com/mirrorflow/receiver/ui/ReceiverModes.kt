package com.mirrorflow.receiver.ui

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mirrorflow.design.Flow
import com.mirrorflow.design.FlowBackground
import com.mirrorflow.design.FlowChip
import com.mirrorflow.design.GlassCard
import com.mirrorflow.design.LocalFlowColors
import com.mirrorflow.design.MirrorFlowLogo
import com.mirrorflow.design.SectionLabel
import com.mirrorflow.design.SpectrumButton
import com.mirrorflow.design.StatTile
import com.mirrorflow.design.StatusPill
import com.mirrorflow.design.StatusTone
import com.mirrorflow.receiver.Mode
import com.mirrorflow.receiver.ReceiverHub
import com.mirrorflow.receiver.ReceiverSettings
import com.mirrorflow.receiver.SessionSwitchRequest
import com.mirrorflow.receiver.ext.AirPlayExtension
import com.mirrorflow.receiver.ext.AirPlayUi
import com.mirrorflow.receiver.ext.ReceiverExtensions
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

// =================================================================================================
// Home screen cards
// =================================================================================================

private val noAirPlay: StateFlow<AirPlayUi> = MutableStateFlow(AirPlayUi())

/** Two compact cards under the QR code: AirPlay and Miracast. They open the detail screens. */
@Composable
fun ReceiverModeCards(hub: ReceiverHub, onOpen: (Screen) -> Unit, modifier: Modifier = Modifier) {
    val ext = ReceiverExtensions.airPlay
    val settings by hub.settings.values.collectAsStateWithLifecycle()
    val ap by (ext?.status ?: noAirPlay).collectAsStateWithLifecycle()
    val (apText, apTone) = when {
        ext == null -> "Not in this build" to StatusTone.Idle
        !settings.airplayEnabled -> "Off" to StatusTone.Idle
        ap.mirroring -> "Mirroring" to StatusTone.Active
        ap.audioOnly -> "Playing audio" to StatusTone.Active
        ap.state == AirPlayUi.State.Running -> "Ready" to StatusTone.Good
        ap.state == AirPlayUi.State.Starting -> "Starting…" to StatusTone.Active
        ap.state == AirPlayUi.State.Error -> "Error" to StatusTone.Bad
        else -> "Stopped" to StatusTone.Warn
    }
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        ModeCard("AirPlay", apText, apTone, Modifier.weight(1f)) { onOpen(Screen.AirPlay) }
        ModeCard("Miracast", "Not supported", StatusTone.Idle, Modifier.weight(1f)) { onOpen(Screen.Miracast) }
    }
}

@Composable
private fun ModeCard(title: String, status: String, tone: StatusTone, modifier: Modifier, onClick: () -> Unit) {
    val c = LocalFlowColors.current
    val color = when (tone) {
        StatusTone.Good -> Flow.Success; StatusTone.Warn -> Flow.Warning; StatusTone.Bad -> Flow.Danger
        StatusTone.Active -> Flow.Cyan; StatusTone.Idle -> c.textDim
    }
    GlassCard(modifier, onClick = onClick, padding = PaddingValues(horizontal = 14.dp, vertical = 8.dp), corner = 16.dp) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = c.text, maxLines = 1)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).clip(RoundedCornerShape(4.dp)).background(color))
            Spacer(Modifier.width(8.dp))
            Text(status, style = MaterialTheme.typography.labelMedium, color = color, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
    }
}

// =================================================================================================
// AirPlay detail screen + settings section
// =================================================================================================

@Composable
fun AirPlayScreen(hub: ReceiverHub, onBack: () -> Unit) {
    val ext = ReceiverExtensions.airPlay
    ManageScaffold("AirPlay", "Apple Screen Mirroring from iPhone and iPad, with no app needed on the iPhone", onBack) {
        if (ext == null) { AirPlayNotIncluded(); return@ManageScaffold }
        val ap by ext.status.collectAsStateWithLifecycle()
        val log by ext.log.collectAsStateWithLifecycle()
        val net by hub.net.collectAsStateWithLifecycle()
        val c = LocalFlowColors.current
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 40.dp)) {
            item { AirPlayStatusCard(hub, ext, ap) }
            item { AirPlaySettingsSection(hub) }
            item {
                SectionLabel("How to connect")
                GlassCard {
                    Text("1. Put the iPhone or iPad on the same network as this TV (not a guest network).", color = c.text)
                    Text("2. Open Control Centre → Screen Mirroring.", color = c.text)
                    Text("3. Choose \"${ap.name.ifBlank { hub.settings.current.receiverName }}\". Enter the PIN shown on the TV if asked.", color = c.text)
                    Text("Protected video (Apple TV app, Netflix and other DRM apps) shows black or refuses to mirror. Apple blocks it.",
                        style = MaterialTheme.typography.bodyMedium, color = c.textDim)
                }
            }
            item {
                SectionLabel("Diagnostics")
                GlassCard {
                    DiagLine("Network", if (net.connected) "${net.transport} · ${net.ipv4}" else "Not connected")
                    DiagLine("VPN", if (net.vpn) "Active, may block AirPlay discovery" else "None")
                    DiagLine("AirPlay port", if (ap.port > 0) "TCP ${ap.port} (+ dynamic UDP/TCP for streams)" else "—")
                    DiagLine("mDNS records", if (ap.advertised) "_airplay._tcp and _raop._tcp registered" else "Not advertised")
                    DiagLine("Connected devices", "${ap.connections}")
                    DiagLine("Decoders", ap.decoders.ifBlank { "—" })
                    DiagLine("Device", "${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} · ${Build.SUPPORTED_ABIS.firstOrNull()}")
                    Spacer(Modifier.height(8.dp))
                    DiscoverySelfTest(ap)
                    Spacer(Modifier.height(8.dp))
                    Text("If the TV doesn't appear on the iPhone: same subnet and Wi-Fi network? Turn off \"client/AP isolation\" and multicast filtering " +
                        "on the router, avoid guest networks, and turn off VPNs on both devices. Mesh systems sometimes need \"mDNS/Bonjour forwarding\".",
                        style = MaterialTheme.typography.bodyMedium, color = c.textDim)
                }
            }
            item {
                SectionLabel("AirPlay log")
                GlassCard {
                    if (log.isEmpty()) Text("No events yet", color = c.textDim)
                    log.take(40).forEach { Text(it, style = MaterialTheme.typography.bodyMedium, color = c.textDim) }
                }
            }
        }
    }
}

@Composable
private fun AirPlayNotIncluded() {
    val c = LocalFlowColors.current
    GlassCard {
        Text("AirPlay isn't included in this build", style = MaterialTheme.typography.titleLarge, color = c.text)
        Text("This is the \"standard\" MirrorFlow Receiver. Install the \"airplay\" build to use Apple Screen Mirroring. " +
            "It is a separate build because the AirPlay engine (UxPlay) is GPL-3.0 licensed.", color = c.textDim)
    }
}

@Composable
private fun AirPlayStatusCard(hub: ReceiverHub, ext: AirPlayExtension, ap: AirPlayUi) {
    val c = LocalFlowColors.current
    val settings by hub.settings.values.collectAsStateWithLifecycle()
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    GlassCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(ap.name.ifBlank { settings.airplayName.ifBlank { settings.receiverName } }, style = MaterialTheme.typography.headlineMedium, color = c.text)
                val detail = when {
                    !settings.airplayEnabled -> "AirPlay receiver is turned off"
                    ap.mirroring -> "Mirroring an Apple device · ${ap.videoWidth}×${ap.videoHeight}" + if (ap.audioCodec.isNotEmpty()) " · ${ap.audioCodec}" else ""
                    ap.audioOnly -> "Playing AirPlay audio · ${ap.audioCodec}"
                    ap.state == AirPlayUi.State.Running -> "Visible in Screen Mirroring on iPhone and iPad"
                    ap.state == AirPlayUi.State.Starting -> "Starting…"
                    ap.state == AirPlayUi.State.Error -> ap.error ?: "Error"
                    else -> "Stopped"
                }
                Text(detail, style = MaterialTheme.typography.bodyLarge, color = if (ap.state == AirPlayUi.State.Error) Flow.Danger else c.textDim)
            }
            val (t, tone) = when (ap.state) {
                AirPlayUi.State.Running -> (if (ap.active) "Connected" else "Ready") to (if (ap.active) StatusTone.Active else StatusTone.Good)
                AirPlayUi.State.Starting -> "Starting" to StatusTone.Active
                AirPlayUi.State.Error -> "Error" to StatusTone.Bad
                AirPlayUi.State.Stopped -> "Stopped" to StatusTone.Idle
            }
            StatusPill(t, tone, pulse = ap.state == AirPlayUi.State.Running && !ap.active)
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (!settings.airplayEnabled) {
                SpectrumButton("Turn on AirPlay", { hub.settings.update { it.copy(airplayEnabled = true) }; ext.start() }, Modifier.focusRequester(focus), icon = Icons.Rounded.PlayArrow)
            } else if (ap.state == AirPlayUi.State.Running || ap.state == AirPlayUi.State.Starting) {
                SpectrumButton("Stop receiver", { ext.stop() }, Modifier.focusRequester(focus), icon = Icons.Rounded.Stop, secondary = true)
                SpectrumButton(if (ap.active) "Disconnect device" else "Restart", { ext.restart() }, icon = Icons.Rounded.Refresh, secondary = true)
            } else {
                SpectrumButton("Start receiver", { ext.start() }, Modifier.focusRequester(focus), icon = Icons.Rounded.PlayArrow)
            }
        }
    }
}

/** AirPlay options. Shown on the AirPlay screen and as a section in Settings. */
@Composable
fun AirPlaySettingsSection(hub: ReceiverHub) {
    val ext = ReceiverExtensions.airPlay
    val s by hub.settings.values.collectAsStateWithLifecycle()
    val c = LocalFlowColors.current
    SectionLabel("AirPlay (Apple devices)")
    if (ext == null) { AirPlayNotIncluded(); return }
    // Settings that change what the server advertises need a restart; apply them immediately if it's running.
    fun setAndRestart(block: (ReceiverSettings.Values) -> ReceiverSettings.Values) { hub.settings.update(block); ext.restart() }
    Toggle("AirPlay receiver", s.airplayEnabled, "Lets iPhone and iPad find this TV under Screen Mirroring. Runs separately from MirrorFlow's own receiver.") { on ->
        hub.settings.update { it.copy(airplayEnabled = on) }
        if (on) ext.start() else ext.stop()
    }
    if (!s.airplayEnabled) return
    var name by remember { mutableStateOf(s.airplayName.ifBlank { s.receiverName }) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("AirPlay name", Modifier.width(260.dp), style = MaterialTheme.typography.titleMedium, color = c.text)
        TvTextField(name, { name = it.take(40) }, Modifier.width(420.dp),
            onCommit = { setAndRestart { it.copy(airplayName = name.trim()) } },
            onCancel = { name = s.airplayName.ifBlank { s.receiverName } })
        Spacer(Modifier.width(12.dp))
        SpectrumButton("Save", { setAndRestart { it.copy(airplayName = name.trim()) } }, secondary = true)
    }
    Toggle("Require PIN", s.airplayRequirePin, "The TV shows a 4-digit code the iPhone must enter before it can mirror.") { v -> setAndRestart { it.copy(airplayRequirePin = v) } }
    Toggle("Start automatically", s.airplayAutoStart, "Start AirPlay when MirrorFlow opens and when the TV boots.") { v -> hub.settings.update { it.copy(airplayAutoStart = v) } }
    ChoiceRow("Resolution", listOf("720p" to "1280x720", "1080p" to "1920x1080", "4K" to "3840x2160", "TV native" to "auto"), s.airplayResolution) { v -> setAndRestart { it.copy(airplayResolution = v) } }
    Text("The iPhone decides the final size within this limit. 1080p is the most reliable on MINIX and Shield; 4K is capped by the TV's decoder.",
        Modifier.padding(start = 260.dp), style = MaterialTheme.typography.bodyMedium, color = c.textDim)
    ChoiceRow("Frame rate", listOf("30 fps" to 30, "60 fps" to 60), s.airplayMaxFps) { v -> setAndRestart { it.copy(airplayMaxFps = v) } }
    ChoiceRow("HEVC (H.265)", listOf("Auto" to 0, "Off" to 1, "On" to 2), s.airplayHevc) { v -> setAndRestart { it.copy(airplayHevc = v) } }
    Toggle("AirPlay audio", s.airplayAudio, "Also accept music-only AirPlay (e.g. from Apple Music). Screen mirroring audio works either way.") { v -> setAndRestart { it.copy(airplayAudio = v) } }
}

/** Checks that this TV's own mDNS responder lists the AirPlay service (proves registration, not router multicast). */
@Composable
private fun DiscoverySelfTest(ap: AirPlayUi) {
    val context = LocalContext.current
    val c = LocalFlowColors.current
    var result by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    Row(verticalAlignment = Alignment.CenterVertically) {
        SpectrumButton("Test discovery", {
            result = "Searching for _airplay._tcp…"
            scope.launch { result = selfDiscover(context, ap.name) }
        }, secondary = true, enabled = ap.state == AirPlayUi.State.Running)
        Spacer(Modifier.width(14.dp))
        result?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = c.text) }
    }
}

private suspend fun selfDiscover(context: Context, name: String): String {
    val nsd = context.getSystemService(NsdManager::class.java)
    val found = mutableListOf<String>()
    val listener = object : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(t: String) {}
        override fun onDiscoveryStopped(t: String) {}
        override fun onStartDiscoveryFailed(t: String, e: Int) {}
        override fun onStopDiscoveryFailed(t: String, e: Int) {}
        override fun onServiceFound(i: NsdServiceInfo) { synchronized(found) { found += i.serviceName } }
        override fun onServiceLost(i: NsdServiceInfo) {}
    }
    runCatching { nsd.discoverServices("_airplay._tcp", NsdManager.PROTOCOL_DNS_SD, listener) }.onFailure { return "Discovery failed: ${it.message}" }
    delay(5000)
    runCatching { nsd.stopServiceDiscovery(listener) }
    val list = synchronized(found) { found.toList() }
    return when {
        list.any { it.equals(name, true) } -> "OK: \"$name\" is advertised" + if (list.size > 1) " (also found: ${(list - name).joinToString()})" else ""
        list.isNotEmpty() -> "Found other AirPlay receivers (${list.joinToString()}) but not \"$name\". Try Restart."
        else -> "Not found. mDNS may be blocked on this TV or network."
    }
}

// =================================================================================================
// AirPlay full-screen playback
// =================================================================================================

@Composable
fun AirPlayPlaybackScreen(hub: ReceiverHub, mode: Mode.AirPlay) {
    val ext = ReceiverExtensions.airPlay ?: return
    val settings by hub.settings.values.collectAsStateWithLifecycle()
    val ap by ext.status.collectAsStateWithLifecycle()
    var overlay by remember { mutableStateOf(true) }
    var poke by remember { mutableIntStateOf(0) }
    var stats by remember { mutableStateOf(ext.videoStats()) }
    val rootFocus = remember { FocusRequester() }
    val overlayFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { while (true) { stats = ext.videoStats(); delay(1000) } }
    // Focus moves into the overlay only when it opens. (Previously this effect was also keyed on every key press,
    // which pulled focus back to the first control and made Left/Right impossible.)
    LaunchedEffect(overlay) {
        if (overlay) { withFrameNanos { }; runCatching { overlayFocus.requestFocus() } } else runCatching { rootFocus.requestFocus() }
    }
    // Auto-hide after inactivity; any key press restarts the timer.
    LaunchedEffect(overlay, poke) { if (overlay) { delay(6000); overlay = false } }
    // Back hides the overlay; with the overlay hidden it shows it (never leaves or disconnects by surprise).
    BackHandler { if (overlay) overlay = false else { overlay = true; poke++ } }
    Box(
        Modifier.fillMaxSize().background(Color.Black).focusRequester(rootFocus).focusProperties { canFocus = !overlay }.focusable()
            .onKeyEvent { if (it.type == KeyEventType.KeyUp && !overlay) { overlay = true; poke++; true } else false },
    ) {
        if (mode.audioOnly && !ap.mirroring) {
            FlowBackground {
                Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.size(170.dp).clip(RoundedCornerShape(40.dp)).background(Flow.Spectrum), contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.MusicNote, null, tint = Color.White, modifier = Modifier.size(84.dp))
                    }
                    Spacer(Modifier.height(20.dp))
                    Text("AirPlay audio", style = MaterialTheme.typography.headlineMedium, color = Color.White)
                    Text(ap.audioCodec, style = MaterialTheme.typography.bodyLarge, color = Color.White.copy(0.6f))
                }
            }
        } else {
            ext.VideoSurface(Modifier.fillMaxSize(), settings.aspectMode)
        }
        AnimatedVisibility(overlay, enter = fadeIn(), exit = fadeOut()) {
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xCC060A18), Color.Transparent, Color.Transparent, Color(0xE6060A18))))
                .onKeyEvent { poke++; false }) {
                Row(Modifier.fillMaxWidth().padding(36.dp), verticalAlignment = Alignment.CenterVertically) {
                    MirrorFlowLogo(Modifier.size(36.dp))
                    Spacer(Modifier.size(14.dp))
                    Column {
                        Text("AirPlay · Apple device", color = Color.White, style = MaterialTheme.typography.titleLarge)
                        Text(if (mode.audioOnly && !ap.mirroring) "Audio" else "Screen Mirroring · ${ap.videoWidth}×${ap.videoHeight}" +
                            if (ap.audioCodec.isNotEmpty()) " · ${ap.audioCodec}" else "", color = Color.White.copy(0.65f), style = MaterialTheme.typography.bodyMedium)
                    }
                    Spacer(Modifier.weight(1f))
                    StatusPill("Live", StatusTone.Good, pulse = true)
                }
                Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(36.dp)) {
                    if (ap.mirroring) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        StatTile("Frame rate", "${stats.fps} fps")
                        StatTile("Bitrate", "%.1f Mbps".format(stats.bitrateBps / 1e6))
                        StatTile("Dropped", "${stats.dropped}")
                        StatTile("Decoder", stats.codec.ifBlank { "—" }.take(24))
                    }
                    Spacer(Modifier.height(16.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        listOf("Fit", "Fill", "Stretch").forEachIndexed { i, label ->
                            FlowChip(label, settings.aspectMode == i, { hub.settings.update { it.copy(aspectMode = i) }; poke++ },
                                if (i == 0) Modifier.focusRequester(overlayFocus) else Modifier)
                        }
                        Spacer(Modifier.weight(1f))
                        SpectrumButton("Disconnect", { ext.restart() }, icon = Icons.Rounded.Close, secondary = true)
                    }
                }
            }
        }
    }
}

/** Shows the AirPlay pairing PIN over whatever is on screen. */
@Composable
fun AirPlayPinOverlay() {
    val ext = ReceiverExtensions.airPlay ?: return
    val ap by ext.status.collectAsStateWithLifecycle()
    val pin = ap.pin ?: return
    Dialog(onDismissRequest = {}, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        GlassCard(Modifier.width(560.dp), padding = PaddingValues(32.dp)) {
            StatusPill("AirPlay", StatusTone.Active, pulse = true)
            Spacer(Modifier.height(14.dp))
            Text("Enter this code on your iPhone or iPad", style = MaterialTheme.typography.titleLarge, color = LocalFlowColors.current.text)
            Text(pin.chunked(1).joinToString(" "), style = MaterialTheme.typography.displayLarge.copy(fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold, letterSpacing = 8.sp, brush = Flow.Spectrum))
        }
    }
}

/** An Apple device wants the screen while a MirrorFlow session is showing. */
@Composable
fun SessionSwitchDialog(hub: ReceiverHub, req: SessionSwitchRequest) {
    val c = LocalFlowColors.current
    var left by remember(req.id) { mutableLongStateOf(ReceiverHub.APPROVAL_TIMEOUT_SEC.toLong()) }
    LaunchedEffect(req.id) { while (left > 0) { delay(1000); left-- } }
    val focus = remember { FocusRequester() }
    LaunchedEffect(req.id) { delay(150); runCatching { focus.requestFocus() } }
    Dialog(onDismissRequest = { hub.resolveSwitch(req.id, false) }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        GlassCard(Modifier.width(640.dp), padding = PaddingValues(32.dp)) {
            StatusPill("AirPlay request · ${left}s", StatusTone.Active, pulse = true)
            Spacer(Modifier.height(14.dp))
            Text("An Apple device wants to ${if (req.audioOnly) "play audio" else "mirror its screen"}",
                style = MaterialTheme.typography.headlineMedium, color = c.text)
            Text("Only one session can use the TV at a time. Switching ends the current MirrorFlow session.",
                style = MaterialTheme.typography.bodyLarge, color = c.textDim)
            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                SpectrumButton("Switch to AirPlay", { hub.resolveSwitch(req.id, true) }, Modifier.focusRequester(focus))
                SpectrumButton("Keep current", { hub.resolveSwitch(req.id, false) }, secondary = true)
            }
        }
    }
}

// =================================================================================================
// Miracast: feasibility report + on-device check (no receiver is implemented; see MIRACAST_FEASIBILITY.md)
// =================================================================================================

private data class MiracastCheck(val wifiDirect: Boolean, val wfdPermission: Boolean, val systemApp: Boolean)

private fun miracastCheck(context: Context) = MiracastCheck(
    wifiDirect = context.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT),
    // The platform's Wi-Fi Display configuration (WifiP2pManager.setWfdInfo) is guarded by this permission.
    wfdPermission = context.checkSelfPermission("android.permission.CONFIGURE_WIFI_DISPLAY") == PackageManager.PERMISSION_GRANTED,
    systemApp = (context.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0,
)

@Composable
fun MiracastScreen(hub: ReceiverHub, onBack: () -> Unit) {
    val context = LocalContext.current
    val c = LocalFlowColors.current
    val check = remember { miracastCheck(context) }
    ManageScaffold("Miracast", "Samsung Smart View / Android screen mirroring", onBack) {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 40.dp)) {
            item {
                GlassCard(Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Not available on this device", Modifier.weight(1f), style = MaterialTheme.typography.headlineMedium, color = c.text)
                        StatusPill(if (check.wfdPermission) "Permission present" else "Blocked by Android", if (check.wfdPermission) StatusTone.Warn else StatusTone.Idle)
                    }
                    Text("Samsung Smart View only lists TVs that announce themselves as a Wi-Fi Display (Miracast) receiver in Wi-Fi Direct discovery. " +
                        "Android lets only system apps signed by the device maker announce that (permission CONFIGURE_WIFI_DISPLAY). " +
                        "MirrorFlow is an installed app, so it cannot appear in Smart View without root or custom firmware. " +
                        "MirrorFlow will not fake this.", style = MaterialTheme.typography.bodyLarge, color = c.textDim)
                }
            }
            item {
                SectionLabel("This TV")
                GlassCard {
                    DiagLine("Device", "${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
                    DiagLine("Wi-Fi Direct", if (check.wifiDirect) "Supported by hardware" else "Not supported")
                    DiagLine("Wi-Fi Display permission", if (check.wfdPermission) "Granted" else "Not granted (system apps only)")
                    DiagLine("Installed as system app", if (check.systemApp) "Yes" else "No")
                    DiagLine("Verdict", if (check.wfdPermission && check.wifiDirect) "Platform access present, but a Miracast receiver is not implemented in this build"
                        else "A genuine Smart View receiver can't run as an app here")
                }
            }
            item {
                SectionLabel("What works instead with a Galaxy S24 Ultra")
                GlassCard {
                    Text("• MirrorFlow for Android: same Wi-Fi network, QR or PIN pairing, low latency, phone audio.", color = c.text)
                    Text("• Google Cast (NVIDIA Shield TV Pro has it built in): use the Google Home app → your Shield → Cast my screen.", color = c.text)
                    Text("• If your box's firmware includes its own Miracast receiver app from the manufacturer, use that app. MirrorFlow can't add one.", color = c.text)
                }
            }
        }
    }
}

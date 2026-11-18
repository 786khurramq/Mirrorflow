package com.mirrorflow.sender.ui

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.AttachFile
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.ScreenShare
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mirrorflow.design.Flow
import com.mirrorflow.design.FlowChip
import com.mirrorflow.design.GlassCard
import com.mirrorflow.design.LocalFlowColors
import com.mirrorflow.design.SectionLabel
import com.mirrorflow.design.SpectrumButton
import com.mirrorflow.design.StatTile
import com.mirrorflow.design.StatusPill
import com.mirrorflow.design.StatusTone
import com.mirrorflow.sender.ConnState
import com.mirrorflow.sender.FileUpload
import com.mirrorflow.sender.LocalMedia
import com.mirrorflow.sender.MirrorService
import com.mirrorflow.sender.QualityMode
import com.mirrorflow.sender.SenderHub
import com.mirrorflow.sender.describe

@Composable
fun MirrorScreen(hub: SenderHub, onBack: () -> Unit, go: (String) -> Unit) {
    val c = LocalFlowColors.current
    val context = LocalContext.current
    val mirror by hub.mirror.collectAsStateWithLifecycle()
    val conns by hub.connections.collectAsStateWithLifecycle()
    val prefs by hub.settings.values.collectAsStateWithLifecycle()
    val connected = conns.filter { it.state.collectAsStateWithLifecycle().value is ConnState.Connected }
    var selection by remember { mutableStateOf(connected.associate { it.key to it.mirrorEnabled }) }

    val projectionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK && r.data != null) MirrorService.start(context, r.resultCode, r.data!!, prefs.audio)
        else hub.setMirror { it.copy(error = "Screen capture was cancelled.") }
    }
    fun launchCapture() {
        hub.setMirror { it.copy(error = null) }
        projectionLauncher.launch(context.getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent())
    }
    val audioPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) hub.settings.update { it.copy(audio = false) }
        launchCapture()
    }
    val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) { if (Build.VERSION.SDK_INT >= 33) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS) }

    Page("Screen Mirror", onBack, subtitle = if (mirror.active) "Live" else "Show your phone's screen on the TV") {
        if (connected.isEmpty()) { NeedConnection(go); return@Page }

        SectionLabel("Mirror to")
        connected.forEach { conn ->
            GlassCard(Modifier.fillMaxWidth(), padding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(selection[conn.key] ?: conn.mirrorEnabled, { v ->
                        conn.mirrorEnabled = v; selection = selection + (conn.key to v)
                        if (v && mirror.active) hub.onConnectionReady(conn, resumed = false)
                    }, colors = CheckboxDefaults.colors(checkedColor = Flow.Blue))
                    Text(conn.welcome?.receiverName ?: conn.target.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, color = c.text)
                    val rx by conn.receiverStats.collectAsStateWithLifecycle()
                    if (mirror.active && rx != null) Text("%.0f fps · %.1f ms".format(rx!!.fps, rx!!.decodeMs), style = MaterialTheme.typography.labelMedium, color = c.textDim)
                }
            }
            Spacer(Modifier.height(8.dp))
        }

        Spacer(Modifier.height(6.dp))
        if (!mirror.active) {
            SpectrumButton("Start mirroring", {
                val needAudio = prefs.audio && Build.VERSION.SDK_INT >= 29 &&
                    ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
                if (needAudio) audioPermission.launch(Manifest.permission.RECORD_AUDIO) else launchCapture()
            }, Modifier.fillMaxWidth(), icon = Icons.Rounded.ScreenShare, large = true, enabled = connected.any { selection[it.key] ?: it.mirrorEnabled })
            Hint("Android will ask for permission to capture your screen. On Android 14+ you can share the entire screen or a single app.")
        } else {
            SpectrumButton("Stop mirroring", { MirrorService.stop(context) }, Modifier.fillMaxWidth(), icon = Icons.Rounded.Stop, large = true, secondary = true)
        }
        mirror.error?.let { Spacer(Modifier.height(8.dp)); Text(it, color = Flow.Danger, style = MaterialTheme.typography.bodyMedium) }

        if (mirror.active) {
            SectionLabel("Live stream")
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatTile("Resolution", "${mirror.width}×${mirror.height}", Modifier.weight(1f))
                StatTile("Frame rate", "%.0f fps".format(mirror.outFps), Modifier.weight(1f))
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatTile("Bitrate", "%.1f Mbps".format(mirror.bitrate / 1e6), Modifier.weight(1f))
                StatTile("Target", "%.1f Mbps".format(mirror.targetBitrate / 1e6), Modifier.weight(1f))
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatTile("Round trip", "${hub.worstRtt()} ms", Modifier.weight(1f))
                StatTile("Congestion", "${mirror.congestion}", Modifier.weight(1f))
            }
            Hint("${mirror.codec} · ${mirror.encoder} · audio: ${mirror.audio}")
        }

        SectionLabel("Quality")
        @OptIn(ExperimentalLayoutApi::class)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            QualityMode.entries.forEach { q -> FlowChip(q.label, prefs.quality == q, { hub.settings.update { it.copy(quality = q) } }) }
        }
        Hint(prefs.quality.detail + if (mirror.active) ". Applies the next time you start." else "")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Phone audio", style = MaterialTheme.typography.titleMedium, color = c.text)
                Hint(if (Build.VERSION.SDK_INT < 29) "Needs Android 10 or newer." else "Sends media and game audio. Apps that block capture (and phone calls) stay silent.")
            }
            Switch(prefs.audio && Build.VERSION.SDK_INT >= 29, { v -> hub.settings.update { it.copy(audio = v) } }, enabled = Build.VERSION.SDK_INT >= 29,
                colors = SwitchDefaults.colors(checkedTrackColor = Flow.Blue))
        }
        GlassCard(Modifier.fillMaxWidth()) {
            Text("Good to know", style = MaterialTheme.typography.titleMedium, color = c.text)
            Hint("• Rotate your phone and the TV follows.\n• Protected video apps (Netflix, Disney+ and others) show black: Android blocks capturing DRM content. Use the app's own cast button, or Media Cast for your own videos.\n• For videos stored on your phone, Media Cast gives better quality and battery life than mirroring.\n• Nothing is recorded or saved.")
        }
    }
}

@Composable
fun CastScreen(hub: SenderHub, onBack: () -> Unit, go: (String) -> Unit, shared: List<Uri>, onSharedConsumed: () -> Unit) {
    val c = LocalFlowColors.current
    val context = LocalContext.current
    val primary by hub.primary.collectAsStateWithLifecycle()
    val conns by hub.connections.collectAsStateWithLifecycle()
    val playlist = remember { mutableStateListOf<LocalMedia>() }
    var slideshow by remember { mutableStateOf(5) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(shared) { if (shared.isNotEmpty()) { playlist.addAll(shared.map { context.describe(it) }); onSharedConsumed() } }

    val pickVisual = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(50)) { uris -> playlist.addAll(uris.map { context.describe(it) }) }
    val pickDocs = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> playlist.addAll(uris.map { context.describe(it) }) }

    Page("Media Cast", onBack, subtitle = "The TV streams directly from your phone at full quality") {
        val conn = primary
        val state = conn?.state?.collectAsStateWithLifecycle()?.value
        if (conn == null || state !is ConnState.Connected) { NeedConnection(go); return@Page }
        val status by conn.castStatus.collectAsStateWithLifecycle()

        if (conns.size > 1) {
            SectionLabel("Cast to")
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                conns.filter { it.state.value is ConnState.Connected }.forEach { k -> FlowChip(k.welcome?.receiverName ?: k.target.name, k === conn, { hub.select(k) }) }
            }
        }

        status?.takeIf { it.state != "idle" }?.let { s ->
            SectionLabel("Now playing on ${conn.welcome?.receiverName}")
            GlassCard(Modifier.fillMaxWidth()) {
                Text(s.title, style = MaterialTheme.typography.titleMedium, color = c.text, maxLines = 1)
                Text("${s.state.replaceFirstChar { it.uppercase() }} · ${s.index + 1} of ${s.count}", style = MaterialTheme.typography.bodyMedium, color = c.textDim)
                s.error?.let { Text(it, color = Flow.Danger, style = MaterialTheme.typography.bodyMedium) }
                if (s.durationMs > 0) {
                    var dragging by remember { mutableStateOf<Float?>(null) }
                    Slider(dragging ?: (s.positionMs.toFloat() / s.durationMs), { dragging = it },
                        onValueChangeFinished = { dragging?.let { hub.castServer.command("seek", (it * s.durationMs).toDouble()) }; dragging = null },
                        colors = SliderDefaults.colors(thumbColor = Flow.Cyan, activeTrackColor = Flow.Blue))
                    Row { Text(fmtMs(s.positionMs), color = c.textDim, style = MaterialTheme.typography.labelMedium); Spacer(Modifier.weight(1f)); Text(fmtMs(s.durationMs), color = c.textDim, style = MaterialTheme.typography.labelMedium) }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                    IconButton({ hub.castServer.command("prev") }) { Icon(Icons.Rounded.SkipPrevious, "Previous", tint = c.text, modifier = Modifier.size(32.dp)) }
                    IconButton({ hub.castServer.command("toggle") }) { Icon(if (s.state == "playing") Icons.Rounded.Pause else Icons.Rounded.PlayArrow, "Play/pause", tint = Flow.Cyan, modifier = Modifier.size(44.dp)) }
                    IconButton({ hub.castServer.command("next") }) { Icon(Icons.Rounded.SkipNext, "Next", tint = c.text, modifier = Modifier.size(32.dp)) }
                    IconButton({ hub.castServer.stop() }) { Icon(Icons.Rounded.Stop, "Stop", tint = c.textDim, modifier = Modifier.size(30.dp)) }
                }
                var vol by remember { mutableFloatStateOf(s.volume) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.AutoMirrored.Rounded.VolumeUp, null, tint = c.textDim)
                    Slider(vol, { vol = it }, Modifier.weight(1f), onValueChangeFinished = { hub.castServer.command("volume", vol.toDouble()) },
                        colors = SliderDefaults.colors(thumbColor = Flow.Violet, activeTrackColor = Flow.Violet))
                }
                @OptIn(ExperimentalLayoutApi::class)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("Fit", "Fill", "Stretch").forEachIndexed { i, l -> FlowChip(l, false, { hub.castServer.command("fit", i.toDouble()) }) }
                }
            }
        }

        SectionLabel("Playlist")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SpectrumButton("Photos & videos", { pickVisual.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) }, Modifier.weight(1f), icon = Icons.Rounded.AddPhotoAlternate, secondary = true)
            SpectrumButton("Music", { pickDocs.launch(arrayOf("audio/*")) }, Modifier.weight(1f), icon = Icons.Rounded.LibraryMusic, secondary = true)
        }
        Spacer(Modifier.height(8.dp))
        SpectrumButton("Other media files", { pickDocs.launch(arrayOf("video/*", "audio/*", "image/*")) }, Modifier.fillMaxWidth(), icon = Icons.Rounded.AttachFile, secondary = true)
        Spacer(Modifier.height(10.dp))
        if (playlist.isEmpty()) Hint("Add photos, videos or music. Formats play if the TV can decode them (H.264, HEVC, VP9, AV1 on newer TVs, AAC, MP3, FLAC…), up to 4K where the TV and file support it.")
        playlist.forEachIndexed { i, m ->
            GlassCard(Modifier.fillMaxWidth(), onClick = { runCatching { hub.castServer.cast(conn, playlist.toList(), i, slideshow) }.onFailure { error = it.message } },
                padding = androidx.compose.foundation.layout.PaddingValues(horizontal = 14.dp, vertical = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(m.name, style = MaterialTheme.typography.bodyLarge, color = c.text, maxLines = 1)
                        Text("${m.mime} · ${if (m.size >= 0) Formatter.formatShortFileSize(context, m.size) else "?"}", style = MaterialTheme.typography.labelMedium, color = c.textDim)
                    }
                    IconButton({ playlist.removeAt(i) }) { Icon(Icons.Rounded.Close, "Remove", tint = c.textDim) }
                }
            }
            Spacer(Modifier.height(6.dp))
        }
        if (playlist.any { it.mime.startsWith("image/") }) {
            SectionLabel("Slideshow")
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(0 to "Off", 3 to "3 s", 5 to "5 s", 10 to "10 s").forEach { (v, l) -> FlowChip(l, slideshow == v, { slideshow = v; if (status != null) hub.castServer.command("slideshow", v.toDouble()) }) }
            }
        }
        Spacer(Modifier.height(12.dp))
        SpectrumButton("Cast to TV", {
            error = null
            runCatching { hub.castServer.cast(conn, playlist.toList(), 0, slideshow) }.onFailure { error = it.message }
        }, Modifier.fillMaxWidth(), large = true, enabled = playlist.isNotEmpty())
        error?.let { Text(it, color = Flow.Danger, style = MaterialTheme.typography.bodyMedium) }
        Hint("Keep MirrorFlow running while the TV plays. It streams from your phone. You can lock the screen.")
    }
}

private fun fmtMs(ms: Long): String { val s = ms / 1000; return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60) }

private class UploadItem(val media: LocalMedia) {
    var progress by mutableFloatStateOf(0f)
    var status by mutableStateOf("Waiting")
    var done by mutableStateOf(false)
    var job: FileUpload? = null
}

@Composable
fun FileShareScreen(hub: SenderHub, onBack: () -> Unit, go: (String) -> Unit, shared: List<Uri>, onSharedConsumed: () -> Unit) {
    val c = LocalFlowColors.current
    val context = LocalContext.current
    val primary by hub.primary.collectAsStateWithLifecycle()
    val uploads = remember { mutableStateListOf<UploadItem>() }
    var play by remember { mutableStateOf(true) }
    var running by remember { mutableStateOf(false) }

    fun runNext() {
        val conn = hub.primary.value ?: return
        val next = uploads.firstOrNull { !it.done && it.job == null } ?: run { running = false; return }
        running = true
        next.status = "Sending…"
        next.job = FileUpload(hub, conn, next.media, play && next.media.mime.let { it.startsWith("image/") || it.startsWith("video/") || it.startsWith("audio/") },
            onProgress = { sent, total -> next.progress = if (total > 0) sent.toFloat() / total else 0f; next.status = "${Formatter.formatShortFileSize(context, sent)} of ${Formatter.formatShortFileSize(context, total)}" },
            onDone = { err -> next.done = true; next.status = err ?: "Sent"; if (err == null) next.progress = 1f; android.os.Handler(android.os.Looper.getMainLooper()).post { runNext() } },
        ).also { it.start() }
    }
    LaunchedEffect(shared) { if (shared.isNotEmpty()) { uploads.addAll(shared.map { UploadItem(context.describe(it)) }); onSharedConsumed() } }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> uploads.addAll(uris.map { UploadItem(context.describe(it)) }) }

    Page("File Share", onBack, subtitle = "Send files to the TV over your local network") {
        val conn = primary
        val state = conn?.state?.collectAsStateWithLifecycle()?.value
        if (conn == null || state !is ConnState.Connected) { NeedConnection(go); return@Page }
        if (conn.welcome?.portalPort == 0) {
            GlassCard(Modifier.fillMaxWidth()) {
                Text("File sharing is off on this TV", style = MaterialTheme.typography.titleMedium, color = c.text)
                Hint("Turn on Browser portal (and turn off Privacy mode) in the receiver's Settings, then reconnect.")
            }
            return@Page
        }
        SpectrumButton("Choose files", { pick.launch(arrayOf("*/*")) }, Modifier.fillMaxWidth(), icon = Icons.Rounded.UploadFile, large = true)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Play media on the TV when it arrives", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = c.text)
            Switch(play, { play = it }, colors = SwitchDefaults.colors(checkedTrackColor = Flow.Blue))
        }
        Hint("Files are saved in the receiver's Received files list, where you can play, save to Downloads or delete them.")
        Spacer(Modifier.height(8.dp))
        uploads.forEach { u ->
            GlassCard(Modifier.fillMaxWidth(), padding = androidx.compose.foundation.layout.PaddingValues(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(u.media.name, style = MaterialTheme.typography.bodyLarge, color = c.text, maxLines = 1)
                        Text(u.status, style = MaterialTheme.typography.labelMedium, color = if (u.done && u.status != "Sent") Flow.Danger else c.textDim)
                    }
                    if (!u.done) IconButton({ if (u.job != null) u.job?.cancel() else { u.done = true; u.status = "Cancelled" } }) { Icon(Icons.Rounded.Close, "Cancel", tint = c.textDim) }
                    else if (u.status == "Sent") StatusPill("Sent", StatusTone.Good)
                }
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(progress = { u.progress }, Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)), color = Flow.Cyan, trackColor = c.surfaceHigh)
            }
            Spacer(Modifier.height(8.dp))
        }
        if (uploads.any { !it.done }) {
            Spacer(Modifier.height(6.dp))
            SpectrumButton(if (running) "Sending…" else "Send ${uploads.count { !it.done }} file(s)", { if (!running) runNext() }, Modifier.fillMaxWidth(), enabled = !running)
        }
    }
}

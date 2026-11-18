package com.mirrorflow.receiver.ui

import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.mirrorflow.design.Flow
import com.mirrorflow.design.FlowBackground
import com.mirrorflow.design.FlowChip
import com.mirrorflow.design.LocalFlowColors
import com.mirrorflow.design.MirrorFlowLogo
import com.mirrorflow.design.SpectrumButton
import com.mirrorflow.design.StatTile
import com.mirrorflow.design.StatusPill
import com.mirrorflow.design.StatusTone
import com.mirrorflow.receiver.Mode
import com.mirrorflow.receiver.ReceiverHub
import kotlinx.coroutines.delay

private val Scrim = Brush.verticalGradient(listOf(Color(0xCC060A18), Color.Transparent, Color.Transparent, Color(0xE6060A18)))

/** Full-screen live mirror. OK/any key shows the overlay; Back hides it, Back again keeps watching. */
@Composable
fun MirrorScreen(hub: ReceiverHub, mode: Mode.Mirroring) {
    val stats by hub.stats.collectAsStateWithLifecycle()
    val settings by hub.settings.values.collectAsStateWithLifecycle()
    var overlay by remember { mutableStateOf(true) }
    var poke by remember { mutableIntStateOf(0) }
    val rootFocus = remember { FocusRequester() }
    val overlayFocus = remember { FocusRequester() }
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
        VideoSurface(hub, stats.width, stats.height, stats.rotation, settings.aspectMode)
        if (stats.fps == 0f) {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(color = Flow.Cyan)
                Spacer(Modifier.height(16.dp))
                Text("Waiting for ${mode.deviceName}…", color = Color.White, style = MaterialTheme.typography.titleMedium)
                if (mode.platform == "ios") Text("Start the broadcast from Control Center on your iPhone or iPad.", color = Color.White.copy(0.6f), style = MaterialTheme.typography.bodyMedium)
            }
        }
        AnimatedVisibility(overlay, enter = fadeIn(), exit = fadeOut()) {
            Box(Modifier.fillMaxSize().background(Scrim).onKeyEvent { poke++; false }) {
                Row(Modifier.fillMaxWidth().padding(36.dp), verticalAlignment = Alignment.CenterVertically) {
                    MirrorFlowLogo(Modifier.size(36.dp))
                    Spacer(Modifier.size(14.dp))
                    Column {
                        Text(mode.deviceName, color = Color.White, style = MaterialTheme.typography.titleLarge)
                        Text("Screen mirroring · ${platformLabel(mode.platform)}" + if (stats.audio) " · audio on" else "", color = Color.White.copy(0.65f), style = MaterialTheme.typography.bodyMedium)
                    }
                    Spacer(Modifier.weight(1f))
                    StatusPill(if (stats.fps > 0) "Live" else "Connecting", if (stats.fps > 0) StatusTone.Good else StatusTone.Active, pulse = true)
                }
                Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(36.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        StatTile("Resolution", if (stats.width > 0) "${stats.width}×${stats.height}" else "—")
                        StatTile("Frame rate", "%.0f fps".format(stats.fps))
                        StatTile("Bitrate", if (stats.kbps > 1000) "%.1f Mbps".format(stats.kbps / 1000f) else "${stats.kbps} kbps")
                        StatTile("Decode", "%.1f ms".format(stats.decodeMs))
                        StatTile("Dropped", "${stats.dropped}")
                    }
                    Spacer(Modifier.height(16.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        listOf("Fit", "Fill", "Stretch").forEachIndexed { i, label ->
                            FlowChip(label, settings.aspectMode == i, { hub.settings.update { it.copy(aspectMode = i) }; poke++ },
                                if (i == 0) Modifier.focusRequester(overlayFocus) else Modifier)
                        }
                        Spacer(Modifier.weight(1f))
                        Text(stats.decoder, color = Color.White.copy(0.45f), style = MaterialTheme.typography.labelMedium)
                        Spacer(Modifier.size(16.dp))
                        SpectrumButton("Disconnect", { hub.disconnectActive() }, icon = Icons.Rounded.Close, secondary = true)
                    }
                }
            }
        }
    }
}

/** TextureView so we can rotate iOS/Android frames and apply Fit / Fill / Stretch without re-encoding. */
@Composable
private fun VideoSurface(hub: ReceiverHub, width: Int, height: Int, rotation: Int, aspect: Int) {
    var surface by remember { mutableStateOf<Surface?>(null) }
    DisposableEffect(Unit) { onDispose { hub.video.setSurface(null); surface?.release() } }
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            TextureView(ctx).apply {
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                        val s = Surface(st); surface = s; hub.video.setSurface(s)
                    }
                    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
                    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                        hub.video.setSurface(null); surface?.release(); surface = null; return true
                    }
                    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
                }
                addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ -> (v.tag as? Runnable)?.run() }
            }
        },
        update = { view ->
            val apply = Runnable { applyTransform(view, width, height, rotation, aspect) }
            view.tag = apply
            apply.run()
        },
    )
}

private fun applyTransform(view: TextureView, vw: Int, vh: Int, rotation: Int, aspect: Int) {
    val w = view.width.toFloat(); val h = view.height.toFloat()
    if (w == 0f || h == 0f || vw == 0 || vh == 0) return
    val rotated = rotation % 180 != 0
    val cw = if (rotated) vh.toFloat() else vw.toFloat()  // content size as displayed
    val ch = if (rotated) vw.toFloat() else vh.toFloat()
    val (dw, dh) = when (aspect) {
        1 -> maxOf(w / cw, h / ch).let { cw * it to ch * it }  // fill (crop)
        2 -> w to h                                            // stretch
        else -> minOf(w / cw, h / ch).let { cw * it to ch * it } // fit
    }
    // TextureView first stretches the buffer to the view; scale back to the target box, then rotate.
    val bw = if (rotated) dh else dw
    val bh = if (rotated) dw else dh
    val m = Matrix()
    m.setScale(bw / w, bh / h, w / 2, h / 2)
    m.postRotate(rotation.toFloat(), w / 2, h / 2)
    view.setTransform(m)
    view.invalidate()
}

@OptIn(UnstableApi::class)
@Composable
fun CastScreen(hub: ReceiverHub, mode: Mode.Casting) {
    val c = LocalFlowColors.current
    val state by hub.cast.state.collectAsStateWithLifecycle()
    var overlay by remember { mutableStateOf(true) }
    var poke by remember { mutableIntStateOf(0) }
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    val rootFocus = remember { FocusRequester() }
    val playFocus = remember { FocusRequester() }
    // Focus moves into the overlay only when it opens. (Previously this effect was also keyed on every key press,
    // which pulled focus back to the first control and made Left/Right impossible.)
    LaunchedEffect(overlay) {
        if (overlay) { withFrameNanos { }; runCatching { playFocus.requestFocus() } } else runCatching { rootFocus.requestFocus() }
    }
    // Auto-hide after inactivity; any key press restarts the timer.
    LaunchedEffect(overlay, poke) { if (overlay) { delay(5000); overlay = false } }
    LaunchedEffect(state.index, state.items) { while (true) { hub.cast.player?.let { position = it.currentPosition; duration = it.duration.coerceAtLeast(0) }; delay(500) } }
    BackHandler { if (overlay) hub.cast.command("stop", null) else { overlay = true; poke++ } }

    Box(
        Modifier.fillMaxSize().background(Color.Black).focusRequester(rootFocus).focusProperties { canFocus = !overlay }.focusable()
            .onKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown || overlay) return@onKeyEvent false
                when (e.key) {
                    Key.DirectionCenter, Key.Enter, Key.MediaPlayPause -> { hub.cast.command("toggle", null); true }
                    Key.DirectionLeft, Key.MediaRewind -> { if (state.isImage) hub.cast.command("prev", null) else hub.cast.command("seekBy", -10_000.0); true }
                    Key.DirectionRight, Key.MediaFastForward -> { if (state.isImage) hub.cast.command("next", null) else hub.cast.command("seekBy", 10_000.0); true }
                    Key.MediaNext -> { hub.cast.command("next", null); true }
                    Key.MediaPrevious -> { hub.cast.command("prev", null); true }
                    else -> { overlay = true; poke++; true }
                }
            },
    ) {
        val item = state.current
        when {
            item == null -> FlowBackground { }
            state.isImage -> AsyncImage(
                model = ImageRequest.Builder(LocalContext.current).data(item.url).crossfade(400).build(),
                contentDescription = item.title,
                contentScale = when (state.fit) { 1 -> ContentScale.Crop; 2 -> ContentScale.FillBounds; else -> ContentScale.Fit },
                modifier = Modifier.fillMaxSize(),
            )
            else -> {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx -> PlayerView(ctx).apply { useController = false; setShutterBackgroundColor(android.graphics.Color.BLACK); isFocusable = false } },
                    update = { pv ->
                        pv.player = hub.cast.player
                        pv.resizeMode = when (state.fit) { 1 -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM; 2 -> AspectRatioFrameLayout.RESIZE_MODE_FILL; else -> AspectRatioFrameLayout.RESIZE_MODE_FIT }
                    },
                )
                if (state.isAudio) FlowBackground {
                    Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.size(180.dp).clip(RoundedCornerShape(40.dp)).background(Flow.Spectrum), contentAlignment = Alignment.Center) {
                            Icon(Icons.Rounded.MusicNote, null, tint = Color.White, modifier = Modifier.size(90.dp))
                        }
                        Spacer(Modifier.height(24.dp))
                        Text(item.title, style = MaterialTheme.typography.headlineMedium, color = c.text)
                    }
                }
            }
        }
        if (state.buffering) CircularProgressIndicator(Modifier.align(Alignment.Center), color = Flow.Cyan)
        state.error?.let { err ->
            Text(err, Modifier.align(Alignment.Center).clip(RoundedCornerShape(16.dp)).background(Color(0xCC131C42)).padding(24.dp),
                color = Flow.Danger, style = MaterialTheme.typography.titleMedium)
        }

        AnimatedVisibility(overlay, enter = fadeIn(), exit = fadeOut()) {
            Box(Modifier.fillMaxSize().background(Scrim).onKeyEvent { poke++; false }) {
                Column(Modifier.padding(36.dp)) {
                    Text(item?.title ?: "Media Cast", color = Color.White, style = MaterialTheme.typography.titleLarge, maxLines = 1)
                    Text("From ${mode.deviceName} · ${state.index + 1} of ${state.items.size}", color = Color.White.copy(0.65f), style = MaterialTheme.typography.bodyMedium)
                }
                Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(36.dp)) {
                    if (!state.isImage && duration > 0) {
                        LinearProgressIndicator(progress = { (position.toFloat() / duration).coerceIn(0f, 1f) }, Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                            color = Flow.Cyan, trackColor = Color.White.copy(0.15f))
                        Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                            Text(fmt(position), color = Color.White.copy(0.7f), style = MaterialTheme.typography.labelMedium)
                            Spacer(Modifier.weight(1f))
                            Text(fmt(duration), color = Color.White.copy(0.7f), style = MaterialTheme.typography.labelMedium)
                        }
                        Spacer(Modifier.height(12.dp))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        SpectrumButton("", { hub.cast.command("prev", null); poke++ }, icon = Icons.Rounded.SkipPrevious, secondary = true)
                        SpectrumButton(if (state.playing) "Pause" else "Play", { hub.cast.command("toggle", null); poke++ }, Modifier.focusRequester(playFocus),
                            icon = if (state.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow)
                        SpectrumButton("", { hub.cast.command("next", null); poke++ }, icon = Icons.Rounded.SkipNext, secondary = true)
                        Spacer(Modifier.size(12.dp))
                        listOf("Fit", "Fill", "Stretch").forEachIndexed { i, label -> FlowChip(label, state.fit == i, { hub.cast.command("fit", i.toDouble()); poke++ }) }
                        Spacer(Modifier.weight(1f))
                        SpectrumButton("Stop", { hub.cast.command("stop", null) }, icon = Icons.Rounded.Close, secondary = true)
                    }
                }
            }
        }
    }
}

private fun fmt(ms: Long): String { val s = ms / 1000; return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60) }

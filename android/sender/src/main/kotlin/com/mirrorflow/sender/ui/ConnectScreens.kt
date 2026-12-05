package com.mirrorflow.sender.ui

import android.Manifest
import android.content.pm.PackageManager
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.FolderShared
import androidx.compose.material.icons.rounded.HourglassTop
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.ScreenShare
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.mirrorflow.design.Flow
import com.mirrorflow.design.GlassCard
import com.mirrorflow.design.LocalFlowColors
import com.mirrorflow.design.SectionLabel
import com.mirrorflow.design.SpectrumButton
import com.mirrorflow.design.StatusPill
import com.mirrorflow.design.StatusTone
import com.mirrorflow.design.Wordmark
import com.mirrorflow.protocol.Fingerprints
import com.mirrorflow.protocol.PairingInfo
import com.mirrorflow.protocol.Wire
import com.mirrorflow.sender.ConnState
import com.mirrorflow.sender.ReceiverConnection
import com.mirrorflow.sender.SenderHub
import com.mirrorflow.sender.Target
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

@Composable
fun HomeScreen(hub: SenderHub, go: (String) -> Unit) {
    val c = LocalFlowColors.current
    val conns by hub.connections.collectAsStateWithLifecycle()
    val primary by hub.primary.collectAsStateWithLifecycle()
    val found by hub.discovery.found.collectAsStateWithLifecycle()
    val mirror by hub.mirror.collectAsStateWithLifecycle()
    DisposableEffect(Unit) { hub.discovery.start(); onDispose { hub.discovery.stop() } }
    val live = conns.count { it.state.value is ConnState.Connected }

    Page("", null) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Wordmark(logoSize = 36.dp)
            Spacer(Modifier.weight(1f))
            when {
                mirror.active -> StatusPill("Mirroring", StatusTone.Active, pulse = true)
                live > 0 -> StatusPill("$live TV connected", StatusTone.Good)
                else -> StatusPill("Not connected", StatusTone.Idle)
            }
        }
        Spacer(Modifier.height(22.dp))
        GlassCard(Modifier.fillMaxWidth(), padding = androidx.compose.foundation.layout.PaddingValues(22.dp)) {
            Text("Mirror or cast to your TV", style = MaterialTheme.typography.headlineMedium, color = c.text)
            Hint("Works on your local network. No account, no cloud.")
            Spacer(Modifier.height(12.dp))
            SpectrumButton("Connect to TV", { go(Routes.NEARBY) }, Modifier.fillMaxWidth(), icon = Icons.Rounded.Tv, large = true)
            Spacer(Modifier.height(10.dp))
            SpectrumButton("Scan QR code", { go(Routes.SCAN) }, Modifier.fillMaxWidth(), icon = Icons.Rounded.QrCodeScanner, secondary = true)
        }
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            IconTile(Icons.Rounded.ScreenShare, "Screen Mirror", if (mirror.active) "Live now" else "Show your screen", Modifier.weight(1f)) { go(Routes.MIRROR) }
            IconTile(Icons.Rounded.Cast, "Media Cast", "Photos, video, music", Modifier.weight(1f)) { go(Routes.CAST) }
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            IconTile(Icons.Rounded.FolderShared, "File Share", "Send any file", Modifier.weight(1f)) { go(Routes.FILES) }
            IconTile(Icons.Rounded.Tune, "Quality", hub.settings.current.quality.label, Modifier.weight(1f)) { go(Routes.QUALITY) }
        }

        if (conns.isNotEmpty()) {
            SectionLabel("Your TVs")
            conns.forEach { conn ->
                ConnectionCard(conn, conn === primary, onSelect = { hub.select(conn) }, onClose = { hub.dismiss(conn) })
                Spacer(Modifier.height(8.dp))
            }
        }
        val others = found.filter { f -> conns.none { it.target.host == f.host && it.target.port == f.port } }
        SectionLabel("Nearby")
        if (others.isEmpty()) Hint("Looking for MirrorFlow receivers on this network…")
        others.forEach { r ->
            GlassCard(Modifier.fillMaxWidth(), onClick = {
                hub.pendingTarget = Target(r.name, r.host, r.port, r.fingerprint); go(Routes.CONNECT)
            }, padding = androidx.compose.foundation.layout.PaddingValues(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Tv, null, tint = Flow.Violet, modifier = Modifier.size(26.dp))
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(r.name, style = MaterialTheme.typography.titleMedium, color = c.text)
                        Text(listOfNotNull(r.model, r.host).joinToString(" · ") + if (hub.settings.known(r.fingerprint)?.deviceToken != null) " · trusted" else "",
                            style = MaterialTheme.typography.bodyMedium, color = c.textDim)
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SpectrumButton("Diagnostics", { go(Routes.DIAGNOSTICS) }, Modifier.weight(1f), icon = Icons.Rounded.NetworkCheck, secondary = true)
            SpectrumButton("Settings", { go(Routes.SETTINGS) }, Modifier.weight(1f), icon = Icons.Rounded.Settings, secondary = true)
        }
    }
}

@Composable
fun NearbyScreen(hub: SenderHub, onBack: () -> Unit, onPick: () -> Unit) {
    val c = LocalFlowColors.current
    val found by hub.discovery.found.collectAsStateWithLifecycle()
    val status by hub.discovery.status.collectAsStateWithLifecycle()
    val prefs by hub.settings.values.collectAsStateWithLifecycle()
    DisposableEffect(Unit) { hub.discovery.start(); onDispose { hub.discovery.stop() } }
    var host by remember { mutableStateOf("") }

    Page("Nearby receivers", onBack, subtitle = "Same Wi-Fi or Ethernet network as your phone") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StatusPill(if (status == "Searching") "Searching" else status, if (status == "Searching") StatusTone.Active else StatusTone.Warn, pulse = status == "Searching")
            Spacer(Modifier.weight(1f))
            IconButton({ hub.discovery.refresh() }) { Icon(Icons.Rounded.Refresh, "Refresh", tint = c.text) }
        }
        Spacer(Modifier.height(8.dp))
        found.forEach { r ->
            val known = hub.settings.known(r.fingerprint)
            GlassCard(Modifier.fillMaxWidth(), onClick = { hub.pendingTarget = Target(r.name, r.host, r.port, r.fingerprint); onPick() }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Tv, null, tint = Flow.Cyan, modifier = Modifier.size(30.dp))
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(r.name, style = MaterialTheme.typography.titleMedium, color = c.text)
                        Text("${r.model ?: "Receiver"} · ${r.host}", style = MaterialTheme.typography.bodyMedium, color = c.textDim)
                    }
                    if (known?.deviceToken != null) StatusPill("Trusted", StatusTone.Good)
                }
            }
            Spacer(Modifier.height(10.dp))
        }
        if (found.isEmpty()) {
            GlassCard(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = Flow.Cyan)
                    Spacer(Modifier.width(12.dp))
                    Text("Searching…", style = MaterialTheme.typography.titleMedium, color = c.text)
                }
                Hint("Open MirrorFlow Receiver on the TV. If nothing appears after a few seconds, your router may block discovery. Use the QR code or the TV's IP address below.")
            }
        }
        val remembered = prefs.known.filter { k -> found.none { it.fingerprint == k.fingerprint } }
        if (remembered.isNotEmpty()) {
            SectionLabel("Previously connected")
            remembered.forEach { k ->
                GlassCard(Modifier.fillMaxWidth(), onClick = { hub.pendingTarget = Target(k.name, k.host, k.port, k.fingerprint); onPick() }) {
                    Text(k.name, style = MaterialTheme.typography.titleMedium, color = c.text)
                    Text("${k.host} · last address", style = MaterialTheme.typography.bodyMedium, color = c.textDim)
                }
                Spacer(Modifier.height(8.dp))
            }
        }
        SectionLabel("Connect by IP address")
        GlassCard(Modifier.fillMaxWidth()) {
            OutlinedTextField(
                host, { host = it.trim() }, label = { Text("TV address, e.g. 192.168.1.40") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth(), colors = fieldColors(),
            )
            Hint("The address is shown on the TV under the receiver name.")
            SpectrumButton("Continue", {
                val h = host.substringBefore(':'); val p = host.substringAfter(':', "").toIntOrNull() ?: Wire.DEFAULT_CONTROL_PORT
                hub.pendingTarget = Target(h, h, p, null); onPick()
            }, Modifier.fillMaxWidth(), enabled = host.isNotBlank())
        }
    }
}

@Composable
fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = Flow.Cyan, unfocusedBorderColor = LocalFlowColors.current.outline,
    focusedTextColor = LocalFlowColors.current.text, unfocusedTextColor = LocalFlowColors.current.text,
    focusedLabelColor = Flow.Cyan, unfocusedLabelColor = LocalFlowColors.current.textDim,
)

@Composable
fun ScanScreen(hub: SenderHub, onBack: () -> Unit, onPaired: () -> Unit, onManual: () -> Unit) {
    val context = LocalContext.current
    val c = LocalFlowColors.current
    var granted by remember { mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    var denied by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it; denied = !it }
    LaunchedEffect(Unit) { if (!granted) launcher.launch(Manifest.permission.CAMERA) }

    Page("Scan QR code", onBack, subtitle = "Point your camera at the code on the TV. Pinch or use the zoom buttons if it's far away", scroll = true) {
        if (granted) {
            Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(28.dp)).border(2.dp, Flow.Spectrum, RoundedCornerShape(28.dp))) {
                QrCamera { text ->
                    val info = PairingInfo.parse(text)
                    when {
                        info == null -> { error = "That isn't a MirrorFlow code."; false }
                        info.isExpired() -> { error = "This code has expired. The TV shows a fresh one; scan again."; false }
                        else -> {
                            hub.pendingTarget = Target(info.name, info.host, info.port, info.fingerprint, info.sessionId, info.token)
                            onPaired(); true
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            error?.let { Text(it, color = Flow.Warning, style = MaterialTheme.typography.bodyMedium) }
            Hint("The code is only valid for a few minutes and only once. The TV also asks you to accept the connection.")
        } else {
            GlassCard(Modifier.fillMaxWidth()) {
                Text(if (denied) "Camera access is off" else "Camera permission needed", style = MaterialTheme.typography.titleMedium, color = c.text)
                Hint("MirrorFlow uses the camera only to read the TV's QR code. You can connect without it: pick the TV from Nearby, or type its IP address and enter the PIN shown on screen.")
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    SpectrumButton("Allow camera", { launcher.launch(Manifest.permission.CAMERA) })
                    SpectrumButton("Connect without camera", onManual, secondary = true)
                }
            }
        }
    }
}

/**
 * CameraX preview + ZXing QR decoding on the luminance plane. [onCode] returns true to stop scanning.
 * Zoom: pinch on the preview, drag the slider, or tap 1x/2x/4x. Tap the preview to focus there.
 * Starts at 2x (clamped to what the camera supports) so a TV across the room is readable without walking up to it.
 */
@Composable
private fun QrCamera(onCode: (String) -> Boolean) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val executor = remember { Executors.newSingleThreadExecutor() }
    var done by remember { mutableStateOf(false) }
    val main = remember { android.os.Handler(android.os.Looper.getMainLooper()) }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var previewView by remember { mutableStateOf<PreviewView?>(null) }
    var minZoom by remember { mutableFloatStateOf(1f) }
    var maxZoom by remember { mutableFloatStateOf(1f) }
    var zoom by remember { mutableFloatStateOf(1f) }
    fun applyZoom(z: Float) {
        val cam = camera ?: return
        val clamped = z.coerceIn(minZoom, maxZoom)
        zoom = clamped
        cam.cameraControl.setZoomRatio(clamped)
    }
    DisposableEffect(Unit) { onDispose { executor.shutdown(); runCatching { ProcessCameraProvider.getInstance(context).get().unbindAll() } } }
    Box(Modifier.fillMaxSize()) {
        AndroidView(modifier = Modifier.fillMaxSize(), factory = { ctx ->
            val view = PreviewView(ctx).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
            previewView = view
            val future = ProcessCameraProvider.getInstance(ctx)
            future.addListener({
                val provider = future.get()
                val preview = Preview.Builder().build().also { it.surfaceProvider = view.surfaceProvider }
                val reader = MultiFormatReader().apply { setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE), DecodeHintType.TRY_HARDER to true)) }
                // Full HD analysis frames: the pairing code is dense, and more pixels per module means it decodes from further away.
                val selector = ResolutionSelector.Builder()
                    .setResolutionStrategy(ResolutionStrategy(Size(1920, 1080), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
                    .build()
                val analysis = ImageAnalysis.Builder().setResolutionSelector(selector)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                analysis.setAnalyzer(executor) { image ->
                    try {
                        if (done) return@setAnalyzer
                        val plane = image.planes[0]
                        val buf = plane.buffer; val bytes = ByteArray(buf.remaining()); buf.get(bytes)
                        val source = PlanarYUVLuminanceSource(bytes, plane.rowStride, image.height, 0, 0, image.width, image.height, false)
                        val text = runCatching { reader.decodeWithState(BinaryBitmap(HybridBinarizer(source))).text }.getOrNull()
                        reader.reset()
                        if (text != null) main.post { if (!done && onCode(text)) done = true }
                    } finally { image.close() }
                }
                runCatching {
                    provider.unbindAll()
                    val cam = provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                    camera = cam
                    val zs = cam.cameraInfo.zoomState.value
                    minZoom = zs?.minZoomRatio ?: 1f
                    maxZoom = zs?.maxZoomRatio ?: 1f
                    applyZoom(2f)
                }
            }, ContextCompat.getMainExecutor(ctx))
            view
        })
        // Gesture layer: two-finger pinch zooms; a single tap focuses. One-finger drags pass through so the page still scrolls.
        Box(Modifier.fillMaxSize()
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        if (event.changes.count { it.pressed } >= 2) {
                            val factor = event.calculateZoom()
                            if (factor != 1f) applyZoom(zoom * factor)
                            event.changes.forEach { it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            }
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    val cam = camera ?: return@detectTapGestures
                    val v = previewView ?: return@detectTapGestures
                    val point = v.meteringPointFactory.createPoint(offset.x, offset.y)
                    runCatching { cam.cameraControl.startFocusAndMetering(FocusMeteringAction.Builder(point).build()) }
                }
            })
        if (camera != null && maxZoom > minZoom) {
            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.45f))
                .padding(horizontal = 14.dp, vertical = 6.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    listOf(1f, 2f, 4f).filter { it in minZoom..maxZoom || it == 1f }.forEach { z ->
                        val selected = kotlin.math.abs(zoom - z) < 0.05f
                        Box(Modifier.clip(RoundedCornerShape(50))
                            .background(if (selected) Flow.Cyan else androidx.compose.ui.graphics.Color.White.copy(alpha = 0.18f))
                            .clickable { applyZoom(z) }
                            .padding(horizontal = 12.dp, vertical = 6.dp)) {
                            Text("${z.toInt()}x", color = if (selected) androidx.compose.ui.graphics.Color.Black else androidx.compose.ui.graphics.Color.White, style = MaterialTheme.typography.labelLarge)
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    Text(String.format(java.util.Locale.UK, "%.1fx", zoom), color = androidx.compose.ui.graphics.Color.White, style = MaterialTheme.typography.labelLarge)
                }
                Slider(value = zoom, onValueChange = { applyZoom(it) }, valueRange = minZoom..maxZoom,
                    colors = SliderDefaults.colors(thumbColor = Flow.Cyan, activeTrackColor = Flow.Cyan))
            }
        }
    }
}

/** Pairing + connection progress for the target chosen on the previous screen. */
@Composable
fun ConnectScreen(hub: SenderHub, onBack: () -> Unit, onDone: (String) -> Unit) {
    val c = LocalFlowColors.current
    val target = remember { hub.pendingTarget }
    if (target == null) { LaunchedEffect(Unit) { onBack() }; return }
    val scope = rememberCoroutineScope()
    var fingerprint by remember { mutableStateOf(target.fingerprint) }
    var probeError by remember { mutableStateOf<String?>(null) }
    var pin by remember { mutableStateOf("") }
    var conn by remember { mutableStateOf<ReceiverConnection?>(null) }
    val known = hub.settings.known(fingerprint)
    val autoConnect = target.qrToken != null || known?.deviceToken != null

    LaunchedEffect(Unit) {
        if (autoConnect) conn = hub.connect(target, "mirror")
        else if (fingerprint == null) {
            val r = withContext(Dispatchers.IO) { ReceiverConnection.probeFingerprint(target.host, target.port) }
            r.onSuccess { fingerprint = it }.onFailure { probeError = "Couldn't reach ${target.host}:${target.port}. Is MirrorFlow Receiver open on the TV, and are both devices on the same network?" }
        }
    }
    val state = conn?.state?.collectAsStateWithLifecycle()?.value
    // A trusted device that the TV has revoked falls back to PIN pairing.
    // QR codes are single-use, so any failure after an automatic attempt falls back to PIN pairing.
    val needPin = !autoConnect || (state is ConnState.Failed && state.code != "identity")

    Page(target.name, onBack, subtitle = "${target.host}:${target.port}") {
        GlassCard(Modifier.fillMaxWidth(), padding = androidx.compose.foundation.layout.PaddingValues(22.dp)) {
            when (state) {
                is ConnState.Connected -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.CheckCircle, null, tint = Flow.Success, modifier = Modifier.size(32.dp))
                        Spacer(Modifier.width(12.dp))
                        Text("Connected to ${state.welcome.receiverName}", style = MaterialTheme.typography.titleLarge, color = c.text)
                    }
                    Hint(if (state.welcome.deviceToken != null || known?.deviceToken != null) "This TV trusts your phone. Next time you can connect without a PIN." else "Connected for this session.")
                    Spacer(Modifier.height(12.dp))
                    SpectrumButton("Mirror my screen", { onDone(Routes.MIRROR) }, Modifier.fillMaxWidth(), icon = Icons.Rounded.ScreenShare, large = true)
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        SpectrumButton("Media Cast", { onDone(Routes.CAST) }, Modifier.weight(1f), icon = Icons.Rounded.Cast, secondary = true)
                        SpectrumButton("Send files", { onDone(Routes.FILES) }, Modifier.weight(1f), icon = Icons.Rounded.FolderShared, secondary = true)
                    }
                }
                is ConnState.AwaitingApproval -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.HourglassTop, null, tint = Flow.Cyan, modifier = Modifier.size(30.dp))
                        Spacer(Modifier.width(12.dp))
                        Text("Accept on your TV", style = MaterialTheme.typography.titleLarge, color = c.text)
                    }
                    Hint("Use the TV remote to choose Allow or Always allow within ${state.timeoutSec} seconds.")
                }
                ConnState.Connecting, is ConnState.Reconnecting -> Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(26.dp), color = Flow.Cyan)
                    Spacer(Modifier.width(14.dp))
                    Text("Connecting securely…", style = MaterialTheme.typography.titleMedium, color = c.text)
                }
                else -> {
                    if (state is ConnState.Failed) { Text(state.message, color = Flow.Danger, style = MaterialTheme.typography.bodyLarge); Spacer(Modifier.height(10.dp)) }
                    if (probeError != null) { Text(probeError!!, color = Flow.Danger, style = MaterialTheme.typography.bodyLarge); Spacer(Modifier.height(10.dp)) }
                    if (needPin && probeError == null) {
                        if (fingerprint == null) Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = Flow.Cyan); Spacer(Modifier.width(12.dp)); Text("Contacting TV…", color = c.text)
                        } else {
                            Text("Check the security code", style = MaterialTheme.typography.titleMedium, color = c.text)
                            Text(Fingerprints.shortCode(fingerprint!!), style = MaterialTheme.typography.headlineLarge.copy(fontFamily = FontFamily.Monospace, brush = Flow.Spectrum))
                            Hint("It must match the security code under the PIN on the TV. If it doesn't, stop: another device may be impersonating your TV.")
                            Spacer(Modifier.height(10.dp))
                            OutlinedTextField(pin, { v -> pin = v.filter(Char::isDigit).take(6) }, label = { Text("PIN shown on the TV") }, singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword), modifier = Modifier.fillMaxWidth(),
                                textStyle = MaterialTheme.typography.headlineMedium.copy(letterSpacing = 8.sp, textAlign = TextAlign.Center), colors = fieldColors())
                            Spacer(Modifier.height(12.dp))
                            SpectrumButton("Connect", {
                                conn?.let { hub.dismiss(it) }
                                conn = hub.connect(target.copy(fingerprint = fingerprint, qrSession = null, qrToken = null), "mirror", pin)
                            }, Modifier.fillMaxWidth(), enabled = pin.length == 6, large = true)
                        }
                    } else if (state is ConnState.Failed) {
                        SpectrumButton("Try again", { scope.launch { conn?.let { hub.dismiss(it) }; conn = hub.connect(target, "mirror") } }, Modifier.fillMaxWidth())
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Hint("Connections are encrypted with TLS and pinned to this TV's identity. Nothing leaves your local network.")
    }
}

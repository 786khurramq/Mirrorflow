package com.mirrorflow.receiver.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.mirrorflow.design.Flow
import com.mirrorflow.design.FlowBackground
import com.mirrorflow.design.GlassCard
import com.mirrorflow.design.LocalFlowColors
import com.mirrorflow.design.MirrorFlowLogo
import com.mirrorflow.design.SpectrumButton
import com.mirrorflow.design.StatusPill
import com.mirrorflow.design.StatusTone
import com.mirrorflow.design.Wordmark
import com.mirrorflow.receiver.ApprovalRequest
import com.mirrorflow.receiver.Decision
import com.mirrorflow.receiver.ReceiverHub
import com.mirrorflow.receiver.PortalStatus
import kotlinx.coroutines.delay
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

@Composable
fun HomeScreen(hub: ReceiverHub, onNavigate: (Screen) -> Unit, onExit: () -> Unit) {
    val c = LocalFlowColors.current
    val pairing by hub.pairing.collectAsStateWithLifecycle()
    val net by hub.net.collectAsStateWithLifecycle()
    val settings by hub.settings.values.collectAsStateWithLifecycle()
    val serverError by hub.serverError.collectAsStateWithLifecycle()
    val portal by hub.portalStatus.collectAsStateWithLifecycle()
    // Rebuild the QR when the portal is switched on/off so it never points at a portal that refuses browsers.
    LaunchedEffect(settings.portalEnabled, settings.privacyMode) { hub.refreshPairing() }
    var revealUntil by remember { mutableLongStateOf(0L) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(1000) } }
    val hidden = settings.privacyMode && now > revealUntil
    val firstFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { firstFocus.requestFocus() } }

    FlowBackground {
        Column(Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 24.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Wordmark(logoSize = 44.dp)
                Spacer(Modifier.weight(1f))
                when {
                    serverError != null -> StatusPill("Receiver error", StatusTone.Bad)
                    !net.connected -> StatusPill("No network", StatusTone.Bad)
                    else -> StatusPill("Ready to connect", StatusTone.Good, pulse = true)
                }
            }
            Spacer(Modifier.height(12.dp))
            // Everything below must fit a 960x540 dp TV screen (1080p at xhdpi, also 4K at xxxhdpi), with room for the buttons.
            Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                Column(Modifier.weight(1.15f).fillMaxHeight()) {
                    Text(settings.receiverName, style = MaterialTheme.typography.displayMedium, color = c.text, maxLines = 1)
                    Spacer(Modifier.height(6.dp))
                    val netText = when {
                        !net.connected -> "Not connected to a network. Connect this device to Wi-Fi or Ethernet."
                        else -> "${net.transport} · ${net.ipv4}" + if (net.vpn) " · VPN on, may block phones" else ""
                    }
                    Text(netText, style = MaterialTheme.typography.bodyMedium, color = if (net.vpn || !net.connected) Flow.Warning else c.textDim,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    serverError?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = Flow.Danger, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    Spacer(Modifier.height(12.dp))

                    GlassCard(padding = androidx.compose.foundation.layout.PaddingValues(horizontal = 24.dp, vertical = 10.dp)) {
                        Text("PAIRING PIN", style = MaterialTheme.typography.labelMedium, color = c.textDim)
                        val p = pairing
                        val locked = p != null && p.lockedUntil * 1000 > now
                        Text(
                            when { hidden -> "• • •  • • •"; locked -> "Locked"; p == null -> "------"; else -> p.pin.chunked(3).joinToString("  ") },
                            style = MaterialTheme.typography.displayMedium.copy(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, letterSpacing = 6.sp, brush = Flow.Spectrum),
                        )
                        Text("Security code  ${p?.securityCode ?: ""}", style = MaterialTheme.typography.bodyMedium, color = c.textDim)
                    }
                    Spacer(Modifier.height(12.dp))
                    Instruction(1, "Open MirrorFlow on your phone, on this network.")
                    Instruction(2, "Scan this QR code, or use Nearby and the PIN.")
                    Instruction(3, "Accept the request here with your remote.")
                }
                BoxWithConstraints(Modifier.weight(0.85f).fillMaxHeight()) {
                // The QR takes whatever height is left after the captions and mode cards (max 230 dp).
                val qrSize = (maxHeight - 170.dp).coerceIn(140.dp, 230.dp)
                Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                    val p = pairing
                    Box(
                        Modifier.size(qrSize).clip(RoundedCornerShape(22.dp)).background(Color.White).padding(12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        when {
                            hidden -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                MirrorFlowLogo(Modifier.size(72.dp))
                                Text("Privacy mode", color = Color(0xFF0B1230), style = MaterialTheme.typography.titleMedium)
                                Text("Codes hidden", color = Color(0xFF59618A), style = MaterialTheme.typography.bodyMedium)
                            }
                            p == null || p.uri.isEmpty() -> Text("Waiting for network…", color = Color(0xFF0B1230))
                            else -> QrImage(p.uri)
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    val secs = ((pairing?.expiresAt ?: 0) - now / 1000).coerceAtLeast(0)
                    Text(if (hidden) "Reveal codes to pair a new device" else "Scan with MirrorFlow · refreshes in ${secs / 60}:${"%02d".format(secs % 60)}",
                        style = MaterialTheme.typography.bodyMedium, color = c.textDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    // Browser portal state: the manual address (log in with the PIN) or why the browser can't be used.
                    if (!hidden) when (val ps = portal) {
                        is PortalStatus.Ready -> if (settings.portalEnabled && !settings.privacyMode)
                            Text("Browser: ${ps.url.removePrefix("http://")} + PIN", style = MaterialTheme.typography.bodyMedium, color = Flow.Cyan, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        else Text("Browser portal is off in Settings", style = MaterialTheme.typography.bodyMedium, color = Flow.Warning, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        is PortalStatus.Checking -> Text("Starting browser portal…", style = MaterialTheme.typography.bodyMedium, color = c.textDim, maxLines = 1)
                        is PortalStatus.Unavailable -> Text("Browser upload unavailable: ${ps.reason}",
                            style = MaterialTheme.typography.bodyMedium, color = Flow.Warning, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    Spacer(Modifier.weight(1f))
                    // Optional receiver modes (AirPlay / Miracast). Additions only; the pairing UI above is unchanged.
                    ReceiverModeCards(hub, onOpen = onNavigate, modifier = Modifier.fillMaxWidth())
                }
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                if (settings.privacyMode) {
                    SpectrumButton(if (hidden) "Show codes" else "Hide codes", { revealUntil = if (hidden) now + 60_000 else 0 },
                        Modifier.focusRequester(firstFocus), icon = if (hidden) Icons.Rounded.Visibility else Icons.Rounded.VisibilityOff)
                }
                SpectrumButton("Received files", { onNavigate(Screen.Files) }, if (settings.privacyMode) Modifier else Modifier.focusRequester(firstFocus), icon = Icons.Rounded.Folder, secondary = true)
                SpectrumButton("History", { onNavigate(Screen.History) }, icon = Icons.Rounded.History, secondary = true)
                SpectrumButton("Settings", { onNavigate(Screen.Settings) }, icon = Icons.Rounded.Settings, secondary = true)
                SpectrumButton("New code", { hub.credentials.rotateAll(); hub.refreshPairing(); hub.checkPortal() }, icon = Icons.Rounded.Refresh, secondary = true)
                Spacer(Modifier.weight(1f))
                SpectrumButton("Exit", onExit, icon = Icons.Rounded.PowerSettingsNew, secondary = true)
            }
        }
    }
}

@Composable
private fun Instruction(n: Int, text: String) {
    val c = LocalFlowColors.current
    Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(26.dp).clip(RoundedCornerShape(9.dp)).background(Flow.Spectrum), contentAlignment = Alignment.Center) {
            Text("$n", color = Color.White, style = MaterialTheme.typography.labelLarge)
        }
        Spacer(Modifier.width(14.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = c.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun QrImage(text: String, modifier: Modifier = Modifier.fillMaxSize()) {
    val bitmap: ImageBitmap = remember(text) { qrBitmap(text) }
    Image(bitmap, "Pairing QR code", modifier, filterQuality = FilterQuality.None)
}

fun qrBitmap(text: String): ImageBitmap {
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0,
        mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 1))
    val w = matrix.width; val h = matrix.height
    val pixels = IntArray(w * h) { i -> if (matrix.get(i % w, i / w)) 0xFF0B1230.toInt() else 0xFFFFFFFF.toInt() }
    return android.graphics.Bitmap.createBitmap(pixels, w, h, android.graphics.Bitmap.Config.ARGB_8888).asImageBitmap()
}

@Composable
fun ApprovalDialog(hub: ReceiverHub, req: ApprovalRequest) {
    val c = LocalFlowColors.current
    var left by remember(req.id) { mutableLongStateOf(ReceiverHub.APPROVAL_TIMEOUT_SEC.toLong()) }
    LaunchedEffect(req.id) { while (left > 0) { delay(1000); left-- } }
    val focus = remember { FocusRequester() }
    LaunchedEffect(req.id) { delay(150); runCatching { focus.requestFocus() } }
    val action = when {
        req.viaPortal -> "send files from a web browser"
        req.purpose == "cast" -> "cast media"
        req.purpose == "mirror" -> "mirror its screen"
        else -> "connect"
    }
    Dialog(onDismissRequest = { hub.decide(req.id, Decision.Deny) }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        GlassCard(Modifier.width(620.dp), padding = androidx.compose.foundation.layout.PaddingValues(32.dp)) {
            StatusPill("Connection request · ${left}s", StatusTone.Active, pulse = true)
            Spacer(Modifier.height(16.dp))
            Text(req.deviceName, style = MaterialTheme.typography.headlineLarge, color = c.text)
            Text("wants to $action", style = MaterialTheme.typography.titleMedium, color = c.textDim)
            Spacer(Modifier.height(8.dp))
            Text("${platformLabel(req.platform)} · ${req.address}", style = MaterialTheme.typography.bodyMedium, color = c.textDim)
            if (req.replacesActive) Text("This will end the current session.", style = MaterialTheme.typography.bodyMedium, color = Flow.Warning)
            Spacer(Modifier.height(24.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                SpectrumButton("Allow", { hub.decide(req.id, Decision.AllowOnce) }, Modifier.focusRequester(focus))
                if (!req.viaPortal) SpectrumButton("Always allow", { hub.decide(req.id, Decision.AlwaysAllow) }, secondary = true)
                SpectrumButton("Decline", { hub.decide(req.id, Decision.Deny) }, secondary = true)
            }
        }
    }
}

fun platformLabel(p: String) = when (p) { "android" -> "Android"; "ios" -> "iPhone / iPad"; "browser" -> "Web browser"; else -> p }

/** Low-power idle screen: dark, with the mark drifting slowly to avoid burn-in. Any key returns. */
@Composable
fun ScreenSaver(hub: ReceiverHub) {
    val name by hub.settings.values.collectAsStateWithLifecycle()
    val t by rememberInfiniteTransition(label = "saver").animateFloat(0f, 6.2831855f, infiniteRepeatable(tween(90_000, easing = LinearEasing)), label = "t")
    BoxWithConstraints(Modifier.fillMaxSize().background(Color(0xFF02040B))) {
        val dx = (maxWidth.value * 0.3f * cos(t)).roundToInt()
        val dy = (maxHeight.value * 0.25f * sin(t * 1.3f)).roundToInt()
        Column(Modifier.align(Alignment.Center).offset { IntOffset((dx * density).roundToInt(), (dy * density).roundToInt()) },
            horizontalAlignment = Alignment.CenterHorizontally) {
            MirrorFlowLogo(Modifier.size(84.dp))
            Spacer(Modifier.height(12.dp))
            Text(name.receiverName, color = Color.White.copy(alpha = 0.5f), style = MaterialTheme.typography.titleMedium)
            Text("Ready · press any button", color = Color.White.copy(alpha = 0.3f), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

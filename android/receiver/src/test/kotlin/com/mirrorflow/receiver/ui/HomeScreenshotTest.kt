package com.mirrorflow.receiver.ui

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mirrorflow.design.MirrorFlowTheme
import com.mirrorflow.receiver.NetState
import com.mirrorflow.receiver.PortalStatus
import com.mirrorflow.receiver.ReceiverApp
import com.mirrorflow.receiver.ReceiverHub
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Renders the TV home screen at a 1080p TV's layout size (960x540 dp, xhdpi = 1920x1080 px) in the worst-case
 * state seen on a MINIX U8K Ultra (VPN active, long name, portal warning) and saves a PNG for visual review.
 * Output: build/screenshots/home-*.png
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-xhdpi")
class HomeScreenshotTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val hub get() = ApplicationProvider.getApplicationContext<ReceiverApp>().hub

    @Suppress("UNCHECKED_CAST")
    private fun <T> flow(name: String) = ReceiverHub::class.java.getDeclaredField(name).apply { isAccessible = true }.get(hub) as MutableStateFlow<T>

    private fun shoot(file: String) {
        rule.mainClock.autoAdvance = false
        rule.setContent { MirrorFlowTheme(dark = true, tenFoot = true) { HomeScreen(hub, onNavigate = {}, onExit = {}) } }
        rule.mainClock.advanceTimeBy(2000)
        // Draw the window directly (captureToImage waits for a redraw that a paused test clock never delivers).
        val view = rule.activity.window.decorView
        val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { view.draw(android.graphics.Canvas(bmp)) }
        File("build/screenshots").mkdirs()
        File("build/screenshots/$file").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun vpnAndPortalWarning() {
        hub.settings.update { it.copy(receiverName = "U8K-ULTRA") }
        flow<NetState>("_net").value = NetState(true, "Ethernet", "192.168.0.107", vpn = true)
        flow<PortalStatus>("_portalStatus").value = PortalStatus.Unavailable("The portal isn't answering at 192.168.0.107:47801 (ConnectException).")
        hub.refreshPairing()
        shoot("home-vpn-warning.png")
    }

    @Test fun normal() {
        hub.settings.update { it.copy(receiverName = "Living Room TV") }
        flow<NetState>("_net").value = NetState(true, "Wi-Fi", "192.168.0.107", vpn = false)
        flow<PortalStatus>("_portalStatus").value = PortalStatus.Ready("http://192.168.0.107:47801")
        hub.refreshPairing()
        shoot("home-normal.png")
    }
}

package com.mirrorflow.receiver.ui

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mirrorflow.design.MirrorFlowTheme
import com.mirrorflow.receiver.Mode
import com.mirrorflow.receiver.ReceiverHub
import com.mirrorflow.receiver.ReceiverService
import com.mirrorflow.receiver.hub
import kotlinx.coroutines.delay

enum class Screen { Home, Settings, History, Files, AirPlay, Miracast }

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ReceiverService.start(this)
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        setContent {
            MirrorFlowTheme(dark = true, tenFoot = true) {
                ReceiverRoot(hub, onExit = {
                    ReceiverService.stop(this)
                    com.mirrorflow.receiver.ext.ReceiverExtensions.airPlay?.stop()
                    finishAndRemoveTask()
                })
            }
        }
    }

    override fun onResume() { super.onResume(); hub.activityVisible = true; hub.refreshNetwork() }
    override fun onPause() { hub.activityVisible = false; super.onPause() }
}

@Composable
fun ReceiverRoot(hub: ReceiverHub, onExit: () -> Unit) {
    val mode by hub.mode.collectAsStateWithLifecycle()
    val approval by hub.approval.collectAsStateWithLifecycle()
    val settings by hub.settings.values.collectAsStateWithLifecycle()
    var screen by remember { mutableStateOf(Screen.Home) }
    var lastInput by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var saver by remember { mutableStateOf(false) }

    // Keep the TV awake while showing a stream.
    LocalView.current.keepScreenOn = mode != Mode.Home || approval != null

    LaunchedEffect(settings.screensaverMinutes, mode, screen, approval) {
        saver = false
        while (true) {
            delay(5_000)
            val idleMs = System.currentTimeMillis() - lastInput
            val minutes = settings.screensaverMinutes
            if (minutes > 0 && mode == Mode.Home && approval == null && idleMs > minutes * 60_000L) saver = true
        }
    }
    LaunchedEffect(approval) { if (approval != null) { saver = false; lastInput = System.currentTimeMillis() } }

    BackHandler(enabled = mode == Mode.Home && screen != Screen.Home) { screen = Screen.Home }

    Box(
        Modifier.fillMaxSize().onPreviewKeyEvent {
            lastInput = System.currentTimeMillis()
            if (saver) { saver = false; true } else false
        },
    ) {
        AnimatedContent(targetState = mode to screen, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "root") { (m, s) ->
            when (m) {
                is Mode.Mirroring -> MirrorScreen(hub, m)
                is Mode.Casting -> CastScreen(hub, m)
                is Mode.AirPlay -> AirPlayPlaybackScreen(hub, m)
                Mode.Home -> when (s) {
                    Screen.Home -> HomeScreen(hub, onNavigate = { screen = it }, onExit = onExit)
                    Screen.Settings -> SettingsScreen(hub, onBack = { screen = Screen.Home })
                    Screen.History -> HistoryScreen(hub, onBack = { screen = Screen.Home })
                    Screen.Files -> FilesScreen(hub, onBack = { screen = Screen.Home })
                    Screen.AirPlay -> AirPlayScreen(hub, onBack = { screen = Screen.Home })
                    Screen.Miracast -> MiracastScreen(hub, onBack = { screen = Screen.Home })
                }
            }
        }
        if (saver) ScreenSaver(hub)
        approval?.let { ApprovalDialog(hub, it) }
        val switchReq by hub.switchRequest.collectAsStateWithLifecycle()
        switchReq?.let { SessionSwitchDialog(hub, it) }
        AirPlayPinOverlay()
    }
}

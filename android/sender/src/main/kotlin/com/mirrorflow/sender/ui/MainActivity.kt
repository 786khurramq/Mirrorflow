package com.mirrorflow.sender.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalView
import androidx.core.content.IntentCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.mirrorflow.design.MirrorFlowTheme
import com.mirrorflow.sender.hub

object Routes {
    const val HOME = "home"; const val NEARBY = "nearby"; const val SCAN = "scan"; const val CONNECT = "connect"
    const val MIRROR = "mirror"; const val CAST = "cast"; const val FILES = "files"; const val QUALITY = "quality"
    const val DIAGNOSTICS = "diagnostics"; const val SETTINGS = "settings"
}

class MainActivity : ComponentActivity() {
    /** Media shared into MirrorFlow from another app (Gallery, Files, …). */
    val sharedUris = mutableStateOf<List<Uri>>(emptyList())

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        handleShare(intent)
        setContent {
            val prefs by hub.settings.values.collectAsStateWithLifecycle()
            val dark = when (prefs.theme) { "light" -> false; "system" -> isSystemInDarkTheme(); else -> true }
            LocalView.current.keepScreenOn = prefs.keepScreenOn
            MirrorFlowTheme(dark = dark) { App(this) }
        }
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); handleShare(intent) }

    private fun handleShare(intent: Intent?) {
        intent ?: return
        val uris = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java) ?: emptyList()
            else -> emptyList()
        }
        if (uris.isNotEmpty()) sharedUris.value = uris
    }
}

@Composable
fun App(activity: MainActivity) {
    val nav = rememberNavController()
    val hub = activity.hub
    val shared by activity.sharedUris
    LaunchedEffect(shared) {
        if (shared.isNotEmpty()) {
            val allMedia = shared.all { (activity.contentResolver.getType(it) ?: "").let { t -> t.startsWith("image/") || t.startsWith("video/") || t.startsWith("audio/") } }
            nav.navigate(if (allMedia) Routes.CAST else Routes.FILES) { launchSingleTop = true }
        }
    }
    fun go(route: String) = nav.navigate(route) { launchSingleTop = true }
    val back: () -> Unit = { if (!nav.popBackStack()) activity.finish() }

    NavHost(
        nav, Routes.HOME,
        enterTransition = { fadeIn() + slideInHorizontally { it / 8 } },
        exitTransition = { fadeOut() },
        popEnterTransition = { fadeIn() },
        popExitTransition = { fadeOut() + slideOutHorizontally { it / 8 } },
    ) {
        composable(Routes.HOME) { HomeScreen(hub, ::go) }
        composable(Routes.NEARBY) { NearbyScreen(hub, back) { nav.navigate(Routes.CONNECT) } }
        composable(Routes.SCAN) {
            ScanScreen(hub, back, onPaired = { nav.navigate(Routes.CONNECT) { popUpTo(Routes.SCAN) { inclusive = true } } }, onManual = { nav.navigate(Routes.NEARBY) { popUpTo(Routes.SCAN) { inclusive = true } } })
        }
        composable(Routes.CONNECT) {
            ConnectScreen(hub, back, onDone = { route -> nav.navigate(route) { popUpTo(Routes.HOME) } })
        }
        composable(Routes.MIRROR) { MirrorScreen(hub, back, ::go) }
        composable(Routes.CAST) { CastScreen(hub, back, ::go, shared) { activity.sharedUris.value = emptyList() } }
        composable(Routes.FILES) { FileShareScreen(hub, back, ::go, shared) { activity.sharedUris.value = emptyList() } }
        composable(Routes.QUALITY) { QualityScreen(hub, back) }
        composable(Routes.DIAGNOSTICS) { DiagnosticsScreen(hub, back) }
        composable(Routes.SETTINGS) { SettingsScreen(hub, back) }
    }
}

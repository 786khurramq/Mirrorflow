/*
 * MirrorFlow receiver — AirPlay flavour glue. Copyright (C) 2026 MirrorFlow contributors.
 * Licensed under GPL-3.0 because this flavour links the GPL-3.0 AirPlay module (see android/airplay/LICENSE).
 */
package com.mirrorflow.receiver.ext

import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.viewinterop.AndroidView
import com.mirrorflow.airplay.AirPlay
import com.mirrorflow.airplay.AirPlayConfig
import com.mirrorflow.airplay.AirPlayEngine
import com.mirrorflow.airplay.AirPlayService
import com.mirrorflow.airplay.AirPlayState
import com.mirrorflow.receiver.R
import com.mirrorflow.receiver.ReceiverApp
import com.mirrorflow.receiver.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** "airplay" flavour: installs the AirPlay receiver mode. */
object ExtensionsInstaller {
    fun install(app: ReceiverApp) {
        AirPlay.notificationIcon = R.drawable.ic_logo
        AirPlay.launchActivity = MainActivity::class.java
        AirPlay.configProvider = {
            val s = app.hub.settings.current
            AirPlayConfig(
                name = s.airplayName.ifBlank { s.receiverName },
                requirePin = s.airplayRequirePin,
                resolution = s.airplayResolution,
                maxFps = s.airplayMaxFps,
                hevc = when (s.airplayHevc) { 1 -> false; 2 -> true; else -> null },
                audioReceiver = s.airplayAudio,
            )
        }
        val engine = AirPlay.engine(app)
        engine.onSessionChanged = { active, audioOnly -> app.hub.onAirPlaySession(active, audioOnly) }
        ReceiverExtensions.airPlay = AirPlayExtensionImpl(app, engine)
    }
}

private class AirPlayExtensionImpl(private val app: ReceiverApp, private val engine: AirPlayEngine) : AirPlayExtension {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override val status: StateFlow<AirPlayUi> = engine.status.map { s ->
        AirPlayUi(
            state = when (s.state) {
                AirPlayState.Stopped -> AirPlayUi.State.Stopped; AirPlayState.Starting -> AirPlayUi.State.Starting
                AirPlayState.Running -> AirPlayUi.State.Running; AirPlayState.Error -> AirPlayUi.State.Error
            },
            error = s.error, name = s.name, port = s.port, advertised = s.advertised, connections = s.connections,
            mirroring = s.mirroring, audioOnly = s.audioOnly, pin = s.pin, videoWidth = s.videoWidth,
            videoHeight = s.videoHeight, audioCodec = s.audioCodec, decoders = s.decoders,
        )
    }.stateIn(scope, SharingStarted.Eagerly, AirPlayUi())

    init {
        // A pairing PIN must be visible on the TV even if MirrorFlow is in the background.
        scope.launch { status.map { it.pin }.distinctUntilChanged().collect { if (it != null) app.hub.bringToFront() } }
    }

    override val log: StateFlow<List<String>> = engine.log

    override fun applySettings(startIfAuto: Boolean) {
        val s = app.hub.settings.current
        when {
            !s.airplayEnabled -> stop()
            startIfAuto && s.airplayAutoStart && !engine.isRunning -> start()
        }
    }

    override fun start() { if (app.hub.settings.current.airplayEnabled) AirPlayService.start(app) }
    override fun stop() = AirPlayService.stop(app)
    override fun restart() { if (engine.isRunning) AirPlayService.restart(app) }

    override fun videoStats(): AirPlayVideoStats = engine.stats().let { AirPlayVideoStats(it.fps, it.bitrateBps, it.codec, it.dropped, it.jitterUs) }

    @Composable
    override fun VideoSurface(modifier: Modifier, aspect: Int) {
        val st by status.collectAsState()
        val ratio = if (st.videoWidth > 0 && st.videoHeight > 0) st.videoWidth.toFloat() / st.videoHeight else 16f / 9f
        val callback = remember {
            object : SurfaceHolder.Callback {
                override fun surfaceCreated(h: SurfaceHolder) = engine.setSurface(h.surface)
                override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, hh: Int) = engine.setSurface(h.surface)
                override fun surfaceDestroyed(h: SurfaceHolder) = engine.clearSurface(h.surface)
            }
        }
        BoxWithConstraints(modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            // The decoder output is blitted to fill the surface, so the surface's own size sets fit/fill/stretch.
            val viewRatio = maxWidth / maxHeight
            val surfaceModifier = when (aspect) {
                2 -> Modifier.fillMaxSize()
                1 -> if (ratio > viewRatio) Modifier.requiredSize(maxHeight * ratio, maxHeight) else Modifier.requiredSize(maxWidth, maxWidth / ratio)
                else -> Modifier.aspectRatio(ratio, matchHeightConstraintsFirst = ratio < viewRatio)
            }
            AndroidView(factory = { ctx -> SurfaceView(ctx).also { it.holder.addCallback(callback) } }, modifier = surfaceModifier)
        }
    }
}

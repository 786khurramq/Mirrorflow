package com.mirrorflow.receiver

import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import com.mirrorflow.protocol.CastCommand
import com.mirrorflow.protocol.CastItem
import com.mirrorflow.protocol.CastStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Media Cast playback on the TV. Videos and music are streamed directly from the sender (HTTP range requests)
 * and decoded by ExoPlayer with the TV's hardware decoders — better quality and efficiency than mirroring.
 * Photos are shown full screen with an optional slideshow. All player access happens on the main thread.
 */
class CastController(private val hub: ReceiverHub) {
    data class State(
        val items: List<CastItem> = emptyList(),
        val index: Int = 0,
        val fit: Int = 0,               // 0 fit, 1 fill, 2 stretch
        val slideshowSec: Int = 5,
        val playing: Boolean = false,
        val buffering: Boolean = false,
        val error: String? = null,
        val volume: Float = 1f,
    ) {
        val current get() = items.getOrNull(index)
        val isImage get() = current?.mime?.startsWith("image/") == true
        val isAudio get() = current?.mime?.startsWith("audio/") == true
    }

    private val main = Handler(Looper.getMainLooper())
    private val _state = MutableStateFlow(State())
    val state = _state.asStateFlow()
    var player: ExoPlayer? = null; private set
    private var slideshowRunnable: Runnable? = null
    private val statusTicker = object : Runnable {
        override fun run() { pushStatus(); main.postDelayed(this, 1000) }
    }

    private fun ensurePlayer(): ExoPlayer = player ?: ExoPlayer.Builder(hub.context)
        .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(2_000, 30_000, 500, 1_000).build())
        .setSeekBackIncrementMs(10_000).setSeekForwardIncrementMs(10_000)
        .build().also { p ->
            p.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(s: Int) {
                    _state.value = _state.value.copy(buffering = s == Player.STATE_BUFFERING)
                    if (s == Player.STATE_ENDED) next(auto = true)
                    pushStatus()
                }
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (!_state.value.isImage) _state.value = _state.value.copy(playing = isPlaying)
                    pushStatus()
                }
                override fun onPlayerError(error: PlaybackException) {
                    hub.log("Playback error: ${error.errorCodeName} ${error.message}")
                    _state.value = _state.value.copy(error = friendlyError(error), playing = false)
                    pushStatus()
                }
            })
            player = p
        }

    // ---- entry points from network threads -----------------------------------------------------

    fun loadFromNetwork(items: List<CastItem>, index: Int, startMs: Long, slideshowSec: Int) =
        main.post { load(items, index, startMs, slideshowSec) }

    fun commandFromNetwork(cmd: CastCommand) = main.post { command(cmd.cmd, cmd.value) }

    fun stopFromNetwork() = main.post { stop() }

    fun playLocal(item: ReceivedFiles.Item) = main.post {
        hub.claimCast(null, "This TV")
        load(listOf(CastItem(Uri.fromFile(hub.files.file(item)).toString(), item.mime, item.name, item.size)), 0, 0, _state.value.slideshowSec)
    }

    // ---- main-thread operations ----------------------------------------------------------------

    fun load(items: List<CastItem>, index: Int, startMs: Long, slideshowSec: Int) {
        _state.value = _state.value.copy(items = items, index = index.coerceIn(0, (items.size - 1).coerceAtLeast(0)),
            slideshowSec = slideshowSec, error = null)
        main.removeCallbacks(statusTicker); main.post(statusTicker)
        playCurrent(startMs)
    }

    private fun playCurrent(startMs: Long = 0) {
        cancelSlideshow()
        val item = _state.value.current ?: return stop()
        hub.log("Cast: ${item.title} (${item.mime})")
        _state.value = _state.value.copy(error = null)
        if (item.mime.startsWith("image/")) {
            player?.stop()
            _state.value = _state.value.copy(playing = true)
            scheduleSlideshow()
        } else {
            val p = ensurePlayer()
            p.setMediaItem(MediaItem.Builder().setUri(item.url).setMimeType(guessContainerMime(item)).build(), startMs)
            p.prepare()
            p.volume = _state.value.volume
            p.playWhenReady = true
        }
        pushStatus()
    }

    fun command(cmd: String, value: Double?) {
        val s = _state.value
        when (cmd) {
            "play" -> if (s.isImage) { _state.value = s.copy(playing = true); scheduleSlideshow() } else player?.play()
            "pause" -> if (s.isImage) { _state.value = s.copy(playing = false); cancelSlideshow() } else player?.pause()
            "toggle" -> command(if (s.playing) "pause" else "play", null)
            "seek" -> player?.seekTo((value ?: 0.0).toLong().coerceAtLeast(0))
            "seekBy" -> player?.let { it.seekTo((it.currentPosition + (value ?: 0.0).toLong()).coerceIn(0, maxOf(0, it.duration))) }
            "volume" -> { val v = (value ?: 1.0).toFloat().coerceIn(0f, 1f); _state.value = s.copy(volume = v); player?.volume = v }
            "next" -> next(auto = false)
            "prev" -> prev()
            "jump" -> if (s.items.isNotEmpty()) { _state.value = s.copy(index = (value ?: 0.0).toInt().coerceIn(0, s.items.size - 1)); playCurrent() }
            "fit" -> _state.value = s.copy(fit = (value ?: 0.0).toInt().coerceIn(0, 2))
            "slideshow" -> { _state.value = s.copy(slideshowSec = (value ?: 0.0).toInt().coerceIn(0, 60)); scheduleSlideshow() }
            "stop" -> stop()
        }
        pushStatus()
    }

    private fun next(auto: Boolean) {
        val s = _state.value
        if (s.index + 1 < s.items.size) { _state.value = s.copy(index = s.index + 1); playCurrent() }
        else if (!auto) { _state.value = s.copy(index = 0); playCurrent() }
        else { _state.value = s.copy(playing = false); pushStatus() }
    }

    private fun prev() {
        val s = _state.value
        val p = player
        if (!s.isImage && p != null && p.currentPosition > 3000) { p.seekTo(0); return }
        _state.value = s.copy(index = if (s.index > 0) s.index - 1 else s.items.size - 1)
        playCurrent()
    }

    fun stop() {
        cancelSlideshow()
        main.removeCallbacks(statusTicker)
        player?.release(); player = null
        val hadItems = _state.value.items.isNotEmpty()
        _state.value = State(fit = _state.value.fit, slideshowSec = _state.value.slideshowSec)
        if (hadItems) pushStatus(force = true)
        hub.castEnded()
    }

    private fun scheduleSlideshow() {
        cancelSlideshow()
        val s = _state.value
        if (!s.isImage || !s.playing || s.slideshowSec <= 0 || s.items.size < 2) return
        slideshowRunnable = Runnable { next(auto = false) }.also { main.postDelayed(it, s.slideshowSec * 1000L) }
    }

    private fun cancelSlideshow() { slideshowRunnable?.let { main.removeCallbacks(it) }; slideshowRunnable = null }

    private fun pushStatus(force: Boolean = false) {
        val owner = hub.castOwner ?: return
        val s = _state.value
        val p = player
        val state = when {
            s.items.isEmpty() -> "idle"
            s.error != null -> "error"
            s.buffering -> "loading"
            !s.isImage && p?.playbackState == Player.STATE_ENDED -> "ended"
            s.playing -> "playing"
            else -> "paused"
        }
        if (!force && s.items.isEmpty()) return
        owner.send(CastStatus(state, s.index, s.items.size,
            if (s.isImage) 0 else p?.currentPosition ?: 0,
            if (s.isImage || p == null || p.duration == C.TIME_UNSET) 0 else p.duration,
            s.volume, s.current?.title ?: "", s.error))
    }

    private fun guessContainerMime(item: CastItem): String? = item.mime.takeIf { it.contains('/') && it != "application/octet-stream" }

    private fun friendlyError(e: PlaybackException) = when (e.errorCode) {
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES -> "This TV can't decode this file's format."
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED -> "Unsupported file container."
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
            "Couldn't reach the phone. Keep MirrorFlow open on the phone and stay on the same network."
        else -> "Playback failed (${e.errorCodeName})."
    }
}

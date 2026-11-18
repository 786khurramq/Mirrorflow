package io.github.jqssun.airplay.viewmodel

// Extracted verbatim from upstream viewmodel/MainViewModel.kt (android-airplay-server, GPL-3.0):
// only this data class is needed by renderer/AudioRenderer.kt.
data class AudioDebug(
    val backlogMs: Int,
    val tunedCushionMs: Int,
    val trims: Int,
    val drops: Int,
    val silences: Int,
    val underruns: Int,
    val xrun: Int,
    val decodeMeanUs: Int,
    val decodeMaxUs: Int,
    val decodeHeld: Int,
    val decodeErrors: Int,
)

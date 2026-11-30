package io.github.lorddetson.piplayer.library.values

/** The ordinary ReplayGain values already read by the isolated tag pass. */
data class IndexedReplayGain(
    val trackGainDb: Double?,
    val trackPeak: Double?,
    val albumGainDb: Double?,
    val albumPeak: Double?,
)

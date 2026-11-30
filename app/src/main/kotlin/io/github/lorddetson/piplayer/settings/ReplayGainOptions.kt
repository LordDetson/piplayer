package io.github.lorddetson.piplayer.settings

internal enum class ReplayGainMode(val id: String) {
    OFF("off"),
    TRACK("track"),
    ALBUM("album"),
    AUTOMATIC("automatic");

    companion object {
        fun fromId(id: String?): ReplayGainMode? = entries.firstOrNull { it.id == id }
    }
}

internal data class ReplayGainOptions(
    val mode: ReplayGainMode = ReplayGainMode.OFF,
    val preampDb: Int = 0,
    val preventClipping: Boolean = true,
) {
    companion object {
        val preampRange = -12..12
    }
}

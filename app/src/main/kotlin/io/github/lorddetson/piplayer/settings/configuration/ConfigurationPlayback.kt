package io.github.lorddetson.piplayer.settings.configuration

import io.github.lorddetson.piplayer.settings.PlaybackOptions
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal data class PlaybackOptionsPatch(
    val speedPercent: Int? = null,
    val pitchSemitones: Int? = null,
    val skipSilence: Boolean? = null,
) {
    val isValid: Boolean
        get() = (speedPercent == null || speedPercent in PlaybackOptions.MIN_SPEED_PERCENT..PlaybackOptions.MAX_SPEED_PERCENT) &&
            (pitchSemitones == null || pitchSemitones in PlaybackOptions.MIN_PITCH_SEMITONES..PlaybackOptions.MAX_PITCH_SEMITONES)
}

internal fun playbackOptionsJson(patch: PlaybackOptionsPatch): JsonObject {
    require(patch.isValid)
    return buildJsonObject {
        patch.speedPercent?.let { put("speedPercent", it) }
        patch.pitchSemitones?.let { put("pitchSemitones", it) }
        patch.skipSilence?.let { put("skipSilence", it) }
    }
}

internal fun readPlaybackOptions(value: JsonElement): PlaybackOptionsPatch {
    val fields = value.documentObject("speedPercent", "pitchSemitones", "skipSilence")
    return PlaybackOptionsPatch(
        speedPercent = fields["speedPercent"]?.documentInt(),
        pitchSemitones = fields["pitchSemitones"]?.documentInt(),
        skipSilence = fields["skipSilence"]?.documentBoolean(),
    ).also { require(it.isValid) }
}

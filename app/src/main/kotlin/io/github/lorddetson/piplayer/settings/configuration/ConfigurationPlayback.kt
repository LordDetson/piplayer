package io.github.lorddetson.piplayer.settings.configuration

import io.github.lorddetson.piplayer.settings.LyricsOffset
import io.github.lorddetson.piplayer.settings.PlaybackOptions
import io.github.lorddetson.piplayer.settings.ReplayGainMode
import io.github.lorddetson.piplayer.settings.ReplayGainOptions
import io.github.lorddetson.piplayer.settings.equalizer.EqualizerOptions
import io.github.lorddetson.piplayer.settings.equalizer.equalizerJson
import io.github.lorddetson.piplayer.settings.equalizer.readEqualizer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal data class PlaybackOptionsPatch(
    val speedPercent: Int? = null,
    val pitchSemitones: Int? = null,
    val skipSilence: Boolean? = null,
    val replayGain: ReplayGainPatch = ReplayGainPatch(),
    val transportFades: Boolean? = null,
    val lyricsOffsetMs: Int? = null,
    val equalizer: EqualizerOptions? = null,
) {
    val hasAudioEffects: Boolean get() = transportFades != null || replayGain != ReplayGainPatch()

    val isValid: Boolean
        get() = (speedPercent == null || speedPercent in PlaybackOptions.MIN_SPEED_PERCENT..PlaybackOptions.MAX_SPEED_PERCENT) &&
            (pitchSemitones == null || pitchSemitones in PlaybackOptions.MIN_PITCH_SEMITONES..PlaybackOptions.MAX_PITCH_SEMITONES) &&
            (replayGain.preampDb == null || replayGain.preampDb in ReplayGainOptions.preampRange) &&
            (lyricsOffsetMs == null || LyricsOffset.isValid(lyricsOffsetMs)) &&
            (equalizer == null || equalizer.isValid)
}

internal data class ReplayGainPatch(
    val mode: ReplayGainMode? = null,
    val preampDb: Int? = null,
    val preventClipping: Boolean? = null,
)

internal fun playbackOptionsJson(patch: PlaybackOptionsPatch): JsonObject {
    require(patch.isValid)
    return buildJsonObject {
        patch.speedPercent?.let { put("speedPercent", it) }
        patch.pitchSemitones?.let { put("pitchSemitones", it) }
        patch.skipSilence?.let { put("skipSilence", it) }
        if (patch.replayGain != ReplayGainPatch()) {
            put("replayGain", buildJsonObject {
                patch.replayGain.mode?.let { put("mode", it.id) }
                patch.replayGain.preampDb?.let { put("preampDb", it) }
                patch.replayGain.preventClipping?.let { put("preventClipping", it) }
            })
        }
        patch.transportFades?.let { put("transportFades", it) }
        patch.lyricsOffsetMs?.let { put("lyricsOffsetMs", it) }
        patch.equalizer?.let { put("equalizer", equalizerJson(it)) }
    }
}

internal fun readPlaybackOptions(
    value: JsonElement,
    allowAudioEffects: Boolean,
    allowLyricsTiming: Boolean,
    allowEqualizer: Boolean,
): PlaybackOptionsPatch {
    val fields = value.documentObject(
        "speedPercent", "pitchSemitones", "skipSilence", "replayGain", "transportFades", "lyricsOffsetMs", "equalizer",
    )
    require(allowAudioEffects || "replayGain" !in fields && "transportFades" !in fields)
    require(allowLyricsTiming || "lyricsOffsetMs" !in fields)
    require(allowEqualizer || "equalizer" !in fields)
    val gain = fields["replayGain"]?.documentObject("mode", "preampDb", "preventClipping").orEmpty()
    return PlaybackOptionsPatch(
        speedPercent = fields["speedPercent"]?.documentInt(),
        pitchSemitones = fields["pitchSemitones"]?.documentInt(),
        skipSilence = fields["skipSilence"]?.documentBoolean(),
        replayGain = ReplayGainPatch(
            mode = gain["mode"]?.let { requireNotNull(ReplayGainMode.fromId(it.documentString())) },
            preampDb = gain["preampDb"]?.documentInt(),
            preventClipping = gain["preventClipping"]?.documentBoolean(),
        ),
        transportFades = fields["transportFades"]?.documentBoolean(),
        lyricsOffsetMs = fields["lyricsOffsetMs"]?.documentInt(),
        equalizer = fields["equalizer"]?.let(::readEqualizer),
    ).also { require(it.isValid) }
}

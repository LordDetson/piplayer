package io.github.lorddetson.piplayer.playback

import android.os.Bundle
import androidx.media3.session.SessionCommand
import io.github.lorddetson.piplayer.settings.PlaybackOptions
import io.github.lorddetson.piplayer.settings.ReplayGainMode
import io.github.lorddetson.piplayer.settings.ReplayGainOptions
import kotlin.math.roundToInt

/** A selection in Now Playing or the relative adjustment from a themed gesture. */
internal data class PlaybackOptionChange(
    val speedPercent: Int? = null,
    val pitchSemitones: Int? = null,
    val skipSilence: Boolean? = null,
    val speedStep: Int? = null,
    val toggleSkipSilence: Boolean = false,
    val replayGainMode: ReplayGainMode? = null,
    val replayGainPreampDb: Int? = null,
    val replayGainPreventClipping: Boolean? = null,
    val transportFades: Boolean? = null,
) {
    fun args() = Bundle().apply {
        speedPercent?.let { putInt(SPEED, it) }
        pitchSemitones?.let { putInt(PITCH, it) }
        skipSilence?.let { putBoolean(SKIP_SILENCE, it) }
        speedStep?.let { putInt(SPEED_STEP, it) }
        if (toggleSkipSilence) putBoolean(TOGGLE_SKIP_SILENCE, true)
        replayGainMode?.let { putString(GAIN_MODE, it.id) }
        replayGainPreampDb?.let { putInt(GAIN_PREAMP, it) }
        replayGainPreventClipping?.let { putBoolean(GAIN_PROTECTION, it) }
        transportFades?.let { putBoolean(TRANSPORT_FADES, it) }
    }

    fun speedFrom(currentSpeed: Float): Int? = speedPercent ?: speedStep?.let {
        (currentSpeed * 100f + it).roundToInt().coerceIn(PlaybackOptions.speedRange)
    }

    companion object {
        const val ACTION = "io.github.lorddetson.piplayer.playback.PLAYBACK_OPTIONS"
        val COMMAND by lazy { SessionCommand(ACTION, Bundle.EMPTY) }
        val RESET = PlaybackOptions.DEFAULT.let { defaults ->
            PlaybackOptionChange(
                speedPercent = defaults.speedPercent,
                pitchSemitones = defaults.pitchSemitones,
                skipSilence = defaults.skipSilence,
                replayGainMode = defaults.replayGain.mode,
                replayGainPreampDb = defaults.replayGain.preampDb,
                replayGainPreventClipping = defaults.replayGain.preventClipping,
                transportFades = defaults.transportFades,
            )
        }
        const val GESTURE_STEP = 10

        private const val SPEED = "speedPercent"
        private const val PITCH = "pitchSemitones"
        private const val SKIP_SILENCE = "skipSilence"
        private const val SPEED_STEP = "speedStep"
        private const val TOGGLE_SKIP_SILENCE = "toggleSkipSilence"
        private const val GAIN_MODE = "replayGainMode"
        private const val GAIN_PREAMP = "replayGainPreampDb"
        private const val GAIN_PROTECTION = "replayGainPreventClipping"
        private const val TRANSPORT_FADES = "transportFades"
        private val fields = setOf(SPEED, PITCH, SKIP_SILENCE, SPEED_STEP, TOGGLE_SKIP_SILENCE, GAIN_MODE, GAIN_PREAMP, GAIN_PROTECTION, TRANSPORT_FADES)

        // Inspect the value type, since Bundle's primitive getters replace mistyped values with defaults.
        @Suppress("DEPRECATION")
        fun from(args: Bundle): PlaybackOptionChange? {
            val keys = args.keySet()
            if (keys.isEmpty() || !fields.containsAll(keys)) return null
            val speed = if (SPEED in keys) args[SPEED].inRange(PlaybackOptions.speedRange) ?: return null else null
            val pitch = if (PITCH in keys) args[PITCH].inRange(PlaybackOptions.pitchRange) ?: return null else null
            val silence = if (SKIP_SILENCE in keys) args[SKIP_SILENCE] as? Boolean ?: return null else null
            val step = if (SPEED_STEP in keys) {
                (args[SPEED_STEP] as? Int)?.takeIf { it == GESTURE_STEP || it == -GESTURE_STEP } ?: return null
            } else null
            val toggle = TOGGLE_SKIP_SILENCE in keys
            if (toggle && (args[TOGGLE_SKIP_SILENCE] != true || silence != null)) return null
            if (step != null && speed != null) return null
            val gainMode = if (GAIN_MODE in keys) ReplayGainMode.fromId(args[GAIN_MODE] as? String) ?: return null else null
            val preamp = if (GAIN_PREAMP in keys) args[GAIN_PREAMP].inRange(ReplayGainOptions.preampRange) ?: return null else null
            val protection = if (GAIN_PROTECTION in keys) args[GAIN_PROTECTION] as? Boolean ?: return null else null
            val fades = if (TRANSPORT_FADES in keys) args[TRANSPORT_FADES] as? Boolean ?: return null else null
            return PlaybackOptionChange(speed, pitch, silence, step, toggle, gainMode, preamp, protection, fades)
        }

        private fun Any?.inRange(range: IntRange) = (this as? Int)?.takeIf { it in range }
    }
}

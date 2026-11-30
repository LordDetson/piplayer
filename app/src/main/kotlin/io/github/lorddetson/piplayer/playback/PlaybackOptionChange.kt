package io.github.lorddetson.piplayer.playback

import android.os.Bundle
import androidx.media3.session.SessionCommand
import io.github.lorddetson.piplayer.settings.PlaybackOptions
import kotlin.math.roundToInt

/** A selection in Now Playing or the relative adjustment from a themed gesture. */
internal data class PlaybackOptionChange(
    val speedPercent: Int? = null,
    val pitchSemitones: Int? = null,
    val skipSilence: Boolean? = null,
    val speedStep: Int? = null,
    val toggleSkipSilence: Boolean = false,
) {
    fun args() = Bundle().apply {
        speedPercent?.let { putInt(SPEED, it) }
        pitchSemitones?.let { putInt(PITCH, it) }
        skipSilence?.let { putBoolean(SKIP_SILENCE, it) }
        speedStep?.let { putInt(SPEED_STEP, it) }
        if (toggleSkipSilence) putBoolean(TOGGLE_SKIP_SILENCE, true)
    }

    fun speedFrom(currentSpeed: Float): Int? = speedPercent ?: speedStep?.let {
        (currentSpeed * 100f + it).roundToInt().coerceIn(PlaybackOptions.speedRange)
    }

    companion object {
        const val ACTION = "io.github.lorddetson.piplayer.playback.PLAYBACK_OPTIONS"
        val COMMAND by lazy { SessionCommand(ACTION, Bundle.EMPTY) }
        val RESET = PlaybackOptionChange(speedPercent = PlaybackOptions.NORMAL_SPEED_PERCENT, pitchSemitones = 0, skipSilence = false)
        const val GESTURE_STEP = 10

        private const val SPEED = "speedPercent"
        private const val PITCH = "pitchSemitones"
        private const val SKIP_SILENCE = "skipSilence"
        private const val SPEED_STEP = "speedStep"
        private const val TOGGLE_SKIP_SILENCE = "toggleSkipSilence"
        private val fields = setOf(SPEED, PITCH, SKIP_SILENCE, SPEED_STEP, TOGGLE_SKIP_SILENCE)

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
            return PlaybackOptionChange(speed, pitch, silence, step, toggle)
        }

        private fun Any?.inRange(range: IntRange) = (this as? Int)?.takeIf { it in range }
    }
}

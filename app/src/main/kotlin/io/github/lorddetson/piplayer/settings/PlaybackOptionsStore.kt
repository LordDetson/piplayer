package io.github.lorddetson.piplayer.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import kotlinx.coroutines.flow.first

internal data class PlaybackOptions(
    val speedPercent: Int = NORMAL_SPEED_PERCENT,
    val pitchSemitones: Int = 0,
    val skipSilence: Boolean = false,
) {
    companion object {
        const val MIN_SPEED_PERCENT = 25
        const val NORMAL_SPEED_PERCENT = 100
        const val MAX_SPEED_PERCENT = 300
        const val MIN_PITCH_SEMITONES = -12
        const val MAX_PITCH_SEMITONES = 12

        val speedRange = MIN_SPEED_PERCENT..MAX_SPEED_PERCENT
        val pitchRange = MIN_PITCH_SEMITONES..MAX_PITCH_SEMITONES
        val DEFAULT = PlaybackOptions()
    }
}

internal class PlaybackOptionsStore(private val file: DataStore<Preferences>) {
    constructor(context: Context) : this(SettingsFiles.settings(context))

    val changes = file.data

    suspend fun current(): PlaybackOptions = read(file.data.first())

    suspend fun update(change: (PlaybackOptions) -> PlaybackOptions): PlaybackOptions? =
        SettingsFiles.edit(file) { store(it, change(read(it))) }?.let(::read)

    companion object {
        val SPEED_PERCENT = intPreferencesKey("playback_speed_percent")
        val PITCH_SEMITONES = intPreferencesKey("playback_pitch_semitones")
        val SKIP_SILENCE = booleanPreferencesKey("playback_skip_silence")

        fun read(prefs: Preferences) = PlaybackOptions(
            speedPercent = (prefs.asMap()[SPEED_PERCENT] as? Int)?.takeIf { it in PlaybackOptions.speedRange }
                ?: PlaybackOptions.NORMAL_SPEED_PERCENT,
            pitchSemitones = (prefs.asMap()[PITCH_SEMITONES] as? Int)?.takeIf { it in PlaybackOptions.pitchRange } ?: 0,
            skipSilence = prefs.asMap()[SKIP_SILENCE] as? Boolean ?: false,
        )

        /** Keep the raw preferences of fields whose effective values are unchanged. */
        fun store(prefs: MutablePreferences, options: PlaybackOptions) {
            val previous = read(prefs)
            if (previous.speedPercent != options.speedPercent) prefs[SPEED_PERCENT] = options.speedPercent
            if (previous.pitchSemitones != options.pitchSemitones) prefs[PITCH_SEMITONES] = options.pitchSemitones
            if (previous.skipSilence != options.skipSilence) prefs[SKIP_SILENCE] = options.skipSilence
        }
    }
}

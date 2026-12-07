package io.github.lorddetson.piplayer.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import io.github.lorddetson.piplayer.settings.configuration.ConfigurationJsonReader
import io.github.lorddetson.piplayer.settings.equalizer.EqualizerOptions
import io.github.lorddetson.piplayer.settings.equalizer.equalizerJson
import io.github.lorddetson.piplayer.settings.equalizer.readEqualizer
import kotlinx.coroutines.flow.first

internal data class PlaybackOptions(
    val speedPercent: Int = NORMAL_SPEED_PERCENT,
    val pitchSemitones: Int = 0,
    val skipSilence: Boolean = false,
    val replayGain: ReplayGainOptions = ReplayGainOptions(),
    val transportFades: Boolean = false,
    val equalizer: EqualizerOptions = EqualizerOptions(),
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
        val REPLAY_GAIN_MODE = stringPreferencesKey("playback_replay_gain_mode")
        val REPLAY_GAIN_PREAMP = intPreferencesKey("playback_replay_gain_preamp_db")
        val REPLAY_GAIN_PROTECTION = booleanPreferencesKey("playback_replay_gain_prevent_clipping")
        val TRANSPORT_FADES = booleanPreferencesKey("playback_transport_fades")
        val EQUALIZER = stringPreferencesKey("playback_equalizer")

        fun read(prefs: Preferences) = PlaybackOptions(
            speedPercent = (prefs.asMap()[SPEED_PERCENT] as? Int)?.takeIf { it in PlaybackOptions.speedRange }
                ?: PlaybackOptions.NORMAL_SPEED_PERCENT,
            pitchSemitones = (prefs.asMap()[PITCH_SEMITONES] as? Int)?.takeIf { it in PlaybackOptions.pitchRange } ?: 0,
            skipSilence = prefs.asMap()[SKIP_SILENCE] as? Boolean ?: false,
            replayGain = ReplayGainOptions(
                mode = ReplayGainMode.fromId(prefs.asMap()[REPLAY_GAIN_MODE] as? String) ?: ReplayGainMode.OFF,
                preampDb = (prefs.asMap()[REPLAY_GAIN_PREAMP] as? Int)?.takeIf { it in ReplayGainOptions.preampRange } ?: 0,
                preventClipping = prefs.asMap()[REPLAY_GAIN_PROTECTION] as? Boolean ?: true,
            ),
            transportFades = prefs.asMap()[TRANSPORT_FADES] as? Boolean ?: false,
            equalizer = readEqualizerOption(prefs),
        )

        private fun readEqualizerOption(prefs: Preferences): EqualizerOptions {
            val value = prefs.asMap()[EQUALIZER] as? String ?: return EqualizerOptions()
            return try {
                readEqualizer(ConfigurationJsonReader(value).read())
            } catch (_: IllegalArgumentException) {
                EqualizerOptions()
            }
        }

        /** Keep the raw preferences of fields whose effective values are unchanged. */
        fun store(prefs: MutablePreferences, options: PlaybackOptions) {
            val previous = read(prefs)
            if (previous.speedPercent != options.speedPercent) prefs[SPEED_PERCENT] = options.speedPercent
            if (previous.pitchSemitones != options.pitchSemitones) prefs[PITCH_SEMITONES] = options.pitchSemitones
            if (previous.skipSilence != options.skipSilence) prefs[SKIP_SILENCE] = options.skipSilence
            if (previous.replayGain.mode != options.replayGain.mode) prefs[REPLAY_GAIN_MODE] = options.replayGain.mode.id
            if (previous.replayGain.preampDb != options.replayGain.preampDb) prefs[REPLAY_GAIN_PREAMP] = options.replayGain.preampDb
            if (previous.replayGain.preventClipping != options.replayGain.preventClipping) {
                prefs[REPLAY_GAIN_PROTECTION] = options.replayGain.preventClipping
            }
            if (previous.transportFades != options.transportFades) prefs[TRANSPORT_FADES] = options.transportFades
            if (previous.equalizer != options.equalizer) prefs[EQUALIZER] = equalizerJson(options.equalizer).toString()
        }
    }
}

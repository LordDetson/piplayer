package io.github.lorddetson.piplayer.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.intPreferencesKey
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

internal enum class LyricsOutputClass(val id: String) {
    BUILT_IN("built_in"),
    WIRED("wired"),
    BLUETOOTH("bluetooth"),
    USB("usb"),
    HDMI("hdmi"),
}

internal object LyricsOffset {
    const val STEP_MS = 100
    const val LIMIT_MS = 10_000

    fun isValid(value: Int): Boolean = value in -LIMIT_MS..LIMIT_MS && value % STEP_MS == 0

    fun read(value: Int?): Int = value?.takeIf(::isValid) ?: 0

    fun adjust(current: Int, delta: Int?): Int = if (delta == null) 0 else
        (current + delta).coerceIn(-LIMIT_MS, LIMIT_MS)
}

internal class LyricsTimingSettings(
    private val settings: DataStore<Preferences>,
    private val deviceState: DataStore<Preferences>,
) {
    constructor(context: Context) : this(SettingsFiles.settings(context), SettingsFiles.deviceState(context))

    val global = settings.data.map { LyricsOffset.read(it[GLOBAL]) }.distinctUntilChanged()
    val perOutput = deviceState.data.map { preferences ->
        outputKeys.mapValues { (_, key) -> LyricsOffset.read(preferences[key]) }
    }.distinctUntilChanged()

    suspend fun adjustGlobal(delta: Int?) = adjust(settings, GLOBAL, delta)

    suspend fun adjustOutput(output: LyricsOutputClass, delta: Int?) = adjust(deviceState, outputKeys.getValue(output), delta)

    private suspend fun adjust(file: DataStore<Preferences>, key: Preferences.Key<Int>, delta: Int?) {
        SettingsFiles.edit(file) {
            val updated = LyricsOffset.adjust(LyricsOffset.read(it[key]), delta)
            if (updated == 0) it.remove(key) else it[key] = updated
        }
    }

    companion object {
        val GLOBAL = intPreferencesKey("lyrics_offset_ms")
        private val outputKeys = LyricsOutputClass.entries.associateWith { intPreferencesKey("lyrics_output_offset_ms_${it.id}") }
    }
}

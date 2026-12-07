package io.github.lorddetson.piplayer.settings.equalizer

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import io.github.lorddetson.piplayer.settings.PlaybackOptionsStore
import io.github.lorddetson.piplayer.settings.SettingsFiles
import io.github.lorddetson.piplayer.settings.configuration.ConfigurationJsonReader
import io.github.lorddetson.piplayer.settings.configuration.documentObject
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal data class EqualizerEditorState(
    val options: EqualizerOptions = EqualizerOptions(),
    val advanced: Boolean = false,
    val presets: List<EqualizerPreset> = emptyList(),
)

internal class EqualizerStore(private val file: DataStore<Preferences>) {
    constructor(context: Context) : this(SettingsFiles.settings(context))

    val states = file.data.map { preferences ->
        EqualizerEditorState(
            options = PlaybackOptionsStore.read(preferences).equalizer,
            advanced = preferences[EDITOR_MODE] == ADVANCED,
            presets = presets(preferences),
        )
    }.distinctUntilChanged().flowOn(Dispatchers.IO)

    suspend fun update(transform: (EqualizerOptions) -> EqualizerOptions): Boolean = edit {
        changeOptions(transform(PlaybackOptionsStore.read(this).equalizer))
    }

    suspend fun setAdvanced(advanced: Boolean): Boolean = edit {
        if (advanced) this[EDITOR_MODE] = ADVANCED else remove(EDITOR_MODE)
        true
    }

    suspend fun save(name: String, previous: EqualizerPreset? = null, useCurrent: Boolean = true): Boolean = edit {
        val existing = presets(this)
        val cleanName = name.trim()
        if (!EqualizerPreset.isValidName(cleanName) ||
            existing.any { it.id != previous?.id && it.name.equals(cleanName, ignoreCase = true) }
        ) return@edit false
        if (previous != null && previous !in existing) return@edit false
        if (previous == null && existing.size >= MAX_PRESETS) return@edit false

        val preset = EqualizerPreset(
            previous?.id ?: UUID.randomUUID().toString(),
            cleanName,
            if (previous != null && !useCurrent) previous.options else PlaybackOptionsStore.read(this).equalizer,
        )
        setPresets(if (previous == null) existing + preset else existing.map { if (it.id == preset.id) preset else it })
        true
    }

    suspend fun select(preset: EqualizerPreset): Boolean = edit {
        preset in presets(this) && changeOptions(preset.options)
    }

    suspend fun delete(preset: EqualizerPreset): Boolean = edit {
        val existing = presets(this)
        if (preset !in existing) return@edit false
        setPresets(existing - preset)
        true
    }

    suspend fun applyImported(value: EqualizerFileResult.Loaded): Boolean = edit {
        val incoming = value.preset
        if (incoming != null) {
            if (!incoming.isValid || incoming.options != value.options) return@edit false
            val existing = presets(this)
            val conflicting = existing.any {
                it != incoming && (it.id == incoming.id || it.name.equals(incoming.name, ignoreCase = true))
            }
            if (conflicting || incoming !in existing && existing.size >= MAX_PRESETS) return@edit false
            if (incoming !in existing) setPresets(existing + incoming)
        }
        changeOptions(value.options)
    }

    private fun MutablePreferences.changeOptions(options: EqualizerOptions): Boolean {
        if (!options.isValid) return false
        val playback = PlaybackOptionsStore.read(this)
        PlaybackOptionsStore.store(this, playback.copy(equalizer = options))
        return true
    }

    private suspend fun edit(change: MutablePreferences.() -> Boolean): Boolean = withContext(Dispatchers.IO) {
        var changed = false
        val stored = SettingsFiles.edit(file) { changed = it.change() }
        stored != null && changed
    }

    private fun presets(preferences: Preferences): List<EqualizerPreset> {
        val raw = preferences[PRESETS] ?: return emptyList()
        return try {
            val root = ConfigurationJsonReader(raw).read().documentObject("presets")
            val items = root["presets"] as? JsonArray ?: return emptyList()
            require(items.size <= MAX_PRESETS)
            items.map(::readEqualizerPreset)
        } catch (_: IllegalArgumentException) {
            emptyList()
        }
    }

    private fun MutablePreferences.setPresets(presets: List<EqualizerPreset>) {
        this[PRESETS] = buildJsonObject { put("presets", JsonArray(presets.map(::equalizerPresetJson))) }.toString()
    }

    private companion object {
        const val MAX_PRESETS = 64
        const val ADVANCED = "advanced"
        val EDITOR_MODE = stringPreferencesKey("equalizer_editor_mode")
        val PRESETS = stringPreferencesKey("equalizer_presets")
    }
}

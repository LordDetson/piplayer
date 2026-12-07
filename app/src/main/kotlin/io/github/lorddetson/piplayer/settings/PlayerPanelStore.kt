package io.github.lorddetson.piplayer.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import io.github.lorddetson.piplayer.settings.configuration.ConfigurationThemes
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.SerializationException

internal data class PlayerPanelState<P>(val themeId: String, val panel: P)

/** Stores a layout separately for each built-in or saved theme. */
internal class PlayerPanelStore<P>(
    private val prefix: String,
    private val default: P,
    private val decode: (String) -> P?,
    private val encode: (P) -> String,
    private val defaultForTheme: (String) -> P? = { null },
) {
    fun forContext(context: Context) = Settings(SettingsFiles.settings(context))

    fun stateOf(preferences: Preferences, orientation: ThemeLayoutOrientation = ThemeLayoutOrientation.PORTRAIT): PlayerPanelState<P> {
        val theme = AppearanceSettings.panelThemeId(preferences)
        return PlayerPanelState(theme, panelOf(preferences, theme, orientation))
    }

    fun panelOf(preferences: Preferences, theme: String, orientation: ThemeLayoutOrientation = ThemeLayoutOrientation.PORTRAIT): P =
        savedPanel(preferences, theme, orientation) ?: defaultForTheme(orientation.stockPanelThemeId(preferences, theme)) ?: default

    fun savedPanel(preferences: Preferences, theme: String, orientation: ThemeLayoutOrientation = ThemeLayoutOrientation.PORTRAIT): P? = try {
        preferences[key(theme, orientation)]?.let(decode)
    } catch (_: SerializationException) {
        null
    }

    fun storePanel(
        preferences: MutablePreferences,
        theme: String,
        panel: P?,
        orientation: ThemeLayoutOrientation = ThemeLayoutOrientation.PORTRAIT,
    ) {
        val key = key(theme, orientation)
        if (panel == null) preferences.remove(key)
        else preferences[key] = encode(panel)
    }

    fun key(theme: String, orientation: ThemeLayoutOrientation = ThemeLayoutOrientation.PORTRAIT) =
        stringPreferencesKey(prefix + orientation.storageId(theme))

    inner class Settings internal constructor(private val file: DataStore<Preferences>) {
        val state = state(ThemeLayoutOrientation.PORTRAIT)

        fun state(orientation: ThemeLayoutOrientation) = file.data.map { stateOf(it, orientation) }.distinctUntilChanged()

        suspend fun edit(themeId: String, change: (P) -> P): Boolean =
            edit(themeId, ThemeLayoutOrientation.PORTRAIT, change)

        suspend fun edit(
            themeId: String,
            orientation: ThemeLayoutOrientation,
            change: (P) -> P,
        ): Boolean {
            var applied = false
            val written = SettingsFiles.edit(file) { preferences ->
                val current = stateOf(preferences, orientation)
                if (current.themeId == themeId) {
                    val updated = change(current.panel)
                    if (updated == current.panel) {
                        applied = true
                    } else {
                        val candidate = preferences.toMutablePreferences()
                        storePanel(candidate, themeId, updated, orientation)
                        if (ConfigurationThemes.reconcileLiveLayout(preferences, candidate, themeId)) {
                            preferences.asMap().keys.minus(candidate.asMap().keys).forEach { preferences.remove(it) }
                            preferences += candidate
                            applied = true
                        }
                    }
                }
            }
            return applied && written != null
        }
    }
}

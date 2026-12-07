package io.github.lorddetson.piplayer.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import io.github.lorddetson.piplayer.settings.configuration.ConfigurationThemes
import io.github.lorddetson.piplayer.settings.ThemeLayoutOrientation.LANDSCAPE
import io.github.lorddetson.piplayer.settings.ThemeLayoutOrientation.PORTRAIT
import io.github.lorddetson.piplayer.settings.librarytabs.LibraryPanelLayout
import io.github.lorddetson.piplayer.settings.librarytabs.LibraryTabsSettings
import io.github.lorddetson.piplayer.ui.customization.canRenderUiIcon
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

data class Appearance(
    val theme: ThemeMode,
    val nowPlayingLayout: NowPlayingLayout,
    val customTheme: CustomTheme? = null,
    val nowPlayingMoodBackground: Boolean = true,
    val shapes: ThemeShapes = ThemeShapes(),
    val libraryRows: LibraryRowOptions = LibraryRowOptions(),
    val orientation: ThemeLayoutOrientation = ThemeLayoutOrientation.PORTRAIT,
) {
    internal val themeId: String get() = customTheme?.id ?: theme.stored
}

internal sealed interface ThemeApplyResult {
    data class Applied(val undo: ThemeApplyUndo) : ThemeApplyResult
    data object InvalidTheme : ThemeApplyResult
    data object WriteFailed : ThemeApplyResult
}

internal data class ThemeApplyUndo(
    val previousThemeId: String?,
    val appliedThemeId: String,
)

internal enum class ThemeUndoResult { RESTORED, STALE, WRITE_FAILED }

internal enum class ThemeVariantSave { SAVED, SOURCE_CHANGED, INVALID_THEME, WRITE_FAILED }

/** The Appearance settings in the `settings` file (docs/library.md §3.6). */
class AppearanceSettings internal constructor(
    private val file: DataStore<Preferences>,
    private val canRenderIcon: (UiIconAsset) -> Boolean = { true },
) {
    constructor(context: Context) : this(SettingsFiles.settings(context), ::canRenderUiIcon)

    val appearance: Flow<Appearance> = appearance(PORTRAIT)

    fun appearance(orientation: ThemeLayoutOrientation): Flow<Appearance> =
        file.data.map { appearanceOf(it, orientation) }.distinctUntilChanged()

    /** Reads the saved appearance before the activity draws its first frame. */
    fun read(orientation: ThemeLayoutOrientation = PORTRAIT): Appearance =
        runBlocking { appearance(orientation).first() }

    fun readTheme(): ThemeMode = read().theme

    suspend fun setTheme(mode: ThemeMode) {
        SettingsFiles.edit(file) {
            it[THEME] = mode.stored
            CustomThemesSettings.selectTheme(it, null)
        }
    }

    suspend fun setNowPlayingLayout(
        layout: NowPlayingLayout,
        themeId: String? = null,
        orientation: ThemeLayoutOrientation = PORTRAIT,
    ) {
        SettingsFiles.edit(file) { preferences ->
            val activeThemeId = panelThemeId(preferences)
            if (themeId == null || themeId == activeThemeId) {
                preferences[themeLayoutKey(activeThemeId, orientation)] = layout.stored
            }
        }
    }

    suspend fun setNowPlayingMoodBackground(enabled: Boolean) {
        SettingsFiles.edit(file) { it[MOOD_BACKGROUND] = enabled }
    }

    internal suspend fun exportThemePackage(defaultName: (ThemeMode) -> String): ThemePackage {
        val preferences = file.data.first()
        val current = appearanceOf(preferences)
        return ThemePackage(
            name = current.customTheme?.name ?: defaultName(current.theme),
            base = current.theme,
            palette = current.customTheme?.palette ?: ThemePalette(),
            layout = current.nowPlayingLayout,
            panel = LibraryTabsSettings.panelOf(preferences).layout,
            player = nowPlayingPanels.stateOf(preferences).panel,
            miniPlayer = miniPlayerPanels.stateOf(preferences).panel,
            navigation = bottomNavigationLayouts.stateOf(preferences).panel,
            canvases = UiCanvasSettings.layoutsOf(preferences).takeUnless(UiThemeCanvases::isEmpty),
            shapes = current.shapes.takeUnless(ThemeShapes::isStock),
            libraryRows = current.libraryRows.takeUnless { it.hidden.isEmpty() },
            landscape = landscapePackage(preferences, current.themeId),
        )
    }

    internal suspend fun canPreviewThemePackage(imported: ThemePackage): Boolean {
        val candidate = file.data.first().toMutablePreferences()
        return stageImportedTheme(candidate, CustomTheme(imported.name, imported.base, imported.palette), imported)
    }

    internal suspend fun applyCustomTheme(
        theme: CustomTheme,
        layout: NowPlayingLayout? = null,
        panel: LibraryPanelLayout? = null,
        player: NowPlayingPanel? = null,
        miniPlayer: MiniPlayerPanel? = null,
        navigation: BottomNavigationLayout? = null,
        canvases: UiThemeCanvases? = null,
        shapes: ThemeShapes? = null,
        libraryRows: LibraryRowOptions? = null,
        landscape: ThemePackageLayout? = null,
    ): ThemeApplyResult = withContext(Dispatchers.IO) {
        if (!CustomThemesSettings.isValid(theme) || canvases?.isValid == false) return@withContext ThemeApplyResult.InvalidTheme
        val imported = ThemePackage(
            theme.name, theme.base, theme.palette, layout, panel, player, miniPlayer, navigation, canvases, shapes, libraryRows, landscape,
        )
        update(ThemeApplyResult.WriteFailed) { preferences ->
            val previous = CustomThemesSettings.selectedTheme(preferences)?.id
            val candidate = preferences.toMutablePreferences()
            if (!stageImportedTheme(candidate, theme, imported)) {
                return@update ThemeApplyResult.InvalidTheme
            }
            preferences.asMap().keys.minus(candidate.asMap().keys).forEach { preferences.remove(it) }
            preferences += candidate
            ThemeApplyResult.Applied(ThemeApplyUndo(previous, theme.id))
        }
    }

    private fun stageImportedTheme(candidate: MutablePreferences, theme: CustomTheme, imported: ThemePackage): Boolean {
        if (imported.landscape?.canvases?.gestures?.isEmpty == false) return false
        val previous = appearanceOf(candidate)
        val canvases = imported.canvases ?: UiCanvasSettings.layoutsOf(candidate).copy(gestures = UiGestureProfile())
        if (!storeThemeWithLayout(
                candidate, theme, imported.layout ?: previous.nowPlayingLayout, canvases,
                panel = imported.panel ?: LibraryTabsSettings.panelOf(candidate).layout,
                player = imported.player ?: nowPlayingPanels.stateOf(candidate).panel,
                miniPlayer = imported.miniPlayer ?: miniPlayerPanels.stateOf(candidate).panel,
                navigation = imported.navigation ?: bottomNavigationLayouts.stateOf(candidate).panel,
                shapes = imported.shapes,
                libraryRows = imported.libraryRows,
            )
        ) return false
        imported.landscape?.let { storeLandscape(candidate, theme.id, it) }
        return ConfigurationThemes.isValid(candidate, theme.id, allowDormantLibraryGestures = true) &&
            (canvases.panels.values.asSequence() + imported.landscape?.canvases?.panels?.values.orEmpty().asSequence())
                .iconAssets().distinct().all(canRenderIcon)
    }

    /** Saves a separate theme with the active source's effective layout. */
    internal suspend fun saveThemeVariant(
        source: Appearance,
        theme: CustomTheme,
        shapes: ThemeShapes = source.shapes,
        libraryRows: LibraryRowOptions = source.libraryRows,
    ): ThemeVariantSave {
        if (theme.base != source.theme || !ThemePackageCodec.validName(theme.name) || !CustomThemesSettings.isValid(theme)) {
            return ThemeVariantSave.INVALID_THEME
        }
        return update(ThemeVariantSave.WRITE_FAILED) { preferences ->
            val active = appearanceOf(preferences, source.orientation)
            if (active.theme != source.theme || active.customTheme != source.customTheme ||
                shapes.surface != source.shapes.surface && active.shapes.surface != source.shapes.surface ||
                shapes.artwork != source.shapes.artwork && active.shapes.artwork != source.shapes.artwork
            ) {
                return@update ThemeVariantSave.SOURCE_CHANGED
            }
            val editedRoles = LibraryRowRole.entries.filter { (it in source.libraryRows.hidden) != (it in libraryRows.hidden) }
            if (editedRoles.any { (it in source.libraryRows.hidden) != (it in active.libraryRows.hidden) }) {
                return@update ThemeVariantSave.SOURCE_CHANGED
            }
            val variantShapes = ThemeShapes(
                surface = shapes.surface.takeUnless { it == source.shapes.surface } ?: active.shapes.surface,
                artwork = shapes.artwork.takeUnless { it == source.shapes.artwork } ?: active.shapes.artwork,
            )
            val variantRows = LibraryRowOptions(
                active.libraryRows.hidden - editedRoles + libraryRows.hidden.intersect(editedRoles.toSet()),
            )
            val candidate = preferences.toMutablePreferences()
            val portrait = appearanceOf(preferences, PORTRAIT)
            val landscape = landscapePackage(preferences, active.themeId)
            val stored = storeThemeWithLayout(
                candidate, theme, portrait.nowPlayingLayout, UiCanvasSettings.layoutsOf(preferences, PORTRAIT),
                shapes = if (source.orientation == PORTRAIT) variantShapes else portrait.shapes,
                libraryRows = if (source.orientation == PORTRAIT) variantRows else portrait.libraryRows,
            )
            if (!stored) return@update ThemeVariantSave.INVALID_THEME
            val sourceLandscape = appearanceOf(preferences, LANDSCAPE).nowPlayingLayout
            val destinationLandscape = appearanceOf(candidate, LANDSCAPE).nowPlayingLayout
            storeLandscape(candidate, theme.id, landscape.copy(
                layout = landscape.layout ?: sourceLandscape.takeUnless { it == destinationLandscape },
                shapes = if (source.orientation == LANDSCAPE) variantShapes else landscape.shapes,
                libraryRows = if (source.orientation == LANDSCAPE) variantRows else landscape.libraryRows,
            ))
            if (!ConfigurationThemes.isValid(candidate, theme.id, allowDormantLibraryGestures = true)) {
                return@update ThemeVariantSave.INVALID_THEME
            }
            preferences += candidate
            ThemeVariantSave.SAVED
        }
    }

    private fun landscapePackage(preferences: Preferences, themeId: String): ThemePackageLayout {
        val canvases = UiCanvasSettings.savedLayouts(preferences, themeId, LANDSCAPE)
        return ThemePackageLayout(
            layout = savedPresentation(preferences, themeId, LANDSCAPE),
            panel = LibraryTabsSettings.savedPanel(preferences, themeId, LANDSCAPE),
            player = nowPlayingPanels.savedPanel(preferences, themeId, LANDSCAPE),
            miniPlayer = miniPlayerPanels.savedPanel(preferences, themeId, LANDSCAPE),
            navigation = bottomNavigationLayouts.savedPanel(preferences, themeId, LANDSCAPE),
            canvases = canvases.copy(gestures = UiGestureProfile()).takeUnless(UiThemeCanvases::isEmpty),
            shapes = ThemeOptionsSettings.savedShapes(preferences, themeId, LANDSCAPE),
            libraryRows = ThemeOptionsSettings.savedLibraryRows(preferences, themeId, LANDSCAPE),
        )
    }

    private fun storeLandscape(preferences: MutablePreferences, themeId: String, layout: ThemePackageLayout) {
        layout.layout?.let { preferences[themeLayoutKey(themeId, LANDSCAPE)] = it.stored }
        LibraryTabsSettings.storePanel(preferences, themeId, layout.panel, LANDSCAPE)
        nowPlayingPanels.storePanel(preferences, themeId, layout.player, LANDSCAPE)
        miniPlayerPanels.storePanel(preferences, themeId, layout.miniPlayer, LANDSCAPE)
        bottomNavigationLayouts.storePanel(preferences, themeId, layout.navigation, LANDSCAPE)
        val panels = layout.canvases?.panels.orEmpty()
        UiCanvasSettings.store(preferences, themeId, UiThemeCanvases(panels, UiCanvasSettings.sharedGestures(preferences, themeId)), LANDSCAPE)
        ThemeOptionsSettings.storeShapes(preferences, themeId, layout.shapes, LANDSCAPE)
        ThemeOptionsSettings.storeLibraryRows(preferences, themeId, layout.libraryRows, LANDSCAPE)
    }

    private fun storeThemeWithLayout(
        preferences: MutablePreferences,
        theme: CustomTheme,
        layout: NowPlayingLayout,
        canvases: UiThemeCanvases,
        panel: LibraryPanelLayout = LibraryTabsSettings.panelOf(preferences).layout,
        player: NowPlayingPanel = nowPlayingPanels.stateOf(preferences).panel,
        miniPlayer: MiniPlayerPanel = miniPlayerPanels.stateOf(preferences).panel,
        navigation: BottomNavigationLayout = bottomNavigationLayouts.stateOf(preferences).panel,
        shapes: ThemeShapes? = null,
        libraryRows: LibraryRowOptions? = null,
    ): Boolean {
        if (!CustomThemesSettings.storeTheme(preferences, theme, select = true, replaceExisting = false)) return false
        LibraryTabsSettings.storePanel(preferences, theme.id, panel)
        nowPlayingPanels.storePanel(preferences, theme.id, player)
        miniPlayerPanels.storePanel(preferences, theme.id, miniPlayer)
        bottomNavigationLayouts.storePanel(preferences, theme.id, navigation)
        UiCanvasSettings.store(preferences, theme.id, canvases)
        ThemeOptionsSettings.storeShapes(preferences, theme.id, shapes)
        ThemeOptionsSettings.storeLibraryRows(preferences, theme.id, libraryRows)
        preferences[themeLayoutKey(theme.id)] = layout.stored
        return true
    }

    internal suspend fun undoCustomTheme(undo: ThemeApplyUndo): ThemeUndoResult =
        update(ThemeUndoResult.WRITE_FAILED) { preferences ->
            if (panelThemeId(preferences) != undo.appliedThemeId) return@update ThemeUndoResult.STALE
            if (!CustomThemesSettings.selectTheme(preferences, undo.previousThemeId)) {
                CustomThemesSettings.selectTheme(preferences, null)
            }
            ThemeUndoResult.RESTORED
        }

    private suspend fun <T> update(writeFailure: T, change: (MutablePreferences) -> T): T = try {
        var result = writeFailure
        file.edit { result = change(it) }
        result
    } catch (_: IOException) {
        writeFailure
    }

    internal companion object {
        val THEME = stringPreferencesKey("theme_mode")
        val MOOD_BACKGROUND = booleanPreferencesKey("now_playing_mood_background")

        fun builtInTheme(preferences: Preferences): ThemeMode = ThemeMode.fromStored(preferences[THEME])

        fun panelThemeId(preferences: Preferences): String = CustomThemesSettings.selectedTheme(preferences)?.id
            ?: builtInTheme(preferences).stored

        fun themeLayoutKey(themeId: String, orientation: ThemeLayoutOrientation = ThemeLayoutOrientation.PORTRAIT) =
            stringPreferencesKey("now_playing_presentation_${orientation.storageId(themeId)}")

        fun savedPresentation(
            preferences: Preferences,
            themeId: String,
            orientation: ThemeLayoutOrientation = PORTRAIT,
        ): NowPlayingLayout? {
            val stored = preferences[themeLayoutKey(themeId, orientation)]
            return NowPlayingLayout.entries.firstOrNull { it.stored == stored }
        }

        private fun appearanceOf(
            preferences: Preferences,
            orientation: ThemeLayoutOrientation = PORTRAIT,
        ): Appearance {
            val custom = CustomThemesSettings.selectedTheme(preferences)
            val mode = custom?.base ?: builtInTheme(preferences)
            val themeId = custom?.id ?: mode.stored
            val layout = savedPresentation(preferences, themeId, orientation)
                ?: builtInThemeLayout(themeId)?.presentation ?: NowPlayingLayout.STANDARD
            return Appearance(
                theme = mode,
                nowPlayingLayout = layout,
                customTheme = custom,
                nowPlayingMoodBackground = preferences[MOOD_BACKGROUND] ?: true,
                shapes = ThemeOptionsSettings.savedShapes(preferences, themeId, orientation) ?: ThemeShapes(),
                libraryRows = ThemeOptionsSettings.savedLibraryRows(preferences, themeId, orientation) ?: LibraryRowOptions(),
                orientation = orientation,
            )
        }
    }
}

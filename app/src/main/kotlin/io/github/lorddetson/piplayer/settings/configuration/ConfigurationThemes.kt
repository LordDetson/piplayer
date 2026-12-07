package io.github.lorddetson.piplayer.settings.configuration

import io.github.lorddetson.piplayer.library.customtabs.isCustomTabId
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import io.github.lorddetson.piplayer.settings.AppearanceSettings
import io.github.lorddetson.piplayer.settings.BottomNavigationDocument
import io.github.lorddetson.piplayer.settings.CustomTheme
import io.github.lorddetson.piplayer.settings.CustomThemesSettings
import io.github.lorddetson.piplayer.settings.MiniPlayerPanelDocument
import io.github.lorddetson.piplayer.settings.NowPlayingPanelDocument
import io.github.lorddetson.piplayer.settings.NowPlayingRow
import io.github.lorddetson.piplayer.settings.ThemeFontSelection
import io.github.lorddetson.piplayer.settings.ThemeLayoutOrientation
import io.github.lorddetson.piplayer.settings.ThemeLayoutOrientation.LANDSCAPE
import io.github.lorddetson.piplayer.settings.ThemeLayoutOrientation.PORTRAIT
import io.github.lorddetson.piplayer.settings.ThemeMode
import io.github.lorddetson.piplayer.settings.ThemeOptionsSettings
import io.github.lorddetson.piplayer.settings.ThemePalette
import io.github.lorddetson.piplayer.settings.UiCanvasSettings
import io.github.lorddetson.piplayer.settings.UiGestureEnvironment
import io.github.lorddetson.piplayer.settings.UiGestureProfile
import io.github.lorddetson.piplayer.settings.UiSurface
import io.github.lorddetson.piplayer.settings.UiThemeCanvases
import io.github.lorddetson.piplayer.settings.bottomNavigationLayouts
import io.github.lorddetson.piplayer.settings.librarytabs.LibraryPanelDocument
import io.github.lorddetson.piplayer.settings.librarytabs.CustomTabsSettings
import io.github.lorddetson.piplayer.settings.librarytabs.LibraryTabsSettings
import io.github.lorddetson.piplayer.settings.referencedCustomTabIds
import io.github.lorddetson.piplayer.settings.miniPlayerPanels
import io.github.lorddetson.piplayer.settings.nowPlayingPanels

internal object ConfigurationThemes {
    fun snapshot(preferences: Preferences): AppearancePatch {
        val custom = CustomThemesSettings.stateOf(preferences)
        return AppearancePatch(
            builtInTheme = AppearanceSettings.builtInTheme(preferences),
            activeTheme = custom.selectedId?.let { ActiveTheme.Custom(it) } ?: ActiveTheme.BuiltIn,
            nowPlayingMoodBackground = preferences[AppearanceSettings.MOOD_BACKGROUND] ?: true,
            builtInOverrides = ThemeMode.entries.mapNotNull { theme ->
                val overrides = layoutSnapshot(preferences, theme.stored)
                (theme to overrides).takeUnless { overrides == ThemeLayoutPatch() }
            }.toMap(),
            savedThemes = custom.themes.associate { theme ->
                theme.id to SavedThemePatch(
                    name = theme.name,
                    base = theme.base,
                    palette = PalettePatch(
                        accentRgb = Explicit(theme.palette.accentRgb),
                        backgroundRgb = Explicit(theme.palette.backgroundRgb),
                        surfaceRgb = Explicit(theme.palette.surfaceRgb),
                        textRgb = Explicit(theme.palette.textRgb),
                        automaticText = theme.palette.automaticText,
                    ),
                    font = theme.font.takeUnless { it is ThemeFontSelection.Imported },
                    layout = layoutSnapshot(preferences, theme.id),
                )
            },
        )
    }

    /** Stage the entire appearance patch before replacing the detached preferences. */
    fun apply(patch: AppearancePatch, preferences: MutablePreferences): Boolean {
        val candidate = preferences.toMutablePreferences()
        if (!merge(patch, candidate) || !isValidAfterChange(preferences, candidate)) return false
        if (preferences != candidate) {
            preferences.asMap().keys.minus(candidate.asMap().keys).forEach { preferences.remove(it) }
            preferences += candidate
        }
        return true
    }

    private fun merge(patch: AppearancePatch, preferences: MutablePreferences): Boolean {
        patch.builtInTheme?.takeUnless { it == AppearanceSettings.builtInTheme(preferences) }?.let {
            preferences[AppearanceSettings.THEME] = it.stored
        }
        patch.nowPlayingMoodBackground?.takeUnless { it == (preferences[AppearanceSettings.MOOD_BACKGROUND] ?: true) }?.let {
            preferences[AppearanceSettings.MOOD_BACKGROUND] = it
        }
        val saved = CustomThemesSettings.stateOf(preferences).themes.associateBy(CustomTheme::id)
        val oldEntries = CustomThemesSettings.storedThemes(preferences)
        val entries = oldEntries.toMutableMap()
        for ((id, change) in patch.savedThemes) {
            val previous = saved[id]
            val updated = mergeSavedTheme(id, previous, change) ?: return false
            if (updated != previous) entries[id] = CustomThemesSettings.themeEntry(entries[id], updated)
            if (!mergeLayout(preferences, id, change.layout)) return false
        }
        if (entries != oldEntries) CustomThemesSettings.storeThemeEntries(preferences, entries)
        for ((mode, layout) in patch.builtInOverrides) {
            if (!mergeLayout(preferences, mode.stored, layout)) return false
        }
        when (val active = patch.activeTheme) {
            null -> Unit
            ActiveTheme.BuiltIn -> if (preferences[CustomThemesSettings.SELECTED] != null) {
                CustomThemesSettings.selectTheme(preferences, null)
            }
            is ActiveTheme.Custom -> if (active.id != CustomThemesSettings.selectedTheme(preferences)?.id &&
                !CustomThemesSettings.selectTheme(preferences, active.id)
            ) return false
        }
        return true
    }

    fun isValidAfterChange(
        before: Preferences,
        after: Preferences,
        restoresLegacyState: (String) -> Boolean = { false },
    ): Boolean = affectedThemeIds(before, after).all { id -> isValid(after, id) || restoresLegacyState(id) }

    fun affectedThemeIds(before: Preferences, after: Preferences): List<String> {
        val beforeThemes = CustomThemesSettings.storedThemes(before)
        val afterThemes = CustomThemesSettings.storedThemes(after)
        val afterActive = AppearanceSettings.panelThemeId(after)
        val beforeActive = AppearanceSettings.panelThemeId(before)
        val beforeFallback = AppearanceSettings.builtInTheme(before)
        val afterFallback = AppearanceSettings.builtInTheme(after)
        val knownThemes = ThemeMode.entries.map(ThemeMode::stored) + afterThemes.keys
        return knownThemes.filter { id ->
            beforeThemes[id] != afterThemes[id] ||
                id == afterActive && afterActive != beforeActive ||
                id == afterFallback.stored && afterFallback != beforeFallback ||
                layoutKeys(id).any { before[it] != after[it] }
        }
    }

    fun isValid(preferences: Preferences, themeId: String, allowDormantLibraryGestures: Boolean = false): Boolean {
        val environments = environments(preferences, themeId, allowDormantLibraryGestures) ?: return false
        return validateConfigurationGestures(
            UiCanvasSettings.sharedGestures(preferences, themeId),
            environments,
            adaptiveLandscape = adaptiveStockSurfaces(preferences, themeId, LANDSCAPE),
        )
    }

    /**
     * Prunes saved assignments only when neither orientation reaches the trigger and all targets.
     * Newly supplied assignments must be reachable and protected stock actions must survive in both orientations.
     */
    fun reconcileLiveLayout(
        before: Preferences,
        candidate: MutablePreferences,
        themeId: String,
        measuredSurface: Pair<UiSurface, UiGestureEnvironment>? = null,
        orientation: ThemeLayoutOrientation = PORTRAIT,
    ): Boolean {
        val environments = environments(candidate, themeId, allowDormantLibraryGestures = false)?.toMutableList() ?: return false
        measuredSurface?.let { (surface, measured) ->
            val catalog = environments[orientation.ordinal].getValue(surface)
            val current = catalog.mounted
            val mounted = current.copy(
                components = current.components intersect measured.components,
                groups = current.groups.filter { it in measured.groups },
                stock = (measured.stock + current.stock).distinctBy { it.slot },
            )
            environments[orientation.ordinal] += surface to catalog.copy(mounted = mounted)
        }
        val previous = UiCanvasSettings.sharedGestures(before, themeId)
        val draft = UiCanvasSettings.sharedGestures(candidate, themeId)
        val retained = draft.surfaces.entries.fold(draft) { profile, (surface, assignments) ->
            val old = previous.surfaces[surface]?.bindings.orEmpty()
            profile.editSurface(surface, assignments.copy(bindings = assignments.bindings.filter { binding ->
                binding !in old || environments.any { it.getValue(surface).supports(binding) }
            }))
        }
        if (!validateConfigurationGestures(
                retained, environments, previous,
                adaptiveLandscape = adaptiveStockSurfaces(candidate, themeId, LANDSCAPE),
            )
        ) return false
        if (retained != draft) {
            val portrait = UiCanvasSettings.savedLayouts(candidate, themeId)
            UiCanvasSettings.store(candidate, themeId, portrait.copy(gestures = retained))
        }
        return true
    }

    private fun environments(
        preferences: Preferences,
        themeId: String,
        allowDormantLibraryGestures: Boolean,
    ): List<Map<UiSurface, ConfigurationGestureEnvironment>>? {
        val tabIds = CustomTabsSettings.definitionsOf(preferences).keys
        return ThemeLayoutOrientation.entries.map { orientation ->
            val canvases = UiCanvasSettings.validatedLayouts(preferences, themeId, orientation) ?: return null
            val storedTabs = LibraryTabsSettings.savedPanelDocument(preferences, themeId, orientation)
                ?.referencedCustomTabIds().orEmpty()
            if (!tabIds.containsAll(storedTabs) || !tabIds.containsAll(canvases.referencedCustomTabIds())) return null
            configurationGestureEnvironments(
                canvases = canvases,
                library = LibraryTabsSettings.panelOf(preferences, themeId, orientation),
                player = nowPlayingPanels.panelOf(preferences, themeId, orientation),
                miniPlayer = miniPlayerPanels.panelOf(preferences, themeId, orientation),
                navigation = bottomNavigationLayouts.panelOf(preferences, themeId, orientation),
                allowDormantLibraryGestures = allowDormantLibraryGestures,
            ) ?: return null
        }
    }

    fun referencesAnyTab(preferences: Preferences, ids: Set<String>): Boolean {
        val themeIds = ThemeMode.entries.map(ThemeMode::stored) + CustomThemesSettings.storedThemes(preferences).keys
        return themeIds.any { themeId ->
            ThemeLayoutOrientation.entries.any { orientation ->
                LibraryTabsSettings.savedPanelDocument(preferences, themeId, orientation)
                    ?.referencedCustomTabIds()?.any { it in ids } == true ||
                    UiCanvasSettings.savedLayouts(preferences, themeId, orientation).referencedCustomTabIds().any { it in ids }
            }
        }
    }

    fun layoutKeys(themeId: String): List<Preferences.Key<String>> =
        ThemeLayoutOrientation.entries.flatMap { layoutKeys(themeId, it) }

    fun adaptiveStockSurfaces(
        preferences: Preferences,
        themeId: String,
        orientation: ThemeLayoutOrientation,
        layouts: UiThemeCanvases = UiCanvasSettings.savedLayouts(preferences, themeId, orientation),
    ): Set<UiSurface> {
        if (orientation != LANDSCAPE) return emptySet()
        val workspace = layouts.panels[UiSurface.LIBRARY_WORKSPACE]
        fun masks(id: String): Boolean = workspace != null &&
            workspace.items.none { it.id == id } && workspace.hiddenStock?.contains(id) != false

        return UiSurface.entries.filterTo(mutableSetOf()) { surface ->
            surface !in layouts.panels && when (surface) {
                UiSurface.LIBRARY -> LibraryTabsSettings.panelKey(themeId, orientation) !in preferences &&
                    !masks("workspace:tabs") && !masks("workspace:toolbar")
                UiSurface.NOW_PLAYING -> nowPlayingPanels.key(themeId, orientation) !in preferences
                UiSurface.MINI_PLAYER -> miniPlayerPanels.key(themeId, orientation) !in preferences && !masks("workspace:mini_player")
                UiSurface.BOTTOM_NAVIGATION -> bottomNavigationLayouts.key(themeId, orientation) !in preferences && !masks("workspace:navigation")
                UiSurface.LIBRARY_WORKSPACE -> true
            }
        }
    }

    private fun layoutKeys(themeId: String, orientation: ThemeLayoutOrientation): List<Preferences.Key<String>> = listOf(
        AppearanceSettings.themeLayoutKey(themeId, orientation), LibraryTabsSettings.panelKey(themeId, orientation),
        nowPlayingPanels.key(themeId, orientation), miniPlayerPanels.key(themeId, orientation),
        bottomNavigationLayouts.key(themeId, orientation), UiCanvasSettings.key(themeId, orientation),
        ThemeOptionsSettings.shapesKey(themeId, orientation), ThemeOptionsSettings.libraryRowsKey(themeId, orientation),
    )

    private fun layoutSnapshot(preferences: Preferences, themeId: String): ThemeLayoutPatch =
        orientationSnapshot(preferences, themeId, PORTRAIT).copy(
            landscape = orientationSnapshot(preferences, themeId, LANDSCAPE).takeUnless { it == ThemeLayoutPatch() }?.let(::Explicit),
        )

    private fun orientationSnapshot(preferences: Preferences, themeId: String, orientation: ThemeLayoutOrientation): ThemeLayoutPatch {
        val canvases = UiCanvasSettings.savedLayouts(preferences, themeId, orientation)
        return ThemeLayoutPatch(
            presentation = AppearanceSettings.savedPresentation(preferences, themeId, orientation)?.let(::Explicit),
            library = LibraryTabsSettings.savedPanel(preferences, themeId, orientation)?.let(::Explicit),
            player = nowPlayingPanels.savedPanel(preferences, themeId, orientation)?.let(::Explicit),
            miniPlayer = miniPlayerPanels.savedPanel(preferences, themeId, orientation)?.let(::Explicit),
            navigation = bottomNavigationLayouts.savedPanel(preferences, themeId, orientation)?.let(::Explicit),
            canvases = canvases.panels.mapValues { Explicit(it.value) },
            gestures = canvases.gestures.takeIf { orientation == PORTRAIT && !it.isEmpty }?.let(::Explicit),
            shapes = ThemeOptionsSettings.savedShapes(preferences, themeId, orientation)?.let(::Explicit),
            libraryRows = ThemeOptionsSettings.savedLibraryRows(preferences, themeId, orientation)?.let(::Explicit),
        )
    }

    private fun mergeSavedTheme(id: String, old: CustomTheme?, change: SavedThemePatch): CustomTheme? {
        if (change.name?.let(::validConfigurationThemeName) == false || change.font is ThemeFontSelection.Imported) return null
        val name = change.name ?: old?.name ?: return null
        val base = change.base ?: old?.base ?: return null
        val font = change.font ?: old?.font ?: ThemeFontSelection.System
        val palette = old?.palette ?: ThemePalette()
        val color = change.palette
        return CustomTheme(
            name, base,
            palette.copy(
                accentRgb = color.accentRgb.merge(palette.accentRgb),
                backgroundRgb = color.backgroundRgb.merge(palette.backgroundRgb),
                surfaceRgb = color.surfaceRgb.merge(palette.surfaceRgb),
                textRgb = color.textRgb.merge(palette.textRgb),
                automaticText = color.automaticText ?: palette.automaticText,
            ),
            font, id,
        ).takeIf(CustomThemesSettings::isValid)
    }

    private fun mergeLayout(preferences: MutablePreferences, themeId: String, change: ThemeLayoutPatch): Boolean {
        if (!mergeOrientation(preferences, themeId, PORTRAIT, change)) return false
        val landscape = change.landscape ?: return true
        val variant = landscape.value
        if (variant == null) {
            layoutKeys(themeId, LANDSCAPE).forEach { preferences.remove(it) }
            return true
        }
        return variant.landscape == null && variant.gestures == null && mergeOrientation(preferences, themeId, LANDSCAPE, variant)
    }

    private fun mergeOrientation(
        preferences: MutablePreferences,
        themeId: String,
        orientation: ThemeLayoutOrientation,
        change: ThemeLayoutPatch,
    ): Boolean {
        if (change.library?.value?.let { panel ->
                val document = LibraryPanelDocument.from(panel)
                val mentioned = panel.tabs.order.filter(::isCustomTabId)
                val available = CustomTabsSettings.definitionsOf(preferences).keys
                !available.containsAll(mentioned) || document.toLayout(mentioned) != panel ||
                    document.toLayout(available) == null
            } == true ||
            change.player?.value?.let {
                it.rows.size != NowPlayingRow.entries.size ||
                    NowPlayingPanelDocument.from(it).toPanel() != it
            } == true ||
            change.miniPlayer?.value?.let { MiniPlayerPanelDocument.from(it).toPanel() != it } == true ||
            change.navigation?.value?.let { BottomNavigationDocument.from(it).toLayout() != it } == true
        ) return false

        val old = orientationSnapshot(preferences, themeId, orientation)
        change.presentation?.takeUnless { it == old.presentation }?.let {
            val key = AppearanceSettings.themeLayoutKey(themeId, orientation)
            val value = it.value
            if (value == null) preferences.remove(key) else preferences[key] = value.stored
        }
        change.library?.takeUnless { it == old.library }?.let { LibraryTabsSettings.storePanel(preferences, themeId, it.value, orientation) }
        change.player?.takeUnless { it == old.player }?.let { nowPlayingPanels.storePanel(preferences, themeId, it.value, orientation) }
        change.miniPlayer?.takeUnless { it == old.miniPlayer }?.let { miniPlayerPanels.storePanel(preferences, themeId, it.value, orientation) }
        change.navigation?.takeUnless { it == old.navigation }?.let { bottomNavigationLayouts.storePanel(preferences, themeId, it.value, orientation) }
        change.shapes?.takeUnless { it == old.shapes }?.let { ThemeOptionsSettings.storeShapes(preferences, themeId, it.value, orientation) }
        change.libraryRows?.takeUnless { it == old.libraryRows }?.let { ThemeOptionsSettings.storeLibraryRows(preferences, themeId, it.value, orientation) }

        if (change.canvases.isEmpty() && change.gestures == null) return true
        val canvasBefore = UiCanvasSettings.savedLayouts(preferences, themeId, orientation)
        val updatedPanels = canvasBefore.panels.toMutableMap()
        for ((surface, entry) in change.canvases) {
            val replacement = entry.value
            if (replacement == null) updatedPanels.remove(surface) else updatedPanels[surface] = replacement
        }
        val gestures = change.gestures.merge(canvasBefore.gestures) ?: UiGestureProfile()
        val updated = canvasBefore.copy(panels = updatedPanels, gestures = gestures)
        if (!updated.isValid) return false
        if (updated != canvasBefore) UiCanvasSettings.store(preferences, themeId, updated, orientation)
        return true
    }

    private fun <T : Any> Explicit<T>?.merge(previous: T?): T? = if (this == null) previous else value
}

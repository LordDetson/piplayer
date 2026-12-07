package io.github.lorddetson.piplayer.settings.librarytabs

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import io.github.lorddetson.piplayer.library.customtabs.isCustomTabId
import io.github.lorddetson.piplayer.settings.AppearanceSettings
import io.github.lorddetson.piplayer.settings.builtInThemeLayout
import io.github.lorddetson.piplayer.settings.SettingsFiles
import io.github.lorddetson.piplayer.settings.ThemeLayoutOrientation
import io.github.lorddetson.piplayer.settings.configuration.ConfigurationThemes
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** The stock order and IDs are independent of resource labels and enum ordinals. */
internal enum class BuiltInLibraryTab(val id: String) {
    SONGS("songs"),
    ALBUMS("albums"),
    ARTISTS("artists"),
    PLAYLISTS("playlists"),
    GENRES("genres"),
    FOLDERS("folders"),
    ;

    companion object {
        val ids = entries.map(BuiltInLibraryTab::id)
    }
}

internal data class LibraryTabLayout(val order: List<String>, val hidden: Set<String>) {
    val visible: List<String> = order.filterNot(hidden::contains)

    /** Old absolute layouts show new tabs separately without moving the saved components. */
    fun absoluteFooterTabs(placedTabs: Collection<String>): List<String> {
        val unplacedCustom = visible.filter { isCustomTabId(it) && it !in placedTabs }
        if (unplacedCustom.isNotEmpty() || placedTabs.isNotEmpty()) return unplacedCustom
        return listOfNotNull(visible.firstOrNull { it in BuiltInLibraryTab.ids })
    }

    /** Activity state from earlier versions used the built-in enum's uppercase names. */
    fun selectedTab(savedId: String?): String {
        val id = BuiltInLibraryTab.entries.firstOrNull { it.name == savedId }?.id ?: savedId
        return id?.takeIf(visible::contains) ?: visible.first()
    }

    companion object {
        val DEFAULT = LibraryTabLayout(BuiltInLibraryTab.ids, emptySet())

        fun fromStored(
            order: List<String>,
            hidden: Set<String>,
            availableIds: List<String> = BuiltInLibraryTab.ids,
        ): LibraryTabLayout {
            require(availableIds.isNotEmpty()) { "A library needs at least one tab" }
            val available = availableIds.toSet()
            val fullOrder = (order.filter(available::contains) + availableIds).distinct()
            val knownHidden = hidden intersect available
            val resolvedHidden = if (knownHidden.size == fullOrder.size) knownHidden - fullOrder.first() else knownHidden
            return LibraryTabLayout(fullOrder, resolvedHidden)
        }
    }
}

internal enum class LibraryTabWrite { STORED, UNKNOWN_TAB, OUT_OF_BOUNDS, LAST_VISIBLE, THEME_CHANGED, INVALID_LAYOUT, WRITE_FAILED }

internal data class LibraryPanelState(val themeId: String, val layout: LibraryPanelLayout)

/** The library editor's tab order and visibility in the backed-up settings file (library.md §6.1). */
internal class LibraryTabsSettings(private val file: DataStore<Preferences>) {
    constructor(context: Context) : this(SettingsFiles.settings(context))

    val panel: Flow<LibraryPanelState> = panel(ThemeLayoutOrientation.PORTRAIT)
    val layout: Flow<LibraryTabLayout> = panel.map { it.layout.tabs }.distinctUntilChanged()

    fun panel(orientation: ThemeLayoutOrientation): Flow<LibraryPanelState> =
        file.data.map { panelOf(it, orientation) }.distinctUntilChanged()

    /** Moves [id] to its final index in the editor, whose order includes hidden rows. */
    suspend fun move(id: String, toIndex: Int, orientation: ThemeLayoutOrientation = ThemeLayoutOrientation.PORTRAIT): LibraryTabWrite =
        moveTo(id, orientation = orientation) { toIndex }

    /** Moves a visible tab to the current position of another visible tab. */
    suspend fun moveToTab(
        id: String,
        target: String,
        themeId: String? = null,
        orientation: ThemeLayoutOrientation = ThemeLayoutOrientation.PORTRAIT,
    ): LibraryTabWrite = moveTo(id, themeId, orientation) { layout ->
        layout.order.indexOf(target).takeIf { id in layout.visible && target in layout.visible }
    }

    private suspend fun moveTo(
        id: String,
        themeId: String? = null,
        orientation: ThemeLayoutOrientation,
        destination: (LibraryTabLayout) -> Int?,
    ): LibraryTabWrite = update(themeId, orientation) { preferences, panel ->
        val layout = panel.layout.tabs
        val from = layout.order.indexOf(id)
        if (from < 0) return@update LibraryTabWrite.UNKNOWN_TAB
        val toIndex = destination(layout) ?: return@update LibraryTabWrite.UNKNOWN_TAB
        if (toIndex !in layout.order.indices) return@update LibraryTabWrite.OUT_OF_BOUNDS
        if (from != toIndex) {
            val reordered = layout.order.moved(from, toIndex)
            storePanel(preferences, panel.themeId, panel.layout.copy(tabs = layout.copy(order = reordered)), orientation)
        }
        LibraryTabWrite.STORED
    }

    suspend fun setVisible(
        id: String,
        visible: Boolean,
        themeId: String? = null,
        orientation: ThemeLayoutOrientation = ThemeLayoutOrientation.PORTRAIT,
    ): LibraryTabWrite = update(themeId, orientation) { preferences, panel ->
        val layout = panel.layout.tabs
        if (id !in layout.order) return@update LibraryTabWrite.UNKNOWN_TAB
        if (!visible && layout.visible.singleOrNull() == id) return@update LibraryTabWrite.LAST_VISIBLE
        val hidden = if (visible) layout.hidden - id else layout.hidden + id
        if (hidden != layout.hidden) {
            storePanel(preferences, panel.themeId, panel.layout.copy(tabs = layout.copy(hidden = hidden)), orientation)
        }
        LibraryTabWrite.STORED
    }

    suspend fun moveButton(
        id: String,
        target: String,
        themeId: String,
        orientation: ThemeLayoutOrientation = ThemeLayoutOrientation.PORTRAIT,
    ): LibraryTabWrite = update(themeId, orientation) { preferences, panel ->
        val buttons = panel.layout.buttons
        if (id !in buttons.visible || target !in buttons.visible) return@update LibraryTabWrite.UNKNOWN_TAB
        if (id != target) {
            val reordered = buttons.order.moved(buttons.order.indexOf(id), buttons.order.indexOf(target))
            storePanel(preferences, themeId, panel.layout.copy(buttons = buttons.copy(order = reordered)), orientation)
        }
        LibraryTabWrite.STORED
    }

    suspend fun setButtonVisible(
        id: String,
        visible: Boolean,
        themeId: String,
        orientation: ThemeLayoutOrientation = ThemeLayoutOrientation.PORTRAIT,
    ): LibraryTabWrite = update(themeId, orientation) { preferences, panel ->
        val buttons = panel.layout.buttons
        if (id !in buttons.order) return@update LibraryTabWrite.UNKNOWN_TAB
        val hidden = if (visible) buttons.hidden - id else buttons.hidden + id
        if (hidden != buttons.hidden) {
            storePanel(preferences, themeId, panel.layout.copy(buttons = buttons.copy(hidden = hidden)), orientation)
        }
        LibraryTabWrite.STORED
    }

    private suspend fun update(
        themeId: String?,
        orientation: ThemeLayoutOrientation,
        change: (MutablePreferences, LibraryPanelState) -> LibraryTabWrite,
    ): LibraryTabWrite {
        var result = LibraryTabWrite.WRITE_FAILED
        val stored = SettingsFiles.edit(file) { preferences ->
            val panel = panelOf(preferences, orientation)
            if (themeId != null && themeId != panel.themeId) {
                result = LibraryTabWrite.THEME_CHANGED
                return@edit
            }
            val candidate = preferences.toMutablePreferences()
            result = change(candidate, panel)
            if (result != LibraryTabWrite.STORED || candidate == preferences) return@edit
            if (ConfigurationThemes.reconcileLiveLayout(preferences, candidate, panel.themeId)) {
                preferences.asMap().keys.minus(candidate.asMap().keys).forEach { preferences.remove(it) }
                preferences += candidate
            } else {
                result = LibraryTabWrite.INVALID_LAYOUT
            }
        }
        return if (stored == null) LibraryTabWrite.WRITE_FAILED else result
    }

    companion object {
        private const val PANEL_PREFIX = "library_panel_"

        fun panelOf(preferences: Preferences, orientation: ThemeLayoutOrientation = ThemeLayoutOrientation.PORTRAIT): LibraryPanelState {
            val themeId = AppearanceSettings.panelThemeId(preferences)
            return LibraryPanelState(themeId, panelOf(preferences, themeId, orientation))
        }

        fun panelOf(preferences: Preferences, themeId: String, orientation: ThemeLayoutOrientation = ThemeLayoutOrientation.PORTRAIT): LibraryPanelLayout {
            val known = CustomTabsSettings.definitionsOf(preferences).keys
            savedPanelDocument(preferences, themeId, orientation)?.toLayout(known)?.let { return it }
            val fallback = builtInThemeLayout(orientation.stockPanelThemeId(preferences, themeId))?.library ?: LibraryPanelLayout()
            val tabs = fallback.tabs
            return fallback.copy(tabs = LibraryTabLayout.fromStored(tabs.order, tabs.hidden, BuiltInLibraryTab.ids + known))
        }

        fun savedPanel(preferences: Preferences, themeId: String, orientation: ThemeLayoutOrientation = ThemeLayoutOrientation.PORTRAIT): LibraryPanelLayout? =
            savedPanelDocument(preferences, themeId, orientation)?.toLayout(CustomTabsSettings.definitionsOf(preferences).keys)

        fun savedPanelDocument(preferences: Preferences, themeId: String, orientation: ThemeLayoutOrientation = ThemeLayoutOrientation.PORTRAIT): LibraryPanelDocument? = try {
            preferences[panelKey(themeId, orientation)]?.let { Json.decodeFromString<LibraryPanelDocument>(it) }
        } catch (_: SerializationException) {
            null
        }

        fun panelReferences(preferences: Preferences, themeId: String, id: String, orientation: ThemeLayoutOrientation = ThemeLayoutOrientation.PORTRAIT): Boolean =
            savedPanelDocument(preferences, themeId, orientation)?.referencesTab(id) == true

        fun storePanel(
            preferences: MutablePreferences,
            themeId: String,
            layout: LibraryPanelLayout?,
            orientation: ThemeLayoutOrientation = ThemeLayoutOrientation.PORTRAIT,
        ) {
            val key = panelKey(themeId, orientation)
            if (layout == null) preferences.remove(key)
            else preferences[key] = Json.encodeToString(LibraryPanelDocument.from(layout))
        }

        fun panelKey(themeId: String, orientation: ThemeLayoutOrientation = ThemeLayoutOrientation.PORTRAIT) =
            stringPreferencesKey(PANEL_PREFIX + orientation.storageId(themeId))

        fun themeForKey(key: String): String? = key.takeIf { it.startsWith(PANEL_PREFIX) }
            ?.removePrefix(PANEL_PREFIX)?.let { ThemeLayoutOrientation.themeId(it) }

        private fun List<String>.moved(from: Int, to: Int): List<String> = toMutableList().apply { add(to, removeAt(from)) }
    }
}

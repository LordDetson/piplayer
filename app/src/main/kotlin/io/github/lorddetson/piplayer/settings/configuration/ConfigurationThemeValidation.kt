package io.github.lorddetson.piplayer.settings.configuration

import io.github.lorddetson.piplayer.library.customtabs.isCustomTabId
import io.github.lorddetson.piplayer.settings.BottomDestination
import io.github.lorddetson.piplayer.settings.BottomNavigationLayout
import io.github.lorddetson.piplayer.settings.MiniPlayerElement
import io.github.lorddetson.piplayer.settings.MiniPlayerPanel
import io.github.lorddetson.piplayer.settings.NowPlayingElement
import io.github.lorddetson.piplayer.settings.NowPlayingPanel
import io.github.lorddetson.piplayer.settings.NowPlayingRow
import io.github.lorddetson.piplayer.settings.ThemeLayoutOrientation.LANDSCAPE
import io.github.lorddetson.piplayer.settings.UiBuiltInGesture
import io.github.lorddetson.piplayer.settings.UiCanvasItem
import io.github.lorddetson.piplayer.settings.UiCanvasLayout
import io.github.lorddetson.piplayer.settings.UiGestureAction
import io.github.lorddetson.piplayer.settings.UiGestureActionId
import io.github.lorddetson.piplayer.settings.UiGestureBinding
import io.github.lorddetson.piplayer.settings.UiGestureEnvironment
import io.github.lorddetson.piplayer.settings.UiGestureProfile
import io.github.lorddetson.piplayer.settings.UiSurface
import io.github.lorddetson.piplayer.settings.UiThemeCanvases
import io.github.lorddetson.piplayer.settings.librarytabs.BuiltInLibraryTab
import io.github.lorddetson.piplayer.settings.librarytabs.LibraryButton
import io.github.lorddetson.piplayer.settings.librarytabs.LibraryPanelLayout
import io.github.lorddetson.piplayer.ui.customization.stockGesture
import io.github.lorddetson.piplayer.ui.customization.workspaceSlotFor
import io.github.lorddetson.piplayer.ui.player.AudioFormatField
import io.github.lorddetson.piplayer.ui.player.TrackField
import io.github.lorddetson.piplayer.ui.player.canvasId
import io.github.lorddetson.piplayer.ui.player.nextCoverGesture
import io.github.lorddetson.piplayer.ui.player.previousCoverGesture
import io.github.lorddetson.piplayer.ui.player.queueCoverGesture

private val workspaceBlocks = setOf(
    "workspace:toolbar", "workspace:tabs", "workspace:content", "workspace:mini_player", "workspace:navigation",
)
private val stockTabComponents = BuiltInLibraryTab.ids.mapTo(mutableSetOf()) { "tab:$it" }
private val libraryButtonIds = LibraryButton.ids.mapTo(mutableSetOf()) { "library:$it" }
private val navigationIds = BottomDestination.entries.mapTo(mutableSetOf()) { "nav:${it.id}" }
private val nowPlayingIds = NowPlayingElement.entries.mapTo(mutableSetOf(), NowPlayingElement::canvasId)
private val nowTrackIds = TrackField.entries.mapTo(mutableSetOf(), TrackField::nowPlayingId)
private val nowAudioIds = AudioFormatField.entries.mapTo(mutableSetOf(), AudioFormatField::canvasId) + "now:audio_badge"
private val miniIds = MiniPlayerElement.entries.mapTo(mutableSetOf()) { "mini:${it.id}" }
private val miniTrackIds = TrackField.entries.mapTo(mutableSetOf(), TrackField::miniPlayerId)
private val globalClicks = navigationIds + setOf(
    "library:settings", "now:queue", "now:previous", "now:play_pause", "now:next", "now:shuffle", "now:repeat",
    "now:timer", "now:stop_after", "now:equalizer",
)
private val nowClicks = NowPlayingElement.entries.filter { it.initialRow != NowPlayingRow.CONTENT }
    .map(NowPlayingElement::canvasId) + listOf(TrackField.ARTIST.nowPlayingId, TrackField.ALBUM.nowPlayingId)

private data class SurfaceComponents(
    val catalog: Set<String>,
    val native: Set<String>,
    val clicks: Set<String> = emptySet(),
    val contexts: Set<String> = emptySet(),
)

internal data class ConfigurationGestureEnvironment(
    val mounted: UiGestureEnvironment,
    val references: UiGestureEnvironment,
    val known: Set<String>,
    val clicks: Set<String>,
) {
    fun supports(binding: UiGestureBinding): Boolean {
        val target = binding.action.targetId
        return references.reaches(binding.slot.target) && binding.timelines.all { references.reaches(it.target) } &&
            (target == null || target in known && (binding.action.id != UiGestureActionId.STOCK_CLICK || target in clicks))
    }
}

/** Builds the stock and placed component spaces after inheritance and workspace masking. */
internal fun configurationGestureEnvironments(
    canvases: UiThemeCanvases,
    library: LibraryPanelLayout,
    player: NowPlayingPanel,
    miniPlayer: MiniPlayerPanel,
    navigation: BottomNavigationLayout,
    allowDormantLibraryGestures: Boolean,
    surfaces: List<UiSurface> = UiSurface.entries,
): Map<UiSurface, ConfigurationGestureEnvironment>? {
    if (!canvases.isValid) return null

    val workspace = effectiveComponents(workspaceBlocks, canvases.panels[UiSurface.LIBRARY_WORKSPACE])
    val result = mutableMapOf<UiSurface, ConfigurationGestureEnvironment>()
    for (surface in surfaces) {
        val source = when (surface) {
            UiSurface.LIBRARY -> {
                val libraryTabIds = library.tabs.order.mapTo(mutableSetOf()) { "tab:$it" }
                val tabs = library.tabs.visible.map { "tab:$it" }
                val buttons = library.buttons.visible.map { "library:$it" }
                val controls = libraryTabIds + libraryButtonIds
                SurfaceComponents(
                    controls + "library:title", (tabs + buttons).toSet() + "library:title",
                    clicks = controls, contexts = controls,
                )
            }
            UiSurface.NOW_PLAYING -> SurfaceComponents(
                nowPlayingIds + nowTrackIds + nowAudioIds,
                NowPlayingElement.entries.filterNot(player.hidden::contains).flatMap {
                    when (it) {
                        NowPlayingElement.TRACK_INFO -> nowTrackIds + it.canvasId
                        NowPlayingElement.FORMAT -> nowAudioIds + it.canvasId
                        else -> setOf(it.canvasId)
                    }
                }.toSet(),
                clicks = nowClicks.toSet(),
                contexts = nowPlayingIds,
            )
            UiSurface.MINI_PLAYER -> SurfaceComponents(
                miniIds + miniTrackIds,
                (miniPlayer.visible + listOf(MiniPlayerElement.PROGRESS).filterNot(miniPlayer.hidden::contains)).flatMap {
                    if (it == MiniPlayerElement.TRACK_INFO) miniTrackIds + "mini:${it.id}" else setOf("mini:${it.id}")
                }.toSet(),
                clicks = miniTrackIds + setOf("mini:cover", "mini:track_info", "mini:play_pause"),
                contexts = miniIds,
            )
            UiSurface.BOTTOM_NAVIGATION -> SurfaceComponents(
                navigationIds, navigation.visible.mapTo(mutableSetOf()) { "nav:${it.id}" },
                clicks = navigationIds, contexts = navigationIds,
            )
            UiSurface.LIBRARY_WORKSPACE -> SurfaceComponents(workspaceBlocks, workspaceBlocks)
        }
        val known = source.catalog + globalClicks
        val layout = canvases.panels[surface]
        if (layout != null && !known.containsAll(
                layout.items.map(UiCanvasItem::id) + layout.hiddenStock.orEmpty() + layout.groups.flatten() + layout.labelDisplays.keys,
            )
        ) return null

        val hiddenCustomTabs = if (surface == UiSurface.LIBRARY) {
            library.tabs.hidden.filter(::isCustomTabId).mapTo(mutableSetOf()) { "tab:$it" }
        } else emptySet()
        val mounted = effectiveComponents(source.native, layout) - hiddenCustomTabs
        val absoluteLibrary = surface == UiSurface.LIBRARY && layout != null && layout.hiddenStock == null
        val footerTabs = if (absoluteLibrary) {
            val placed = mounted.filter { it.startsWith("tab:") }.map { it.removePrefix("tab:") }
            library.tabs.absoluteFooterTabs(placed).map { "tab:$it" }
        } else emptyList()
        val panelComponents = mounted + footerTabs
        val visible = panelComponents.filterTo(mutableSetOf()) { id ->
            when (surface) {
                UiSurface.LIBRARY -> id !in source.catalog || workspaceSlotFor(id) in workspace
                UiSurface.MINI_PLAYER -> "workspace:mini_player" in workspace
                UiSurface.BOTTOM_NAVIGATION -> "workspace:navigation" in workspace
                else -> true
            }
        }
        val clicks = source.clicks + globalClicks
        // Native labels do not open a context menu, while floating controls do unless they preserve child gestures.
        val contexts = source.contexts + (layout?.items.orEmpty().map(UiCanvasItem::id) - workspaceBlocks)
        // Keep saved gestures on optional footer tabs even when the current layout does not show them.
        val dormantFooter = stockTabComponents.takeIf { absoluteLibrary && mounted.none(it::contains) }.orEmpty()
        val inactiveFooter = dormantFooter - visible
        val stock = clicks.map { component ->
            stockGesture(component, UiBuiltInGesture.TAP, UiGestureAction(UiGestureActionId.STOCK_CLICK, targetId = component))
        } + contexts.map { component ->
            stockGesture(component, UiBuiltInGesture.LONG_PRESS, UiGestureAction(UiGestureActionId.CONTEXT_MENU, targetId = component))
        } + if (surface == UiSurface.NOW_PLAYING) listOf(previousCoverGesture, nextCoverGesture, queueCoverGesture) else emptyList()
        val activeStock = stock.filterNot { binding -> binding.slot.target.members.any(inactiveFooter::contains) }
        val environment = UiGestureEnvironment(visible, layout?.groups.orEmpty(), activeStock)
        // A hidden whole panel keeps its optional gestures. Standalone packages also historically kept these on masked library strips.
        val referenceComponents = when (surface) {
            UiSurface.MINI_PLAYER, UiSurface.BOTTOM_NAVIGATION -> panelComponents
            UiSurface.LIBRARY -> if (allowDormantLibraryGestures) panelComponents else visible
            else -> visible
        }
        val references = environment.copy(components = referenceComponents + hiddenCustomTabs + dormantFooter)
        result[surface] = ConfigurationGestureEnvironment(environment, references, known, clicks)
    }
    return result
}

internal fun validateConfigurationGestures(
    profile: UiGestureProfile,
    variants: List<Map<UiSurface, ConfigurationGestureEnvironment>>,
    previous: UiGestureProfile = profile,
    adaptiveLandscape: Set<UiSurface> = emptySet(),
): Boolean {
    for (surface in profile.surfaces.keys + previous.surfaces.keys) {
        val assignments = profile.surfaces[surface]
        val environments = variants.map { it.getValue(surface) }
        if (assignments?.unbound.orEmpty().any { slot -> environments.none { it.known.containsAll(slot.target.members) } }) return false
        if (assignments?.bindings.orEmpty().any { binding -> environments.none { it.supports(binding) } }) return false
        for ((index, environment) in environments.withIndex()) {
            if (surface in adaptiveLandscape && index == LANDSCAPE.ordinal) {
                val mounted = environment.mounted
                val active = profile.withAdaptiveStockFallback(surface, mounted)
                val reachable = mounted.copy(stock = mounted.stock.filter { mounted.reaches(it.slot.target) })
                if (active.validate(surface, reachable) != null) return false
                continue
            }
            val active = profile.withCompleteAssignments(surface, environment.mounted)
            // Check the previous and proposed displacements even if a replacement is dormant here.
            if (active.validate(surface, environment.mounted, previous = profile) != null ||
                previous != profile && active.validate(surface, environment.mounted, previous = previous) != null
            ) return false
        }
    }
    return true
}

private fun effectiveComponents(native: Set<String>, layout: UiCanvasLayout?): Set<String> {
    if (layout == null) return native
    val placed = layout.items.mapTo(mutableSetOf(), UiCanvasItem::id)
    val hidden = layout.hiddenStock
    return if (hidden == null) placed else (native - hidden) + placed
}

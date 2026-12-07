package io.github.lorddetson.piplayer.settings

import io.github.lorddetson.piplayer.library.customtabs.customTabIdForComponent
import io.github.lorddetson.piplayer.settings.configuration.configurationGestureEnvironments
import io.github.lorddetson.piplayer.settings.librarytabs.BuiltInLibraryTab
import io.github.lorddetson.piplayer.settings.librarytabs.LibraryPanelLayout

internal fun UiThemeCanvases.referencedCustomTabIds(): Set<String> = buildSet {
    fun record(id: String) { customTabIdForComponent(id)?.let(::add) }
    for (panel in panels.values) {
        panel.items.forEach { record(it.id) }
        panel.hiddenStock.orEmpty().forEach(::record)
        panel.groups.flatten().forEach(::record)
        panel.labelDisplays.keys.forEach(::record)
    }
    for (surface in gestures.surfaces.values) {
        surface.slots.flatMap { it.target.members }.forEach(::record)
        for (binding in surface.bindings) {
            binding.action.targetId?.let(::record)
            binding.timelines.flatMap { it.target.members }.forEach(::record)
        }
    }
}

internal data class TabCanvasProjection(val panel: LibraryPanelLayout, val canvases: UiThemeCanvases)

/** Restores stock slots required by either orientation and keeps surviving shared assignments. */
internal fun UiGestureProfile.retainTabProjection(projections: List<UiGestureProfile>): UiGestureProfile =
    surfaces.entries.fold(this) { result, (surface, original) ->
        val remaining = projections.map { it.surfaces[surface] ?: UiSurfaceGestures() }
        val restored = remaining.flatMap { it.bindings }.filterNot(original.bindings::contains).distinctBy(UiGestureBinding::slot)
        val restoredSlots = restored.mapTo(mutableSetOf(), UiGestureBinding::slot)
        val bindings = original.bindings.filter { binding ->
            binding.slot !in restoredSlots && remaining.all { binding in it.bindings }
        } + restored
        val unbound = original.unbound.filterTo(mutableSetOf()) { slot ->
            slot !in restoredSlots && remaining.all { slot in it.unbound }
        }
        result.editSurface(surface, UiSurfaceGestures(bindings, unbound))
    }

/** Removes tabs and their dependent assignments together. Each surviving gesture keeps its original target. */
internal fun UiThemeCanvases.withoutCustomTabs(
    panel: LibraryPanelLayout,
    remove: (String) -> Boolean,
): TabCanvasProjection {
    var library = panel.withoutTabs(remove)
    if (referencedCustomTabIds().none(remove)) return TabCanvasProjection(library, this)

    fun removeComponent(id: String): Boolean = customTabIdForComponent(id)?.let(remove) == true
    val layouts = panels.mapValues { (_, layout) ->
        layout.copy(
            items = layout.items.filterNot { removeComponent(it.id) },
            hiddenStock = layout.hiddenStock?.filterNot(::removeComponent)?.toSet(),
            groups = layout.groups.filterNot { group -> group.any(::removeComponent) },
            labelDisplays = layout.labelDisplays.filterKeys { !removeComponent(it) },
        )
    }.toMutableMap()
    val header = layouts[UiSurface.LIBRARY]
    val previous = panels[UiSurface.LIBRARY]
    if (header != null && previous != null && header.availableComponents(library).none { it.startsWith("tab:") } &&
        previous.availableComponents(panel).any(::removeComponent)
    ) {
        val fallback = library.tabs.order.first { it in BuiltInLibraryTab.ids }
        library = library.copy(tabs = library.tabs.copy(hidden = library.tabs.hidden - fallback))
        val fallbackId = "tab:$fallback"
        val hidden = header.hiddenStock
        layouts[UiSurface.LIBRARY] = if (hidden == null) {
            val index = previous.items.indexOfFirst { removeComponent(it.id) }
            val items = header.items.toMutableList().apply { add(index, UiCanvasItem(fallbackId, previous.items[index].bounds)) }
            header.copy(items = items)
        } else {
            header.copy(hiddenStock = hidden - fallbackId)
        }
    }
    var profile = gestures
    for ((surface, current) in gestures.surfaces) {
        val removed = current.bindings.filter { binding ->
            binding.slot.target.members.any(::removeComponent) || binding.action.targetId?.let(::removeComponent) == true ||
                binding.timelines.any { it.target.members.any(::removeComponent) }
        }
        val pruned = current.copy(
            bindings = current.bindings - removed.toSet(),
            unbound = current.unbound.filterNot { it.target.members.any(::removeComponent) }.toSet(),
        )
        profile = profile.editSurface(surface, pruned)
        if (removed.isEmpty()) continue
        val environment = configurationGestureEnvironments(
            UiThemeCanvases(layouts), library,
            NowPlayingPanel.DEFAULT, MiniPlayerPanel(), BottomNavigationLayout(),
            allowDormantLibraryGestures = false, surfaces = listOf(surface),
        )?.get(surface)?.mounted ?: continue
        profile = profile.restoreStockActions(surface, environment, removed.map(UiGestureBinding::action).distinct())
    }
    return TabCanvasProjection(library, copy(panels = layouts, gestures = profile))
}

private fun UiCanvasLayout?.availableComponents(panel: LibraryPanelLayout): Set<String> {
    if (this == null) return panel.components()
    val placed = items.mapTo(mutableSetOf(), UiCanvasItem::id)
    val hidden = hiddenStock ?: return placed
    return (panel.components() - hidden) + placed
}

private fun LibraryPanelLayout.components(): Set<String> =
    (tabs.visible.map { "tab:$it" } + buttons.visible.map { "library:$it" } + "library:title").toSet()

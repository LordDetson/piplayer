package io.github.lorddetson.piplayer.library.lists

import io.github.lorddetson.piplayer.library.db.FolderKey

internal data class FolderBranch(
    val entry: FolderEntry,
    val key: FolderKey,
    val depth: Int,
    val hasChildren: Boolean,
    val expanded: Boolean,
)

/** Ordered adjacency from the same snapshot as the folder levels. Project only branches currently visible. */
internal class FolderTree(
    private val roots: List<FolderEntry>,
    private val children: Map<FolderKey, List<FolderEntry>>,
) {
    fun visible(expanded: Set<FolderKey>): List<FolderBranch> = buildList {
        val levels = ArrayDeque<Iterator<FolderEntry>>()
        levels.addLast(roots.iterator())
        while (levels.isNotEmpty()) {
            val siblings = levels.last()
            if (!siblings.hasNext()) {
                levels.removeLast()
                continue
            }
            val entry = siblings.next()
            val key = FolderKey(entry.volume, entry.relativePath)
            val descendants = children[key]
            val visibleChildren = descendants?.takeIf { key in expanded }
            add(FolderBranch(entry, key, levels.lastIndex, descendants != null, visibleChildren != null))
            if (visibleChildren != null) levels.addLast(visibleChildren.iterator())
        }
    }
}

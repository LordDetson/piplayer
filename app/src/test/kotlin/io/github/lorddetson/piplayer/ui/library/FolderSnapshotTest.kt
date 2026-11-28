package io.github.lorddetson.piplayer.ui.library

import io.github.lorddetson.piplayer.library.db.FolderKey
import io.github.lorddetson.piplayer.library.lists.FolderLevels
import io.github.lorddetson.piplayer.library.lists.FolderSongs
import io.github.lorddetson.piplayer.settings.FoldersMode
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class FolderSnapshotTest {
    @Test
    fun `identical level pages ignore adjacency and tree expansion reuses cached adjacency`() {
        val volume = FolderLevels.PRIMARY
        val parent = FolderKey(volume, "Parent/")
        val levels = FolderLevels(listOf(FolderSongs(volume, "Parent/Child/", 1)))
        val top = levels.top()
        val level = FolderPage(FolderKey(volume, ""), exists = true, top.entries, searching = false)
        var built = 0
        fun snapshot() = FolderSnapshot(level.copy(), lazy {
            built++
            levels.tree(top = top)
        })

        val original = snapshot()
        assertThat(original.present(FoldersMode.LEVELS, emptySet()))
            .isEqualTo(snapshot().present(FoldersMode.LEVELS, emptySet()))
        assertThat(built).isZero()

        assertThat(original.present(FoldersMode.TREE, emptySet()).branches?.map { it.key }).containsExactly(parent)
        assertThat(original.present(FoldersMode.TREE, setOf(parent)).branches?.map { it.key })
            .containsExactly(parent, FolderKey(volume, "Parent/Child/"))
        assertThat(original.present(FoldersMode.LEVELS, emptySet())).isEqualTo(level)
        assertThat(original.present(FoldersMode.TREE, emptySet()).branches?.map { it.key }).containsExactly(parent)
        assertThat(built).isEqualTo(1)
    }
}

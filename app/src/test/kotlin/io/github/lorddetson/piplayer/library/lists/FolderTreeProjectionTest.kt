package io.github.lorddetson.piplayer.library.lists

import io.github.lorddetson.piplayer.library.db.FolderKey
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class FolderTreeProjectionTest {
    private val primary = FolderLevels.PRIMARY
    private val card = "1234-5678"
    private val levels = FolderLevels(
        listOf(
            FolderSongs(primary, "", 1),
            FolderSongs(primary, "Music/2 Album/CD 1/", 2),
            FolderSongs(primary, "Music/10 Album/", 3),
            FolderSongs(primary, "Download/", 1),
            FolderSongs(card, "Music/Card tracks/", 4),
            FolderSongs(card, "No visible tracks/", 0),
        ),
    )

    @Test
    fun `toggling a path on one volume never exposes the same path on another`() {
        val tree = levels.tree()
        val volumes = setOf(FolderKey(primary, ""), FolderKey(card, ""))
        assertThat(tree.visible(emptySet()).map { it.key }).containsExactly(FolderKey(primary, ""), FolderKey(card, ""))

        val opened = tree.visible(volumes + FolderKey(primary, "Music/"))
        assertThat(opened.map { it.key }).containsExactly(
            FolderKey(primary, ""), FolderKey(primary, "Download/"), FolderKey(primary, "Music/"),
            FolderKey(primary, "Music/2 Album/"), FolderKey(primary, "Music/10 Album/"),
            FolderKey(card, ""), FolderKey(card, "Music/"),
        )
        assertThat(opened.map { it.depth }).containsExactly(0, 1, 1, 2, 2, 0, 1)
        assertThat(opened.map { it.entry.songs }).containsExactly(7, 1, 5, 2, 3, 4, 4)
        assertThat(opened.last().hasChildren).isTrue()
        assertThat(opened.last().expanded).isFalse()
        assertThat(opened[1].hasChildren).isFalse()
    }

    @Test
    fun `reverse order reverses siblings at each level and keeps parents before children`() {
        val expanded = setOf(FolderKey(primary, ""), FolderKey(primary, "Music/"), FolderKey(primary, "Music/2 Album/"))
        val reversed = levels.tree(reversed = true).visible(expanded)
        assertThat(reversed.map { it.entry.relativePath }).containsExactly(
            "", "", "Music/", "Music/10 Album/", "Music/2 Album/", "Music/2 Album/CD 1/", "Download/",
        )
        assertThat(reversed.first().key).isEqualTo(FolderKey(card, ""))
        assertThat(reversed.filter { it.depth == 2 }.map { it.entry })
            .containsExactlyElementsOf(levels.children(primary, "Music/", reversed = true))
    }

    @Test
    fun `one volume exposes its children while a root only volume keeps its direct songs`() {
        val oneVolume = FolderLevels(listOf(FolderSongs(primary, "", 2), FolderSongs(primary, "Music/Album/", 1)))
        assertThat(oneVolume.top().folder).isEqualTo(primary to "")
        assertThat(oneVolume.tree().visible(emptySet()).map { it.entry.relativePath }).containsExactly("Music/")

        val rootOnly = FolderLevels(listOf(FolderSongs(primary, "", 2)))
        assertThat(rootOnly.top().folder).isEqualTo(primary to "")
        assertThat(rootOnly.ownSongs(primary, "")).isEqualTo(2)
        assertThat(rootOnly.tree().visible(setOf(FolderKey(primary, "")))).isEmpty()
    }

    @Test
    fun `a large closed branch stays one row and reopening restores its expanded descendants`() {
        val large = FolderLevels((1..4_000).map { FolderSongs(primary, "Music/Album $it/Disc/", 1) }).tree()
        val parent = FolderKey(primary, "Music/")
        val child = FolderKey(primary, "Music/Album 4000/")
        assertThat(large.visible(emptySet()).map { it.key }).containsExactly(parent)
        assertThat(large.visible(setOf(child)).map { it.key }).containsExactly(parent)
        val reopened = large.visible(setOf(parent, child))
        assertThat(reopened).hasSize(4_002)
        assertThat(reopened.takeLast(2).map { it.key.relativePath }).containsExactly(child.relativePath, "${child.relativePath}Disc/")
    }
}

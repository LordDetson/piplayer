package io.github.lorddetson.piplayer.playback.lyrics

import java.io.ByteArrayInputStream
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class SidecarLyricsSourceTest {

    @Test
    fun usesActualIdsForEachDescendantAndTheAdjacentExactName(): Unit = runBlocking {
        val storage = Storage(grant("primary:Music")).apply {
            child("primary:Music", "Album", directory = true, id = "returned-folder-id")
            child("returned-folder-id", "One.mix.flac", directory = false, id = "returned-audio-id")
            child("returned-folder-id", "One.mix.lrc", directory = false, id = "returned-lyrics-id")
            contents["returned-lyrics-id"] = "\uFEFF[00:02]One".toByteArray()
        }

        assertThat(source(storage).read("external_primary", "Music/Album/", "One.mix.flac"))
            .isEqualTo("[00:02]One")
        assertThat(storage.lookups).containsExactly(
            "primary:Music" to setOf("Album"),
            "returned-folder-id" to setOf("One.mix.flac", "One.mix.lrc"),
        )
        assertThat(storage.opens).containsExactly("returned-lyrics-id")
    }

    @Test
    fun cannotCrossVolumesOrSiblingPathsOrFollowTraversal(): Unit = runBlocking {
        val storage = Storage(grant("primary:Music"))
        val source = source(storage)

        assertThat(source.read("1234-ABCD", "Music/", "One.mp3")).isNull()
        assertThat(source.read("external_primary", "Musical/", "One.mp3")).isNull()
        assertThat(source.read("external_primary", "music/", "One.mp3")).isNull()
        assertThat(source.read("external_primary", "Music/../", "One.mp3")).isNull()
        assertThat(source.read("external_primary", "Music//Other/", "One.mp3")).isNull()
        assertThat(source.read("external_primary", "Music/", "../One.mp3")).isNull()
        assertThat(storage.lookups).isEmpty()
        assertThat(SidecarPaths.tree("primary:Music/../../Other")).isNull()
        assertThat(SidecarPaths.tree("primary:/Music")).isNull()
        assertThat(SidecarPaths.tree("other:Music")).isNull()
    }

    @Test
    fun ignoresRevokedGrantAndFallsBackToAnotherPersistedGrantForTheSameVolume(): Unit = runBlocking {
        val narrow = grant("1234-AbCd:Music/Album")
        val broad = grant("1234-abcd:Music")
        val storage = Storage(broad, narrow).apply {
            persisted.remove(narrow)
            child("1234-abcd:Music", "Album", directory = true, id = "album-id")
            child("album-id", "One.mp3", directory = false, id = "audio-id")
            child("album-id", "One.lrc", directory = false, id = "file-id")
            contents["file-id"] = "\uFEFF[00:02]One".toByteArray(Charsets.UTF_16LE)
        }
        val source = source(storage)

        assertThat(source.read("1234-abcd", "Music/Album/", "One.mp3")).isEqualTo("[00:02]One")
        assertThat(storage.lookups).containsExactly("1234-abcd:Music" to setOf("Album"), "album-id" to setOf("One.mp3", "One.lrc"))
        storage.persisted.clear()
        storage.lookups.clear()
        assertThat(source.read("1234-abcd", "Music/Album/", "One.mp3")).isNull()
        assertThat(storage.lookups).isEmpty()
    }

    @Test
    fun prefersTheDeepestGrantAndTriesAnAncestorWhenThatTreeIsUnavailable(): Unit = runBlocking {
        val narrow = grant("primary:Music/Album")
        val broad = grant("primary:Music")
        val storage = Storage(broad, narrow).apply {
            child("primary:Music", "Album", directory = true, id = "album-id")
            child("album-id", "One.mp3", directory = false, id = "audio-id")
            child("album-id", "One.lrc", directory = false, id = "file-id")
            contents["file-id"] = "[00:02]One".toByteArray()
        }

        assertThat(source(storage).read("external_primary", "Music/Album/", "One.mp3")).isEqualTo("[00:02]One")
        assertThat(storage.lookups).containsExactly(
            "primary:Music/Album" to setOf("One.mp3", "One.lrc"),
            "primary:Music" to setOf("Album"),
            "album-id" to setOf("One.mp3", "One.lrc"),
        )
    }

    @Test
    fun cannotUseAnOrphanSidecarForAnAudioFileMissingFromItsIndexedFolder(): Unit = runBlocking {
        val storage = Storage(grant("primary:Music")).apply {
            child("primary:Music", "Album", directory = true, id = "album-id")
            child("primary:Music", "One.flac", directory = false, id = "audio-in-parent")
            child("album-id", "One.mp3", directory = false, id = "different-audio")
            child("album-id", "One.lrc", directory = false, id = "orphan-lyrics")
            contents["orphan-lyrics"] = "[00:02]One".toByteArray()
        }

        assertThat(source(storage).read("external_primary", "Music/Album/", "One.flac")).isNull()
        assertThat(storage.opens).isEmpty()
    }

    @Test
    fun theSystemDocumentsTreeIsAnchoredInInternalDocuments(): Unit = runBlocking {
        assertThat(SidecarPaths.tree("home:Music")).isEqualTo(SidecarFolder("external_primary", listOf("Documents", "Music")))
        assertThat(SidecarPaths.tree("home:")).isEqualTo(SidecarFolder("external_primary", listOf("Documents")))
        assertThat(SidecarPaths.tree("home:../Music")).isNull()
        val storage = Storage(grant("home:Music")).apply {
            child("home:Music", "One.flac", directory = false, id = "audio-id")
            child("home:Music", "One.lrc", directory = false, id = "lyrics-id")
            contents["lyrics-id"] = "[00:02]One".toByteArray()
        }

        assertThat(source(storage).read("external_primary", "Music/", "One.flac")).isNull()
        assertThat(storage.lookups).isEmpty()
        assertThat(source(storage).read("external_primary", "Documents/Music/", "One.flac")).isEqualTo("[00:02]One")
    }

    @Test
    fun ignoresOtherNamesExtensionsAndDirectoriesAndRejectsUnreadableOrOversizedText(): Unit = runBlocking {
        val storage = Storage(grant("primary:Music")).apply {
            child("primary:Music", "One.flac", directory = false, id = "audio-id")
            child("primary:Music", "one.lrc", directory = false, id = "wrong-case")
            child("primary:Music", "One.LRC", directory = false, id = "wrong-extension")
            child("primary:Music", "One.flac.lrc", directory = false, id = "wrong-basename")
            child("primary:Music", "One.lrc", directory = true, id = "directory")
        }
        val source = source(storage)

        assertThat(source.read("external_primary", "Music/", "One.flac")).isNull()
        assertThat(storage.opens).isEmpty()
        storage.child("primary:Music", "One.lrc", directory = false, id = "file-id")
        storage.contents["file-id"] = byteArrayOf(0xc3.toByte(), 0x28)
        assertThat(source.read("external_primary", "Music/", "One.flac")).isNull()
        storage.contents["file-id"] = ByteArray(1024 * 1024 + 1) { 'a'.code.toByte() }
        assertThat(source.read("external_primary", "Music/", "One.flac")).isNull()
    }

    private fun grant(id: String) = LyricsTree("tree:$id", id, checkNotNull(SidecarPaths.tree(id)))

    private fun source(storage: Storage) = SidecarLyricsSource(storage, emptyFlow())

    private class Storage(vararg grants: LyricsTree) : SidecarStorage {
        private val saved = grants.toList()
        val persisted = grants.toMutableSet()
        val contents = mutableMapOf<String, ByteArray>()
        val lookups = mutableListOf<Pair<String, Set<String>>>()
        val opens = mutableListOf<String>()
        private val children = mutableMapOf<Triple<String, String, Boolean>, String>()

        fun child(parentId: String, name: String, directory: Boolean, id: String) {
            children[Triple(parentId, name, directory)] = id
        }

        override suspend fun trees() = saved
        override fun hasPersistedRead(tree: LyricsTree) = tree in persisted

        override suspend fun findChildren(
            tree: LyricsTree,
            parentId: String,
            names: Set<String>,
            directories: Boolean,
        ): Map<String, String> {
            lookups += parentId to names
            return buildMap {
                for (name in names) {
                    val id = children[Triple(parentId, name, directories)] ?: continue
                    put(name, id)
                }
            }
        }

        override fun open(tree: LyricsTree, documentId: String): ByteArrayInputStream? {
            opens += documentId
            return contents[documentId]?.inputStream()
        }
    }
}

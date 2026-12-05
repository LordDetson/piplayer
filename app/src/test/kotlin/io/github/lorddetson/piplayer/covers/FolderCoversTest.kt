package io.github.lorddetson.piplayer.covers

import io.github.lorddetson.piplayer.playback.lyrics.LyricsTree
import io.github.lorddetson.piplayer.playback.lyrics.SidecarPaths
import io.github.lorddetson.piplayer.playback.lyrics.SidecarStorage
import java.io.IOException
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class FolderCoversTest {
    private val tree: LyricsTree = tree("0000-0000:Music")
    private val otherVolume = tree("primary:Music")
    private val left = CoverFolder("0000-0000", "Music/Record/CD 1/", setOf("a.mp3"))
    private val right = CoverFolder("0000-0000", "Music/Record/CD 2/", setOf("b.mp3"))
    private val docs = Documents()
    private val covers = FolderCovers(docs, { docs.selection.filter { it in docs.writable } }, docs)
    private val jpeg = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 42)

    @Test
    fun `read uses the selected volume and exact adjacent cover in a read-only tree`() = runBlocking<Unit> {
        docs.selection = listOf(otherVolume, tree)
        docs.readable += docs.selection
        docs.add("primary:Music/Record/CD 2/b.mp3")
        docs.add("primary:Music/Record/CD 2/cover.jpg", data = byteArrayOf(0))
        docs.add("0000-0000:Music/Record/CD 1/a.mp3")
        docs.add("0000-0000:Music/Record/CD 1/cover.jpg", data = byteArrayOf(1))
        docs.add("0000-0000:Music/Record/CD 2/b.mp3")
        docs.add("0000-0000:Music/Record/CD 2/cover.jpg", data = byteArrayOf(2))

        assertThat(covers.read(right) { it.single() }).isEqualTo(2.toByte())
        assertThat(covers.destinations(listOf(left, right))).isEmpty()
        assertThat(docs.created).isEmpty()
    }

    @Test
    fun `read rejects an unselected or revoked root and a stale album member`() = runBlocking<Unit> {
        docs.readable += tree
        docs.add("0000-0000:Music/Record/CD 1/cover.jpg", data = jpeg)
        assertThat(covers.read(left) { it }).isNull()
        docs.selection = listOf(tree)
        assertThat(covers.read(left) { it }).isNull()

        docs.add("0000-0000:Music/Record/CD 1/a.mp3")
        assertThat(covers.read(left) { null as ByteArray? }).isNull()
        assertThat(covers.read(left) { it }).isEqualTo(jpeg)
        docs.readable.clear()
        assertThat(covers.read(left) { it }).isNull()
    }

    @Test
    fun `read ignores a folder cover beside a replacement of an indexed member`() = runBlocking<Unit> {
        docs.selection = listOf(tree)
        docs.readable += tree
        val moved = "0000-0000:Music/Record/CD 1/a.mp3"
        docs.add(moved)
        docs.add("0000-0000:Music/Record/CD 1/cover.jpg", data = jpeg)
        assertThat(covers.read(left) { it }).isEqualTo(jpeg)

        docs.movedMembers += moved
        docs.add(moved, data = byteArrayOf(61))

        assertThat(covers.read(left) { it }).isNull()
    }

    @Test
    fun `export targets just the chosen actual folder and a concurrent repeat preserves its JPEG`() = runBlocking<Unit> {
        selectWritableAlbum()
        assertThat(covers.destinations(listOf(left, right))).containsExactly(left, right)
        assertThat(docs.created).isEmpty()

        val one = async { covers.export(right, jpeg) }
        val two = async { covers.export(right, jpeg) }
        assertThat(listOf(one.await(), two.await())).containsExactlyInAnyOrder(FolderCoverResult.SAVED, FolderCoverResult.OCCUPIED)
        assertThat(docs.created).containsExactly("0000-0000:Music/Record/CD 2/cover.jpg")
        assertThat(docs.data[docs.created.single()]).isEqualTo(jpeg)
    }

    @Test
    fun `export preserves case aliases and directories occupying the target`() = runBlocking<Unit> {
        selectWritableAlbum()
        docs.add("0000-0000:Music/Record/CD 1/COVER.JPG", data = byteArrayOf(7))
        docs.add("0000-0000:Music/Record/CD 2/cover.jpg", directory = true)

        assertThat(covers.export(left, jpeg)).isEqualTo(FolderCoverResult.OCCUPIED)
        assertThat(covers.export(right, jpeg)).isEqualTo(FolderCoverResult.OCCUPIED)
        assertThat(docs.data["0000-0000:Music/Record/CD 1/COVER.JPG"]).isEqualTo(byteArrayOf(7))
        assertThat(docs.created).isEmpty()
    }

    @Test
    fun `export detects revoked grants and warns about uncertain suffix or incomplete file`() = runBlocking<Unit> {
        selectWritableAlbum()
        docs.writable.clear()
        assertThat(covers.export(left, jpeg)).isEqualTo(FolderCoverResult.UNAVAILABLE)
        assertThat(docs.created).isEmpty()
        docs.writable += tree

        val oldSuffix = "0000-0000:Music/Record/CD 1/cover (1).jpg"
        docs.add(oldSuffix, data = byteArrayOf(7))
        docs.createdName = "cover (2).jpg"
        assertThat(covers.export(left, jpeg)).isEqualTo(FolderCoverResult.UNCONFIRMED)
        assertThat(docs.data["0000-0000:Music/Record/CD 1/cover (2).jpg"]).isEmpty()
        assertThat(docs.data[oldSuffix]).isEqualTo(byteArrayOf(7))

        docs.createdName = null
        docs.failWrite = true
        assertThat(covers.export(right, jpeg)).isEqualTo(FolderCoverResult.UNCONFIRMED)
        assertThat(docs.data["0000-0000:Music/Record/CD 2/cover.jpg"]).isEmpty()
        assertThat(docs.data["0000-0000:Music/Record/CD 2/b.mp3"]).isNotNull()
    }

    @Test
    fun `unexpected create result cannot authorize writing or deleting a preexisting sibling`() = runBlocking<Unit> {
        selectWritableAlbum()
        val sibling = "0000-0000:Music/Record/CD 1/cover (1).jpg"
        docs.add(sibling, data = byteArrayOf(7))
        docs.returnExisting = sibling

        assertThat(covers.export(left, jpeg)).isEqualTo(FolderCoverResult.UNCONFIRMED)
        assertThat(docs.data[sibling]).isEqualTo(byteArrayOf(7))
        assertThat(docs.created).isEmpty()
    }

    @Test
    fun `a document substituted at open keeps its foreign bytes`() = runBlocking<Unit> {
        selectWritableAlbum()
        val destination = "0000-0000:Music/Record/CD 1/cover.jpg"
        val foreign = byteArrayOf(91, 92, 93)
        docs.replaceAtWrite = foreign

        val result = covers.export(left, jpeg)

        assertThat(docs.data[destination]).isEqualTo(foreign)
        assertThat(result).isEqualTo(FolderCoverResult.UNCONFIRMED)
    }

    @Test
    fun `a document substituted during failure cleanup is not deleted`() = runBlocking<Unit> {
        selectWritableAlbum()
        val destination = "0000-0000:Music/Record/CD 1/cover.jpg"
        val foreign = byteArrayOf(94, 95, 96)
        docs.failWrite = true
        docs.replaceOnWriteFailure = foreign

        val result = covers.export(left, jpeg)

        assertThat(docs.data[destination]).isEqualTo(foreign)
        assertThat(result).isEqualTo(FolderCoverResult.UNCONFIRMED)
    }

    @Test
    fun `a moved member cannot authorize export beside an unrelated file of the same name`() = runBlocking<Unit> {
        selectWritableAlbum()
        val moved = "0000-0000:Music/Record/CD 1/a.mp3"
        assertThat(covers.destinations(listOf(left, right))).containsExactly(left, right)
        docs.movedMembers += moved
        docs.add(moved, data = byteArrayOf(61))

        assertThat(covers.export(left, jpeg)).isEqualTo(FolderCoverResult.UNAVAILABLE)
        assertThat(docs.created).isEmpty()
        assertThat(docs.data[moved]).isEqualTo(byteArrayOf(61))
    }

    private fun selectWritableAlbum() {
        docs.selection = listOf(tree)
        docs.readable += tree
        docs.writable += tree
        docs.add("0000-0000:Music/Record/CD 1/a.mp3")
        docs.add("0000-0000:Music/Record/CD 2/b.mp3")
    }

    private fun tree(id: String) = LyricsTree(id, id, checkNotNull(SidecarPaths.tree(id)))

    private class Documents : SidecarStorage, FolderCoverDocuments {
        var selection = emptyList<LyricsTree>()
        val readable = mutableSetOf<LyricsTree>()
        val writable = mutableSetOf<LyricsTree>()
        val entries = mutableMapOf<String, Boolean>()
        val data = mutableMapOf<String, ByteArray>()
        val created = mutableListOf<String>()
        val movedMembers = mutableSetOf<String>()
        var createdName: String? = null
        var returnExisting: String? = null
        var failWrite = false
        var replaceAtWrite: ByteArray? = null
        var replaceOnWriteFailure: ByteArray? = null

        fun add(id: String, directory: Boolean = false, data: ByteArray = byteArrayOf()) {
            entries[id] = directory
            if (!directory) this.data[id] = data
            if ('/' in id) entries.putIfAbsent(id.substringBeforeLast('/'), true)
            val parent = id.substringBeforeLast('/')
            if ('/' in parent) addAncestors(parent)
        }

        private fun addAncestors(id: String) {
            val parent = id.substringBeforeLast('/')
            entries.putIfAbsent(parent, true)
            if ('/' in parent) addAncestors(parent)
        }

        override suspend fun trees() = selection

        override fun hasPersistedRead(tree: LyricsTree) = tree in readable

        override suspend fun findChildren(tree: LyricsTree, parentId: String, names: Set<String>, directories: Boolean) =
            children(tree, parentId).filter { it.directory == directories && it.name in names }.associate { it.name to it.id }

        override fun open(tree: LyricsTree, documentId: String) = data[documentId]?.inputStream()

        override fun children(tree: LyricsTree, parentId: String) = entries.mapNotNull { (id, dir) ->
            if (id.substringBeforeLast('/') == parentId) FolderCoverDocument(id, id.substringAfterLast('/'), dir) else null
        }

        override fun isCurrentMember(tree: LyricsTree, document: FolderCoverDocument, folder: CoverFolder) =
            document.id !in movedMembers

        override fun create(tree: LyricsTree, parentId: String, name: String): String {
            returnExisting?.let { return it }
            val id = "$parentId/${createdName ?: name}"
            created += id
            add(id)
            return id
        }

        override suspend fun writeEmptyDocument(tree: LyricsTree, documentId: String, jpeg: ByteArray): Boolean {
            replaceAtWrite?.let { add(documentId, data = it) }
            if (failWrite) {
                replaceOnWriteFailure?.let { add(documentId, data = it) }
                throw IOException("write failed")
            }
            if (data[documentId]?.isEmpty() != true) return false
            data[documentId] = jpeg
            return true
        }
    }
}

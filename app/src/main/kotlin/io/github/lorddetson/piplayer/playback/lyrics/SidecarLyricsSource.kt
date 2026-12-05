package io.github.lorddetson.piplayer.playback.lyrics

import android.content.Context
import android.provider.MediaStore
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.Locale
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

/** Reads the exact .lrc sibling of a local track through a folder selected by the user. */
class SidecarLyricsSource internal constructor(
    private val storage: SidecarStorage,
    val changes: Flow<Unit>,
) {
    constructor(context: Context) : this(LyricsFolderGrants(context), LyricsFolderGrants.changes)

    suspend fun read(volumeName: String, relativePath: String, displayName: String): String? = withContext(Dispatchers.IO) {
        val folder = SidecarPaths.folder(volumeName, relativePath) ?: return@withContext null
        val name = SidecarPaths.lyricsName(displayName) ?: return@withContext null
        if (name == displayName) return@withContext null
        val trees = storage.trees().filter {
            it.folder.volume == folder.volume && folder.segments.take(it.folder.segments.size) == it.folder.segments
        }.sortedByDescending { it.folder.segments.size }
        for (tree in trees) {
            val text = try {
                readFrom(tree, folder.segments.drop(tree.folder.segments.size), displayName, name)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // A moved folder, ejected volume, revoked grant or invalid text leaves other grants usable.
                null
            }
            if (text != null) return@withContext text
        }
        null
    }

    private suspend fun readFrom(tree: LyricsTree, subfolders: List<String>, audioName: String, lyricsName: String): String? {
        if (!storage.hasPersistedRead(tree)) return null
        var parentId = tree.documentId
        for (segment in subfolders) {
            parentId = storage.findChildren(tree, parentId, setOf(segment), directories = true)[segment] ?: return null
        }
        val siblings = storage.findChildren(tree, parentId, setOf(audioName, lyricsName), directories = false)
        val id = siblings[lyricsName] ?: return null
        if (audioName !in siblings || !storage.hasPersistedRead(tree)) return null
        val text = storage.open(tree, id)?.use { readText(it) } ?: return null
        return text.takeIf { storage.hasPersistedRead(tree) }
    }

    private suspend fun readText(input: InputStream): String? {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            coroutineContext.ensureActive()
            val count = input.read(buffer, 0, minOf(buffer.size, MAX_LYRICS_BYTES + 1 - output.size()))
            if (count < 0) break
            if (output.size() + count > MAX_LYRICS_BYTES) return null
            output.write(buffer, 0, count)
        }
        val bytes = output.toByteArray()
        val (charset, offset) = when {
            bytes.hasPrefix(0xef, 0xbb, 0xbf) -> Charsets.UTF_8 to 3
            bytes.hasPrefix(0xff, 0xfe) -> Charsets.UTF_16LE to 2
            bytes.hasPrefix(0xfe, 0xff) -> Charsets.UTF_16BE to 2
            else -> Charsets.UTF_8 to 0
        }
        return charset.newDecoder().decode(ByteBuffer.wrap(bytes, offset, bytes.size - offset)).toString()
            .takeUnless { '\u0000' in it }
    }

    private fun ByteArray.hasPrefix(vararg prefix: Int): Boolean =
        size >= prefix.size && prefix.indices.all { this[it] == prefix[it].toByte() }

    private companion object {
        const val MAX_LYRICS_BYTES = 1024 * 1024
    }
}

internal interface SidecarStorage {
    suspend fun trees(): List<LyricsTree>
    fun hasPersistedRead(tree: LyricsTree): Boolean
    suspend fun findChildren(tree: LyricsTree, parentId: String, names: Set<String>, directories: Boolean): Map<String, String>
    fun open(tree: LyricsTree, documentId: String): InputStream?
}

internal data class LyricsTree(val uri: String, val documentId: String, val folder: SidecarFolder)

internal data class SidecarFolder(val volume: String, val segments: List<String>)

internal object SidecarPaths {
    private val publicVolume = Regex("[0-9a-f]+(?:-[0-9a-f]+)+")

    fun tree(documentId: String): SidecarFolder? {
        val colon = documentId.indexOf(':')
        if (colon <= 0) return null
        val root = documentId.substring(0, colon)
        val path = documentId.substring(colon + 1)
        // ExternalStorageProvider exposes the primary volume's Documents directory as the home root.
        return if (root == "home") folder(MediaStore.VOLUME_EXTERNAL_PRIMARY, "Documents/" + path) else folder(root, path)
    }

    fun folder(volumeName: String, relativePath: String): SidecarFolder? {
        val volume = when (val value = volumeName.lowercase(Locale.ROOT)) {
            "primary", MediaStore.VOLUME_EXTERNAL_PRIMARY -> MediaStore.VOLUME_EXTERNAL_PRIMARY
            else -> value.takeIf(publicVolume::matches) ?: return null
        }
        if (relativePath.startsWith('/')) return null
        val path = relativePath.removeSuffix("/")
        val parts = if (path.isEmpty()) emptyList() else path.split('/')
        return SidecarFolder(volume, parts.takeIf { it.all(::validSegment) } ?: return null)
    }

    fun lyricsName(displayName: String): String? {
        if (!validSegment(displayName)) return null
        val dot = displayName.lastIndexOf('.')
        val basename = if (dot > 0) displayName.substring(0, dot) else displayName
        return "$basename.lrc"
    }

    private fun validSegment(value: String): Boolean =
        value.isNotEmpty() && value != "." && value != ".." && value.none { it == '/' || it == '\\' || it == '\u0000' }
}

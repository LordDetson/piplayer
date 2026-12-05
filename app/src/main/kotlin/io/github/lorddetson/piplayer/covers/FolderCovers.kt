package io.github.lorddetson.piplayer.covers

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.MediaStore
import android.system.Os
import android.system.OsConstants
import io.github.lorddetson.piplayer.playback.lyrics.LyricsTree
import io.github.lorddetson.piplayer.playback.lyrics.SidecarFolder
import io.github.lorddetson.piplayer.playback.lyrics.SidecarPaths
import io.github.lorddetson.piplayer.playback.lyrics.SidecarStorage
import io.github.lorddetson.piplayer.playback.lyrics.tryFolderProvider
import io.github.lorddetson.piplayer.library.sync.IndexPaths
import java.io.ByteArrayOutputStream
import java.io.FileDescriptor
import java.io.InputStream
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal enum class FolderCoverResult { SAVED, OCCUPIED, UNAVAILABLE, NO_IMAGE, FAILED, UNCONFIRMED }

internal data class FolderCoverDocument(val id: String, val name: String, val directory: Boolean)

internal interface FolderCoverDocuments {
    fun children(tree: LyricsTree, parentId: String): List<FolderCoverDocument>?
    fun isCurrentMember(tree: LyricsTree, document: FolderCoverDocument, folder: CoverFolder): Boolean
    fun create(tree: LyricsTree, parentId: String, name: String): String?
    suspend fun writeEmptyDocument(tree: LyricsTree, documentId: String, jpeg: ByteArray): Boolean
}

/** Resolves an actual audio folder against the user's selected local storage trees. */
internal class FolderCovers(
    private val storage: SidecarStorage,
    private val writableTrees: suspend () -> List<LyricsTree>,
    private val documents: FolderCoverDocuments,
) {
    private val exports = Mutex()

    /** A cheap plan filter. The provider and the grant are checked again before opening a picture. */
    suspend fun readFilter(): ((CoverFolder) -> Boolean)? {
        val roots = storage.trees().filter(storage::hasPersistedRead)
        if (roots.isEmpty()) return null
        return { candidate -> candidate.path()?.let { path -> roots.any { path.isWithin(it.folder) } } == true }
    }

    suspend fun hasSelections(): Boolean = storage.trees().isNotEmpty()

    suspend fun <T : Any> read(folder: CoverFolder, decode: (ByteArray) -> T?): T? = withContext(Dispatchers.IO) {
        val path = folder.path() ?: return@withContext null
        for (tree in matching(path, storage.trees())) {
            val image = tryFolderProvider { readFrom(folder, path, tree, decode) }
            if (image != null) return@withContext image
        }
        null
    }

    private suspend fun <T : Any> readFrom(folder: CoverFolder, path: SidecarFolder, tree: LyricsTree, decode: (ByteArray) -> T?): T? {
        val parentId = parent(path, tree) ?: return null
        val siblings = storage.findChildren(tree, parentId, folder.memberNames + FILE_NAME, directories = false)
        val cover = siblings[FILE_NAME]?.takeIf { it.isChild(path, FILE_NAME) } ?: return null
        if (siblings.none { (name, id) -> isCurrentMember(tree, path, folder, FolderCoverDocument(id, name, directory = false)) }) {
            return null
        }
        if (!storage.hasPersistedRead(tree)) return null
        val bytes = storage.open(tree, cover)?.use { readPicture(it) } ?: return null
        val image = decode(bytes) ?: return null
        return image.takeIf { storage.hasPersistedRead(tree) && tree in storage.trees() }
    }

    suspend fun destinations(folders: List<CoverFolder>): List<CoverFolder> = withContext(Dispatchers.IO) {
        val roots = writableTrees()
        folders.filter { target(it, roots) != null }
    }

    suspend fun export(folder: CoverFolder, jpeg: ByteArray): FolderCoverResult = withContext(Dispatchers.IO) {
        exports.withLock {
            val target = target(folder, writableTrees()) ?: return@withLock FolderCoverResult.UNAVAILABLE
            if (target.children.any(::occupiesCoverPath)) return@withLock FolderCoverResult.OCCUPIED
            if (target.tree !in writableTrees()) return@withLock FolderCoverResult.UNAVAILABLE

            createCover(target, jpeg)
        }
    }

    private suspend fun createCover(target: Target, jpeg: ByteArray): FolderCoverResult {
        val (tree, path, parent, before) = target
        coroutineContext.ensureActive()
        val id = tryFolderProvider { documents.create(tree, parent, FILE_NAME) } ?: return FolderCoverResult.UNCONFIRMED
        val name = SidecarPaths.tree(id)?.segments?.lastOrNull()
        if (name != FILE_NAME || !id.isChild(path, name) || before.any { it.id == id || occupiesCoverPath(it) }
        ) return FolderCoverResult.UNCONFIRMED

        // ExternalStorageProvider identifies documents by path. SAF has no identity-conditional delete, so a failed
        // attempt may leave a file to inspect. Deleting its URI here could delete a later replacement.
        return if (writeCover(target, id, jpeg)) FolderCoverResult.SAVED else FolderCoverResult.UNCONFIRMED
    }

    private suspend fun writeCover(target: Target, id: String, jpeg: ByteArray): Boolean {
        val (tree, path, parent, _) = target
        val children = tryFolderProvider { documents.children(tree, parent) } ?: return false
        if (children.any { it.id != id && occupiesCoverPath(it) }) return false
        if (children.none { it.id == id && it.name == FILE_NAME && !it.directory && it.id.isChild(path, FILE_NAME) }) {
            return false
        }
        if (!hasMember(tree, path, target.folder, children)) return false
        if (tree !in writableTrees()) return false
        coroutineContext.ensureActive()
        return tryFolderProvider { documents.writeEmptyDocument(tree, id, jpeg) } == true
    }

    private suspend fun target(folder: CoverFolder, roots: List<LyricsTree>): Target? {
        val path = folder.path() ?: return null
        for (tree in matching(path, roots)) {
            val match = tryFolderProvider {
                val parent = parent(path, tree) ?: return@tryFolderProvider null
                val children = documents.children(tree, parent) ?: return@tryFolderProvider null
                if (hasMember(tree, path, folder, children)) Target(tree, path, parent, children, folder) else null
            }
            if (match != null) return match
        }
        return null
    }

    private fun hasMember(tree: LyricsTree, path: SidecarFolder, folder: CoverFolder, children: List<FolderCoverDocument>): Boolean =
        children.any { isCurrentMember(tree, path, folder, it) }

    private fun isCurrentMember(tree: LyricsTree, path: SidecarFolder, folder: CoverFolder, document: FolderCoverDocument): Boolean =
        !document.directory && document.name != FILE_NAME && document.name in folder.memberNames &&
            document.id.isChild(path, document.name) && tryFolderProvider { documents.isCurrentMember(tree, document, folder) } == true

    private suspend fun parent(path: SidecarFolder, tree: LyricsTree): String? {
        if (!storage.hasPersistedRead(tree)) return null
        var parent = tree.documentId
        var resolved = tree.folder
        for (segment in path.segments.drop(tree.folder.segments.size)) {
            parent = storage.findChildren(tree, parent, setOf(segment), directories = true)[segment]
                ?.takeIf { it.isChild(resolved, segment) } ?: return null
            resolved = resolved.copy(segments = resolved.segments + segment)
        }
        return parent
    }

    private fun matching(path: SidecarFolder, roots: List<LyricsTree>) = roots.filter { path.isWithin(it.folder) }
        .sortedWith(compareByDescending<LyricsTree> { it.folder.segments.size }.thenBy { it.uri })

    private fun SidecarFolder.isWithin(root: SidecarFolder): Boolean =
        volume == root.volume && segments.take(root.segments.size) == root.segments

    private fun CoverFolder.path(): SidecarFolder? = SidecarPaths.folder(volume, relativePath)

    private fun String.isChild(path: SidecarFolder, name: String): Boolean =
        SidecarPaths.tree(this) == path.copy(segments = path.segments + name)

    private fun occupiesCoverPath(document: FolderCoverDocument): Boolean =
        listOf(document.name, document.id.substringAfter(':').substringAfterLast('/')).any {
            it.trimEnd(' ', '.').equals(FILE_NAME, ignoreCase = true)
        }

    private suspend fun readPicture(input: InputStream): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            coroutineContext.ensureActive()
            val count = input.read(buffer, 0, minOf(buffer.size, MAX_BYTES + 1 - out.size()))
            if (count < 0) return out.toByteArray()
            if (out.size() + count > MAX_BYTES) return null
            out.write(buffer, 0, count)
        }
    }

    private data class Target(
        val tree: LyricsTree,
        val path: SidecarFolder,
        val parent: String,
        val children: List<FolderCoverDocument>,
        val folder: CoverFolder,
    )

    companion object {
        const val FILE_NAME = "cover.jpg"
        private const val MAX_BYTES = 32 * 1024 * 1024
    }
}

/** The Android external storage provider, through the exact tree URI chosen by the user. */
internal class AndroidFolderCoverDocuments(private val context: Context) : FolderCoverDocuments {
    private val resolver = context.contentResolver
    private fun documentUri(tree: LyricsTree, documentId: String): Uri =
        DocumentsContract.buildDocumentUriUsingTree(Uri.parse(tree.uri), documentId)

    override fun children(tree: LyricsTree, parentId: String): List<FolderCoverDocument>? {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(Uri.parse(tree.uri), parentId)
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)
        return resolver.query(uri, columns, null, null, null)?.use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val id = cursor.getString(0) ?: continue
                    val name = cursor.getString(1) ?: id.substringAfter(':').substringAfterLast('/')
                    val mime = cursor.getString(2)
                    add(FolderCoverDocument(id, name, mime == Document.MIME_TYPE_DIR))
                }
            }
        }
    }

    override fun isCurrentMember(tree: LyricsTree, document: FolderCoverDocument, folder: CoverFolder): Boolean {
        val row = folder.memberIds[document.name] ?: return false
        if (folder.volume !in MediaStore.getExternalVolumeNames(context)) return false
        val media = ContentUris.withAppendedId(MediaStore.Audio.Media.getContentUri(folder.volume), row)
        val indexed = resolver.query(media, MEDIA_COLUMNS, null, null, null)?.use { cursor ->
            cursor.moveToFirst() && cursor.getLong(0) == row && cursor.getString(1) == folder.volume &&
                IndexPaths.relativePath(cursor.getString(2)) == folder.relativePath && cursor.getString(3) == document.name &&
                cursor.getInt(4) == 0 && cursor.getInt(5) == 0 && !cursor.moveToNext()
        } == true
        if (!indexed) return false
        // The reverse mapping checks the existing SAF grant without copying its write access to MediaStore.
        val mapped = MediaStore.getDocumentUri(context, media) ?: return false
        if (mapped.scheme != "content" || mapped.encodedAuthority != Uri.parse(tree.uri).encodedAuthority ||
            mapped.query != null || mapped.fragment != null
        ) return false
        val actual = SidecarPaths.tree(DocumentsContract.getDocumentId(mapped)) ?: return false
        return actual == SidecarPaths.tree(document.id)
    }

    override fun create(tree: LyricsTree, parentId: String, name: String): String? {
        val result = DocumentsContract.createDocument(resolver, documentUri(tree, parentId), "image/jpeg", name) ?: return null
        val root = Uri.parse(tree.uri)
        val segments = result.pathSegments
        if (result.scheme != root.scheme || result.encodedAuthority != root.encodedAuthority ||
            result.query != null || result.fragment != null || result.encodedPath?.count { it == '/' } != 4 ||
            segments.size != 4 || segments[0] != "tree" || segments[1] != tree.documentId || segments[2] != "document"
        ) return null
        return segments[3]
    }

    override suspend fun writeEmptyDocument(tree: LyricsTree, documentId: String, jpeg: ByteArray): Boolean {
        val uri = documentUri(tree, documentId)
        // Use the same nontruncating descriptor for the emptiness check and the write. A path can be replaced at any
        // time, but the open descriptor continues to refer to its original inode.
        return resolver.openFileDescriptor(uri, "rw")?.use { writable ->
            val fd = writable.fileDescriptor
            val before = Os.fstat(fd)
            if (!OsConstants.S_ISREG(before.st_mode) || before.st_size != 0L) return@use false
            var offset = 0
            while (offset < jpeg.size) {
                coroutineContext.ensureActive()
                val count = Os.pwrite(fd, jpeg, offset, jpeg.size - offset, offset.toLong())
                if (count <= 0) return@use false
                offset += count
            }
            Os.fsync(fd)
            resolver.openFileDescriptor(uri, "r")?.use { check ->
                val current = Os.fstat(check.fileDescriptor)
                current.st_dev == before.st_dev && current.st_ino == before.st_ino &&
                    current.st_size == jpeg.size.toLong() && containsJpeg(check.fileDescriptor, jpeg)
            } == true
        } == true
    }

    private suspend fun containsJpeg(fd: FileDescriptor, jpeg: ByteArray): Boolean {
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var offset = 0
        while (offset < jpeg.size) {
            coroutineContext.ensureActive()
            val count = Os.pread(fd, buffer, 0, minOf(buffer.size, jpeg.size - offset), offset.toLong())
            if (count <= 0) return false
            for (index in 0 until count) if (buffer[index] != jpeg[offset + index]) return false
            offset += count
        }
        return Os.fstat(fd).st_size == jpeg.size.toLong()
    }

    private companion object {
        val MEDIA_COLUMNS = arrayOf(
            MediaStore.Audio.Media._ID, MediaStore.MediaColumns.VOLUME_NAME, MediaStore.MediaColumns.RELATIVE_PATH,
            MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.IS_PENDING, MediaStore.MediaColumns.IS_TRASHED,
        )
    }
}

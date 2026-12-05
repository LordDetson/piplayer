package io.github.lorddetson.piplayer.playback.lyrics

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.os.CancellationSignal
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.OutputStream
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

internal sealed interface LyricsFolderWriteStatus {
    data object GrantRequired : LyricsFolderWriteStatus
    data object Revoked : LyricsFolderWriteStatus
    data object Unavailable : LyricsFolderWriteStatus
    data object Unverified : LyricsFolderWriteStatus
    data object Checking : LyricsFolderWriteStatus
    data object Verified : LyricsFolderWriteStatus
    data object CheckFailed : LyricsFolderWriteStatus
}

internal sealed interface LyricsFolderCleanupWarning {
    val displayName: String

    data class DeleteFailed(override val displayName: String) : LyricsFolderCleanupWarning
    data class Unconfirmed(override val displayName: String) : LyricsFolderCleanupWarning
}

internal interface LyricsFolderDocuments {
    fun persistedModes(): Map<String, Int>
    fun persistedTimes(): Map<String, Long> = persistedModes().keys.associateWith { 0L }
    fun take(uri: Uri, flags: Int)
    fun release(uri: Uri, flags: Int)
    fun isDirectory(uri: Uri, cancellation: CancellationSignal): Boolean
    fun create(parent: Uri, displayName: String): Uri?
    fun open(document: Uri): OutputStream?
    fun delete(document: Uri): Boolean
}

internal class AndroidLyricsFolderDocuments(private val resolver: ContentResolver) : LyricsFolderDocuments {
    override fun persistedTimes() = resolver.persistedUriPermissions.associate { it.uri.toString() to it.persistedTime }

    override fun persistedModes(): Map<String, Int> = resolver.persistedUriPermissions.associate { permission ->
        val read = if (permission.isReadPermission) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0
        val write = if (permission.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0
        permission.uri.toString() to (read or write)
    }

    override fun take(uri: Uri, flags: Int) = resolver.takePersistableUriPermission(uri, flags)

    override fun release(uri: Uri, flags: Int) = resolver.releasePersistableUriPermission(uri, flags)

    override fun isDirectory(uri: Uri, cancellation: CancellationSignal): Boolean =
        resolver.query(uri, arrayOf(Document.COLUMN_MIME_TYPE), null, cancellation)?.use { cursor ->
            cursor.moveToFirst() && cursor.getString(0) == Document.MIME_TYPE_DIR
        } == true

    override fun create(parent: Uri, displayName: String): Uri? =
        DocumentsContract.createDocument(resolver, parent, "text/plain", displayName)

    override fun open(document: Uri): OutputStream? = resolver.openOutputStream(document, "wt")

    override fun delete(document: Uri): Boolean = DocumentsContract.deleteDocument(resolver, document)
}

/** Performs a single explicit write check on a temporary child of the selected tree. */
internal class LyricsFolderWriteProbe(private val documents: LyricsFolderDocuments) {
    suspend fun check(
        tree: LyricsTree,
        onCleanupWarning: (LyricsFolderCleanupWarning) -> Unit,
    ): LyricsFolderWriteStatus {
        val name = "PiPlayer-write-check-${UUID.randomUUID()}.txt"
        val treeUri = Uri.parse(tree.uri)
        val parent = DocumentsContract.buildDocumentUriUsingTree(treeUri, tree.documentId)
        coroutineContext.ensureActive()
        val child = try {
            tryFolderProvider { documents.create(parent, name) }
        } catch (error: CancellationException) {
            onCleanupWarning(LyricsFolderCleanupWarning.Unconfirmed(name))
            throw error
        }
        if (child == null || !isProbeChild(child, treeUri, tree, name)) {
            onCleanupWarning(LyricsFolderCleanupWarning.Unconfirmed(name))
            return LyricsFolderWriteStatus.CheckFailed
        }

        var deleted = false
        val written = try {
            coroutineContext.ensureActive()
            tryFolderProvider {
                val output = documents.open(child) ?: return@tryFolderProvider false
                output.use { stream ->
                    coroutineContext.ensureActive()
                    stream.write("PiPlayer write check\n".toByteArray())
                }
                coroutineContext.ensureActive()
                true
            } == true
        } finally {
            withContext(NonCancellable) {
                deleted = try {
                    documents.delete(child)
                } catch (_: Exception) {
                    false
                }
                if (!deleted) {
                    onCleanupWarning(LyricsFolderCleanupWarning.DeleteFailed(name))
                }
            }
        }
        return if (written && deleted) LyricsFolderWriteStatus.Verified else LyricsFolderWriteStatus.CheckFailed
    }

    private fun isProbeChild(uri: Uri, treeUri: Uri, tree: LyricsTree, name: String): Boolean {
        if (uri.scheme != treeUri.scheme || uri.encodedAuthority != treeUri.encodedAuthority ||
            uri.query != null || uri.fragment != null || uri.encodedPath?.count { it == '/' } != 4
        ) return false
        val path = uri.pathSegments
        if (path.size != 4 || path[0] != "tree" || path[1] != tree.documentId || path[2] != "document") return false
        val expected = tree.folder.copy(segments = tree.folder.segments + name)
        return SidecarPaths.tree(path[3]) == expected
    }
}

internal inline fun <T> tryFolderProvider(operation: () -> T): T? = try {
    operation()
} catch (error: CancellationException) {
    throw error
} catch (_: Exception) {
    null
}

package io.github.lorddetson.piplayer.playback.lyrics

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.CancellationSignal
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.datastore.preferences.core.stringSetPreferencesKey
import io.github.lorddetson.piplayer.playback.isBareDocumentTree
import io.github.lorddetson.piplayer.settings.SettingsFiles
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class LyricsFolderAccess(val tree: LyricsTree, val available: Boolean)

/** Local folder selections live on this device and are usable only while Android holds the matching read grant. */
internal class LyricsFolderGrants(context: Context) : SidecarStorage {
    private val resolver = context.applicationContext.contentResolver
    private val file = SettingsFiles.deviceState(context)

    override suspend fun trees(): List<LyricsTree> = try {
        file.data.first()[TREES].orEmpty().mapNotNull { localTree(Uri.parse(it)) }
    } catch (_: IOException) {
        emptyList()
    }

    suspend fun status(): List<LyricsFolderAccess> = withContext(Dispatchers.IO) {
        val persisted = readGrants().orEmpty()
        trees().sortedWith(compareBy({ it.folder.volume }, { it.documentId })).map { tree ->
            LyricsFolderAccess(tree, tree.uri in persisted && isDirectory(tree))
        }
    }

    suspend fun grant(uri: Uri, previous: Uri?): Boolean = mutate {
        val tree = localTree(uri) ?: return@mutate false
        val old = previous?.let { localTree(it) ?: return@mutate false }
        if (old != null && old.folder != tree.folder) return@mutate false
        val held = readGrants() ?: return@mutate false
        if (safRead { resolver.takePersistableUriPermission(uri, READ_ONLY) } == null) return@mutate false
        val replaced = trees().filter { it.folder == tree.folder && it.uri != tree.uri }.map { it.uri }
        val written = SettingsFiles.edit(file) { settings ->
            settings[TREES] = settings[TREES].orEmpty() - replaced.toSet() + tree.uri
        }
        if (written == null) {
            if (tree.uri !in held) release(uri)
            return@mutate false
        }
        replaced.forEach { release(Uri.parse(it)) }
        revision.value++
        true
    }

    suspend fun remove(tree: LyricsTree): Boolean = mutate {
        val written = SettingsFiles.edit(file) { settings ->
            settings[TREES] = settings[TREES].orEmpty() - tree.uri
        }
        if (written == null) return@mutate false
        release(Uri.parse(tree.uri))
        revision.value++
        true
    }

    override fun hasPersistedRead(tree: LyricsTree): Boolean = tree.uri in readGrants().orEmpty()

    override suspend fun findChildren(
        tree: LyricsTree,
        parentId: String,
        names: Set<String>,
        directories: Boolean,
    ): Map<String, String> = providerCall { cancellation ->
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(Uri.parse(tree.uri), parentId)
        val found = mutableMapOf<String, String>()
        resolver.query(children, CHILD_COLUMNS, null, cancellation)?.use { cursor ->
            while (cursor.moveToNext()) {
                cancellation.throwIfCanceled()
                val name = cursor.getString(1) ?: continue
                val mime = cursor.getString(2) ?: continue
                if ((mime == Document.MIME_TYPE_DIR) != directories || name !in names) continue
                val id = cursor.getString(0) ?: continue
                found[name] = id
                if (found.size == names.size) break
            }
        }
        found
    }

    override fun open(tree: LyricsTree, documentId: String) =
        resolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(Uri.parse(tree.uri), documentId))

    private suspend fun isDirectory(tree: LyricsTree): Boolean = safRead {
        providerCall { cancellation ->
            val directory = DocumentsContract.buildDocumentUriUsingTree(Uri.parse(tree.uri), tree.documentId)
            resolver.query(directory, DIRECTORY_COLUMNS, null, cancellation)?.use { cursor ->
                cursor.moveToFirst() && cursor.getString(0) == Document.MIME_TYPE_DIR
            }
        }
    } == true

    private fun readGrants(): Set<String>? = safRead {
        resolver.persistedUriPermissions.filter { it.isReadPermission }.mapTo(mutableSetOf()) { it.uri.toString() }
    }

    private fun release(uri: Uri) {
        safRead { resolver.releasePersistableUriPermission(uri, READ_ONLY) }
    }

    private suspend fun mutate(block: suspend () -> Boolean): Boolean = withContext(Dispatchers.IO) {
        mutations.withLock {
            // Once a mutation starts, finish pairing the settings write with the permission update.
            withContext(NonCancellable) { block() }
        }
    }

    private suspend fun <T> providerCall(read: (CancellationSignal) -> T): T = suspendCancellableCoroutine { continuation ->
        val signal = CancellationSignal()
        continuation.invokeOnCancellation { signal.cancel() }
        continuation.resumeWith(runCatching { read(signal) })
    }

    private inline fun <T> safRead(read: () -> T): T? = try {
        read()
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        null
    }

    companion object {
        private const val STORAGE_PROVIDER = "com.android.externalstorage.documents"
        private const val READ_ONLY = Intent.FLAG_GRANT_READ_URI_PERMISSION
        private val TREES = stringSetPreferencesKey("lyrics_folder_trees")
        private val DIRECTORY_COLUMNS = arrayOf(Document.COLUMN_MIME_TYPE)
        private val CHILD_COLUMNS = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)
        private val mutations = Mutex()
        private val revision = MutableStateFlow(0)
        val revisions = revision.asStateFlow()
        val changes = revisions.drop(1).map { Unit }

        internal fun localTree(uri: Uri): LyricsTree? {
            if (uri.authority != STORAGE_PROVIDER || !uri.isBareDocumentTree() || uri.query != null || uri.fragment != null) return null
            val id = DocumentsContract.getTreeDocumentId(uri)
            val folder = SidecarPaths.tree(id) ?: return null
            return LyricsTree(uri.toString(), id, folder)
        }
    }
}

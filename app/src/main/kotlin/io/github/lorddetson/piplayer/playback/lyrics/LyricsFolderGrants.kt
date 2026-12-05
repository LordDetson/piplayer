package io.github.lorddetson.piplayer.playback.lyrics

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.CancellationSignal
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import io.github.lorddetson.piplayer.playback.isBareDocumentTree
import io.github.lorddetson.piplayer.settings.SettingsFiles
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class LyricsFolderAccess(
    val tree: LyricsTree,
    val available: Boolean,
    val writeStatus: LyricsFolderWriteStatus,
    val cleanupWarning: LyricsFolderCleanupWarning?,
)

/** Folder selections and explicitly owned write modes live on this device. Android holds the actual grants. */
internal class LyricsFolderGrants(
    context: Context,
    private val file: DataStore<Preferences> = SettingsFiles.deviceState(context),
    private val documents: LyricsFolderDocuments = AndroidLyricsFolderDocuments(context.applicationContext.contentResolver),
) : SidecarStorage {
    private val resolver = context.applicationContext.contentResolver
    private val probe = LyricsFolderWriteProbe(documents)

    override suspend fun trees(): List<LyricsTree> = preferences()?.selectedTrees().orEmpty()

    suspend fun writableTrees(): List<LyricsTree> = writableGrants().keys.toList()

    suspend fun writableGrants(): Map<LyricsTree, String> = withContext(Dispatchers.IO) {
        mutations.withLock { ownedWriteGrants() }
    }

    suspend fun <T> withWriteGrant(tree: LyricsTree, generation: String, action: suspend () -> T): T? =
        withContext(Dispatchers.IO) {
            mutations.withLock {
                if (ownedWriteGrants()[tree] != generation) return@withLock null
                action()
            }
        }

    fun hasPersistedWrite(tree: LyricsTree): Boolean =
        persistedModes().orEmpty().getOrDefault(tree.uri, 0) and READ_WRITE == READ_WRITE

    private suspend fun ownedWriteGrants(): Map<LyricsTree, String> {
        val settings = preferences() ?: return emptyMap()
        val modes = persistedModes() ?: return emptyMap()
        val times = tryFolderProvider { documents.persistedTimes() } ?: return emptyMap()
        val selected = settings[WRITE_TREES].orEmpty()
        return settings.selectedTrees().mapNotNull { tree ->
            if (tree.uri !in selected || modes.getOrDefault(tree.uri, 0) and READ_WRITE != READ_WRITE) return@mapNotNull null
            val acquired = times[tree.uri] ?: return@mapNotNull null
            val generation = settings[writeGeneration(tree.uri)].orEmpty()
            tree to "$generation:$acquired"
        }.toMap()
    }

    suspend fun status(): List<LyricsFolderAccess> = withContext(Dispatchers.IO) {
        val settings = preferences() ?: return@withContext emptyList()
        val persisted = persistedModes().orEmpty()
        val writeTrees = settings[WRITE_TREES].orEmpty()
        settings.selectedTrees().sortedWith(compareBy({ it.folder.volume }, { it.documentId })).map { tree ->
            val modes = persisted.getOrDefault(tree.uri, 0)
            val checked = writeChecks.value[tree.uri]
            val available = modes and READ_ONLY != 0 && isDirectory(tree)
            val access = when {
                tree.uri !in writeTrees -> LyricsFolderWriteStatus.GrantRequired
                modes and READ_WRITE != READ_WRITE -> LyricsFolderWriteStatus.Revoked
                !available -> LyricsFolderWriteStatus.Unavailable
                else -> null
            }
            if (access != null) invalidateCheckResult(tree.uri, checked)
            LyricsFolderAccess(
                tree,
                available,
                access ?: checked?.status ?: LyricsFolderWriteStatus.Unverified,
                checked?.cleanupWarning,
            )
        }
    }

    suspend fun grant(uri: Uri, previous: Uri?): Boolean = mutate {
        val tree = localTree(uri) ?: return@mutate false
        val old = previous?.let { localTree(it) ?: return@mutate false }
        if (old != null && old.folder != tree.folder) return@mutate false
        val settings = preferences() ?: return@mutate false
        val held = persistedModes()?.getOrDefault(tree.uri, 0) ?: return@mutate false
        rememberGrant(tree, settings, held, READ_ONLY, enableWrite = false)
    }

    suspend fun grantWrite(uri: Uri, offeredFlags: Int, previous: Uri): Boolean = mutate {
        val tree = localTree(uri) ?: return@mutate false
        val old = localTree(previous) ?: return@mutate false
        if (old.folder != tree.folder) return@mutate false
        val settings = preferences() ?: return@mutate false
        if (old.uri !in settings[TREES].orEmpty()) return@mutate false
        val held = persistedModes()?.getOrDefault(tree.uri, 0) ?: return@mutate false
        // A live read grant on this exact URI need not be taken again.
        val take = WRITE_ONLY or (READ_ONLY and held.inv())
        val required = take or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
        if (offeredFlags and required != required) return@mutate false
        rememberGrant(tree, settings, held, take, enableWrite = true)
    }

    private suspend fun rememberGrant(
        tree: LyricsTree,
        before: Preferences,
        held: Int,
        take: Int,
        enableWrite: Boolean,
    ): Boolean {
        val uri = Uri.parse(tree.uri)
        val required = if (enableWrite) READ_WRITE else READ_ONLY
        val added = take and held.inv()
        if (tryFolderProvider { documents.take(uri, take) } == null ||
            persistedModes().orEmpty().getOrDefault(tree.uri, 0) and required != required
        ) {
            release(uri, added)
            return false
        }
        val replaced = before.selectedTrees().filter { it.folder == tree.folder && it.uri != tree.uri }.map { it.uri }.toSet()
        val written = SettingsFiles.edit(file) { settings ->
            settings[TREES] = settings[TREES].orEmpty() - replaced + tree.uri
            if (enableWrite || replaced.isNotEmpty()) {
                val remaining = settings[WRITE_TREES].orEmpty() - replaced
                settings[WRITE_TREES] = if (enableWrite) remaining + tree.uri else remaining
            }
            replaced.forEach { settings.remove(writeGeneration(it)) }
            if (enableWrite) settings[writeGeneration(tree.uri)] = UUID.randomUUID().toString()
        }
        if (written == null) {
            release(uri, added)
            return false
        }
        replaced.forEach { releaseOwned(it, before[WRITE_TREES].orEmpty()) }
        forgetChecks(replaced + tree.uri)
        revision.value++
        return true
    }

    suspend fun remove(tree: LyricsTree): Boolean = mutate {
        val before = preferences() ?: return@mutate false
        if (tree.uri !in before[TREES].orEmpty()) return@mutate false
        val written = SettingsFiles.edit(file) { settings ->
            settings[TREES] = settings[TREES].orEmpty() - tree.uri
            settings[WRITE_TREES]?.let { settings[WRITE_TREES] = it - tree.uri }
            settings.remove(writeGeneration(tree.uri))
        }
        if (written == null) return@mutate false
        releaseOwned(tree.uri, before[WRITE_TREES].orEmpty())
        forgetChecks(setOf(tree.uri))
        revision.value++
        true
    }

    suspend fun checkWrite(tree: LyricsTree) = withContext(Dispatchers.IO) {
        mutations.withLock {
            val settings = preferences() ?: return@withLock
            val modes = persistedModes().orEmpty().getOrDefault(tree.uri, 0)
            if (tree.uri !in settings[TREES].orEmpty() || tree.uri !in settings[WRITE_TREES].orEmpty() ||
                modes and READ_WRITE != READ_WRITE || !isDirectory(tree)
            ) {
                invalidateCheckResult(tree.uri, writeChecks.value[tree.uri])
                return@withLock
            }

            val pending = WriteCheck(LyricsFolderWriteStatus.Checking)
            writeChecks.update { it + (tree.uri to pending) }
            try {
                val result = probe.check(tree) { warning ->
                    updateCheck(tree.uri, pending, WriteCheck(LyricsFolderWriteStatus.CheckFailed, warning))
                }
                updateCheck(tree.uri, pending, WriteCheck(result))
            } finally {
                updateCheck(tree.uri, pending, null)
            }
        }
    }

    override fun hasPersistedRead(tree: LyricsTree): Boolean =
        persistedModes().orEmpty().getOrDefault(tree.uri, 0) and READ_ONLY != 0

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

    private suspend fun isDirectory(tree: LyricsTree): Boolean = tryFolderProvider {
        providerCall { cancellation ->
            val directory = DocumentsContract.buildDocumentUriUsingTree(Uri.parse(tree.uri), tree.documentId)
            documents.isDirectory(directory, cancellation)
        }
    } == true

    private suspend fun preferences(): Preferences? = try {
        file.data.first()
    } catch (_: IOException) {
        null
    }

    private fun Preferences.selectedTrees(): List<LyricsTree> =
        this[TREES].orEmpty().mapNotNull { localTree(Uri.parse(it)) }

    private fun persistedModes(): Map<String, Int>? = tryFolderProvider { documents.persistedModes() }

    private fun releaseOwned(uri: String, writeTrees: Set<String>) {
        release(Uri.parse(uri), if (uri in writeTrees) READ_WRITE else READ_ONLY)
    }

    private fun release(uri: Uri, modes: Int) {
        val held = persistedModes()?.getOrDefault(uri.toString(), 0) ?: modes
        val release = modes and held
        if (release != 0) tryFolderProvider { documents.release(uri, release) }
    }

    private fun forgetChecks(uris: Set<String>) {
        writeChecks.update { it - uris }
    }

    private fun invalidateCheckResult(uri: String, checked: WriteCheck?) {
        if (checked?.status == null || checked.status == LyricsFolderWriteStatus.Checking) return
        val warning = checked.cleanupWarning?.let { WriteCheck(null, it) }
        updateCheck(uri, checked, warning)
    }

    private fun updateCheck(uri: String, expected: WriteCheck, next: WriteCheck?) {
        writeChecks.update {
            if (it[uri] !== expected) it else if (next == null) it - uri else it + (uri to next)
        }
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

    private class WriteCheck(
        val status: LyricsFolderWriteStatus?,
        val cleanupWarning: LyricsFolderCleanupWarning? = null,
    )

    companion object {
        private const val STORAGE_PROVIDER = "com.android.externalstorage.documents"
        private const val READ_ONLY = Intent.FLAG_GRANT_READ_URI_PERMISSION
        private const val WRITE_ONLY = Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        private const val READ_WRITE = READ_ONLY or WRITE_ONLY
        private val TREES = stringSetPreferencesKey("lyrics_folder_trees")
        private val WRITE_TREES = stringSetPreferencesKey("lyrics_folder_write_trees")
        private fun writeGeneration(uri: String) = stringPreferencesKey("lyrics_folder_write_generation/$uri")
        private val CHILD_COLUMNS = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)
        private val mutations = Mutex()
        private val writeChecks = MutableStateFlow<Map<String, WriteCheck>>(emptyMap())
        private val revision = MutableStateFlow(0)
        val revisions = revision.asStateFlow()
        val changes = revisions.drop(1).map { Unit }
        val writeCheckChanges = writeChecks.map { Unit }

        internal fun localTree(uri: Uri): LyricsTree? {
            if (uri.encodedAuthority != STORAGE_PROVIDER || !uri.isBareDocumentTree() ||
                uri.query != null || uri.fragment != null || uri.encodedPath?.count { it == '/' } != 2
            ) return null
            val id = DocumentsContract.getTreeDocumentId(uri)
            val folder = SidecarPaths.tree(id) ?: return null
            return LyricsTree(uri.toString(), id, folder)
        }
    }
}

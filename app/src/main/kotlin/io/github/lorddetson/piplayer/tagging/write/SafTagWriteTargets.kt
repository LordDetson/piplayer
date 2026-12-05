package io.github.lorddetson.piplayer.tagging.write

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.MediaStore
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import io.github.lorddetson.piplayer.library.sync.IndexPaths
import io.github.lorddetson.piplayer.playback.lyrics.LyricsFolderGrants
import io.github.lorddetson.piplayer.playback.lyrics.LyricsTree
import io.github.lorddetson.piplayer.playback.lyrics.SidecarPaths
import io.github.lorddetson.piplayer.playback.lyrics.tryFolderProvider
import io.github.lorddetson.piplayer.settings.TagWritingOptions
import io.github.lorddetson.piplayer.userdata.TagApplyItem
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.Locale

/** Resolves a MediaStore item through a single explicitly owned local storage tree. */
internal class SafTagWriteTargets(private val context: Context, private val grants: LyricsFolderGrants = LyricsFolderGrants(context)) {
    private val resolver = context.contentResolver
    suspend fun writableGrants() = grants.writableGrants()

    fun pin(
        item: TagApplyItem,
        media: Uri,
        revision: String,
        owned: Map<LyricsTree, String>,
        options: TagWritingOptions,
        approvalId: String,
        prepared: String?,
    ): BackgroundTagFile? {
        val candidates = owned.entries.sortedWith(compareByDescending<Map.Entry<LyricsTree, String>> { it.key.folder.segments.size }
            .thenBy { it.key.uri }).mapNotNull { (tree, generation) ->
            backgroundDocumentUri(tree, item.volumeName, item.relativePath, item.displayName)?.let { Triple(tree, generation, it) }
        }
        // A prepared copy may only recover through its original grant, even when a nested tree was added later.
        val choices = if (prepared == null) candidates.take(1) else candidates
        return choices.firstNotNullOfOrNull { (tree, generation, document) ->
            tryFolderProvider {
                val identity = inspect(media, document, item.volumeName, item.relativePath, item.displayName)
                    ?: return@tryFolderProvider null
                val pin = BackgroundTagFile(
                    item.fileId, item.decisionId, item.contentKey, item.volumeName, item.relativePath, item.displayName, media.toString(),
                    document.toString(), tree.uri, generation, revision, identity.st_dev, identity.st_ino, approvalId, options.id3v1, options.cover,
                )
                if (prepared == null || prepared == pin.approval(item.planId)) return@tryFolderProvider pin
                // The old digest can name the other mount of this exact document and inode.
                val alternate = removableMounts(pin.volume)?.otherDevice(pin.device) ?: return@tryFolderProvider null
                pin.copy(device = alternate).takeIf { prepared == it.approval(item.planId) }
            }
        }
    }

    fun hasVolume(pin: BackgroundTagFile): Boolean = tryFolderProvider {
        pin.volume in MediaStore.getExternalVolumeNames(context)
    } == true

    fun matches(pin: BackgroundTagFile): Boolean = tryFolderProvider {
        val tree = LyricsFolderGrants.localTree(Uri.parse(pin.treeUri)) ?: return@tryFolderProvider false
        val document = backgroundDocumentUri(tree, pin.volume, pin.path, pin.name) ?: return@tryFolderProvider false
        if (document.toString() != pin.documentUri) return@tryFolderProvider false
        inspect(Uri.parse(pin.mediaUri), document, pin.volume, pin.path, pin.name)?.matches(pin) == true
    } == true

    fun access(
        pin: BackgroundTagFile,
        approval: String,
        mediaAccess: TagWriteAccess,
        stillApproved: suspend () -> Boolean,
        commitApproved: suspend (suspend () -> Unit) -> Unit,
        authorize: suspend (suspend () -> Unit) -> Boolean,
    ): TagWriteAccess? {
        val tree = LyricsFolderGrants.localTree(Uri.parse(pin.treeUri)) ?: return null
        return object : TagWriteAccess {
            override val backgroundApproval = approval
            override fun requestAccess(files: List<Uri>) = throw SecurityException("Background writing requires an owned folder")
            override fun openForWrite(file: Uri) = throw SecurityException("Background writing requires an owned folder")

            override fun openForBackgroundRead(file: Uri): ParcelFileDescriptor {
                if (file.toString() != pin.mediaUri || !grants.hasPersistedWrite(tree)) throw SecurityException("Folder access was lost")
                return openPinned(pin, "r")
            }

            override suspend fun openForBackgroundWrite(file: Uri): ParcelFileDescriptor {
                if (file.toString() != pin.mediaUri) throw SecurityException("A different MediaStore item was selected")
                return grants.withWriteGrant(tree, pin.grant) {
                    if (!matches(pin)) throw FileNotFoundException(pin.documentUri)
                    openPinned(pin, "rw")
                } ?: throw SecurityException("Folder access was lost")
            }

            override fun matchesBackgroundFile(file: Uri, device: Long, inode: Long, observed: StructStat): Boolean {
                if (file.toString() != pin.mediaUri || inode != pin.inode || observed.st_ino != inode) return false
                if (device == pin.device && observed.st_dev == pin.device) return true
                val mounts = removableMounts(pin.volume) ?: return false
                return mounts.sameFile(pin.device, pin.inode, device, inode) &&
                    mounts.sameFile(pin.device, pin.inode, observed.st_dev, observed.st_ino)
            }

            override suspend fun authorizeBackgroundWrite(file: Uri, journal: suspend () -> Unit, truncate: () -> Unit) = authorizeFile(file) {
                if (!stillApproved()) throw SecurityException("The approved changes are out of date")
                journal()
                commitApproved {
                    if (!grants.hasPersistedWrite(tree)) throw SecurityException("Folder access was lost")
                    truncate()
                }
            }

            override suspend fun authorizeBackgroundVerification(file: Uri, action: suspend () -> Unit) = authorizeFile(file) {
                commitApproved {
                    if (!grants.hasPersistedWrite(tree)) throw SecurityException("Folder access was lost")
                    action()
                }
            }

            private suspend fun authorizeFile(file: Uri, action: suspend () -> Unit) {
                if (file.toString() != pin.mediaUri) throw SecurityException("A different MediaStore item was selected")
                if (!authorize {
                    grants.withWriteGrant(tree, pin.grant) {
                        if (!matches(pin)) throw FileNotFoundException(pin.documentUri)
                        action()
                    } ?: throw SecurityException("Folder access was lost")
                }) throw SecurityException("The background write was stopped")
            }

            override suspend fun onVerified(file: Uri) = mediaAccess.onVerified(file)
        }
    }

    private fun inspect(media: Uri, document: Uri, volume: String, path: String, name: String): StructStat? {
        if (volume !in MediaStore.getExternalVolumeNames(context)) return null
        val row = media.lastPathSegment?.toLongOrNull()?.takeIf { it > 0 } ?: return null
        if (media != ContentUris.withAppendedId(MediaStore.Audio.Media.getContentUri(volume), row)) return null
        val exactMedia = resolver.query(media, MEDIA_COLUMNS, null, null, null)?.use { cursor ->
            cursor.moveToFirst() && cursor.getLong(0) == row && cursor.getString(1) == volume &&
                IndexPaths.relativePath(cursor.getString(2)) == path && cursor.getString(3) == name &&
                cursor.getInt(4) == 0 && cursor.getInt(5) == 0 && !cursor.moveToNext()
        } == true
        if (!exactMedia) return null
        val exactDocument = resolver.query(document, DOCUMENT_COLUMNS, null, null, null)?.use { cursor ->
            cursor.moveToFirst() && cursor.getString(0) == DocumentsContract.getDocumentId(document) &&
                cursor.getString(1) == name && !cursor.isNull(2) && cursor.getString(2) != Document.MIME_TYPE_DIR &&
                cursor.getInt(3) and Document.FLAG_SUPPORTS_WRITE != 0 && !cursor.moveToNext()
        } == true
        if (!exactDocument) return null
        // The reverse mapping confirms the MediaStore row without copying SAF permissions to a MediaStore URI.
        val mapped = MediaStore.getDocumentUri(context, media) ?: return null
        if (mapped.encodedAuthority != document.encodedAuthority || mapped.scheme != "content") return null
        val canonical = SidecarPaths.tree(DocumentsContract.getDocumentId(mapped)) ?: return null
        if (canonical != SidecarPaths.tree(DocumentsContract.getDocumentId(document))) return null
        return resolver.openFileDescriptor(document, "r")?.use { stat(it).takeIf { info -> OsConstants.S_ISREG(info.st_mode) } }
    }

    private fun openPinned(pin: BackgroundTagFile, mode: String): ParcelFileDescriptor {
        val descriptor = resolver.openFileDescriptor(Uri.parse(pin.documentUri), mode) ?: throw FileNotFoundException(pin.documentUri)
        try {
            val info = stat(descriptor)
            if (!OsConstants.S_ISREG(info.st_mode) || !info.matches(pin)) throw FileNotFoundException(pin.documentUri)
            return descriptor
        } catch (error: Exception) {
            runCatching { descriptor.close() }
            throw error
        }
    }

    private fun stat(file: ParcelFileDescriptor): StructStat = try {
        Os.fstat(file.fileDescriptor)
    } catch (error: ErrnoException) {
        throw IOException(error)
    }

    private fun StructStat.matches(pin: BackgroundTagFile): Boolean = st_ino == pin.inode &&
        (st_dev == pin.device || removableMounts(pin.volume)?.sameFile(pin.device, pin.inode, st_dev, st_ino) == true)

    private fun removableMounts(volume: String): RemovableStorageMounts? = tryFolderProvider {
        if (volume == MediaStore.VOLUME_EXTERNAL_PRIMARY) return@tryFolderProvider null
        val storage = context.getSystemService(StorageManager::class.java) ?: return@tryFolderProvider null
        val mounted = storage.storageVolumes.singleOrNull {
            it.isRemovable && it.mediaStoreVolumeName == volume && it.state == Environment.MEDIA_MOUNTED
        } ?: return@tryFolderProvider null
        val uuid = mounted.uuid ?: return@tryFolderProvider null
        val directory = mounted.directory ?: return@tryFolderProvider null
        if (uuid.lowercase(Locale.ROOT) != volume || directory.parent != "/storage" ||
            !directory.name.equals(uuid, ignoreCase = true)
        ) return@tryFolderProvider null
        RemovableStorageMounts(uuid, File("/proc/self/mountinfo").readText())
    }

    private companion object {
        val MEDIA_COLUMNS = arrayOf(
            MediaStore.Audio.Media._ID, MediaStore.MediaColumns.VOLUME_NAME, MediaStore.MediaColumns.RELATIVE_PATH,
            MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.IS_PENDING, MediaStore.MediaColumns.IS_TRASHED,
        )
        val DOCUMENT_COLUMNS = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_FLAGS)
    }
}

internal fun backgroundDocumentUri(tree: LyricsTree, volume: String, relativePath: String, displayName: String): Uri? {
    val folder = SidecarPaths.folder(volume, relativePath) ?: return null
    val file = folder.copy(segments = folder.segments + displayName)
    if (SidecarPaths.folder(volume, file.segments.joinToString("/")) != file) return null
    val parent = tree.folder
    if (folder.volume != parent.volume || folder.segments.take(parent.segments.size) != parent.segments) return null
    val treeId = tree.documentId.trimEnd('/')
    val separator = if (treeId.endsWith(':')) "" else "/"
    val documentId = treeId + separator + file.segments.drop(parent.segments.size).joinToString("/")
    return DocumentsContract.buildDocumentUriUsingTree(Uri.parse(tree.uri), documentId)
}

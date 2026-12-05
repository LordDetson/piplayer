package io.github.lorddetson.piplayer.playback.lyrics

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.database.sqlite.SQLiteException
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import io.github.lorddetson.piplayer.library.Library
import io.github.lorddetson.piplayer.playback.QueueIds
import io.github.lorddetson.piplayer.playback.RadioPlayback
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking

internal data class LyricsTrack(
    val uri: Uri,
    val displayName: String?,
    val fileId: Long? = null,
    val volumeName: String? = null,
    val relativePath: String? = null,
)

internal fun canReadLocalLyrics(mediaId: String, localUri: Uri?): Boolean =
    !RadioPlayback.isStation(mediaId) && (QueueIds.fileId(mediaId) != null || lyricsUri(mediaId, localUri) != null)

/** Resolves the exact indexed file and volume. Call off the main thread. */
internal fun lyricsTrackOf(context: Context, mediaId: String, localUri: Uri?): LyricsTrack? {
    if (RadioPlayback.isStation(mediaId)) return null
    val fileId = QueueIds.fileId(mediaId)
    val row = if (fileId != null && Library.mayRead(context)) {
        try {
            Library.read(context) { database -> runBlocking { database.library().file(fileId) } }
        } catch (_: SQLiteException) {
            null
        } catch (_: IllegalStateException) {
            null
        }
    } else null
    if (row != null) {
        val uri = ContentUris.withAppendedId(MediaStore.Audio.Media.getContentUri(row.volumeName), row.mediaStoreId)
        return trackAtUri(context, uri, row.displayName, row.id)
    }

    val uri = lyricsUri(mediaId, localUri) ?: return null
    return trackAtUri(context, uri, null, null)
}

private fun trackAtUri(context: Context, uri: Uri, fallbackName: String?, fileId: Long?): LyricsTrack {
    if (uri.scheme == ContentResolver.SCHEME_FILE) return LyricsTrack(uri, uri.lastPathSegment, fileId)
    if (uri.authority == EXTERNAL_STORAGE_DOCUMENTS) {
        val segments = uri.pathSegments
        val documentId = when {
            segments.size == 2 && segments[0] == "document" -> DocumentsContract.getDocumentId(uri)
            segments.size == 4 && segments[0] == "tree" && segments[2] == "document" -> DocumentsContract.getDocumentId(uri)
            else -> null
        }
        val place = documentId?.let(SidecarPaths::tree)
        val name = place?.segments?.lastOrNull()
        if (place != null && name != null) {
            val folders = place.segments.dropLast(1)
            val path = if (folders.isEmpty()) "" else folders.joinToString("/", postfix = "/")
            return LyricsTrack(uri, name, fileId, place.volume, path)
        }
    }
    val mediaStoreAudio = uri.authority == MediaStore.AUTHORITY &&
        uri.pathSegments.drop(1).take(2) == listOf("audio", "media") && uri.pathSegments.size == 4
    val columns = if (mediaStoreAudio) {
        arrayOf(OpenableColumns.DISPLAY_NAME, MediaStore.MediaColumns.VOLUME_NAME, MediaStore.MediaColumns.RELATIVE_PATH)
    } else arrayOf(OpenableColumns.DISPLAY_NAME)
    val fallback = LyricsTrack(uri, fallbackName, fileId)
    return try {
        context.contentResolver.query(uri, columns, null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            LyricsTrack(
                uri = uri,
                displayName = cursor.getString(0) ?: fallbackName,
                fileId = fileId,
                volumeName = if (mediaStoreAudio) cursor.getString(1) else null,
                relativePath = if (mediaStoreAudio) cursor.getString(2) else null,
            )
        } ?: fallback
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        // Providers can open the audio descriptor without implementing a query for its metadata.
        fallback
    }
}

private fun lyricsUri(mediaId: String, uri: Uri?): Uri? = (uri ?: Uri.parse(mediaId)).takeIf {
    it.scheme == ContentResolver.SCHEME_CONTENT || it.scheme == ContentResolver.SCHEME_FILE
}

private const val EXTERNAL_STORAGE_DOCUMENTS = "com.android.externalstorage.documents"

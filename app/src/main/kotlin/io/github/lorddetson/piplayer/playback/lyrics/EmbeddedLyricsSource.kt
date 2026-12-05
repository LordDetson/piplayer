package io.github.lorddetson.piplayer.playback.lyrics

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.util.Log
import io.github.lorddetson.piplayer.library.identity.Hex
import io.github.lorddetson.piplayer.settings.LibrarySettings
import io.github.lorddetson.piplayer.settings.usesCyrillicTagLanguage
import io.github.lorddetson.piplayer.tagging.TagTarget
import io.github.lorddetson.piplayer.tagging.Tagger
import io.github.lorddetson.piplayer.tagging.TaggerResult
import io.github.lorddetson.piplayer.tagging.outsideTarget
import io.github.lorddetson.piplayer.userdata.UserData
import io.github.lorddetson.piplayer.userdata.decode
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Reads local tags through the app's isolated, guarded tagger. */
internal class EmbeddedLyricsSource(context: Context) {

    private val app = context.applicationContext

    suspend fun read(uri: Uri, displayName: String?, fileId: Long? = null): LyricsContent? = withContext(Dispatchers.IO) {
        try {
            val report = openFile(uri)?.use { file ->
                val target = fileId?.let { TagTarget.LibraryFile(it) } ?: outsideTarget(uri.toString(), file)
                val result = tagReads.withLock {
                    currentCoroutineContext().ensureActive()
                    // Finish a started native call under the tagger's own timeout when the current track changes.
                    withContext(NonCancellable) {
                        Tagger.client(app).read(target, file, displayName ?: uri.lastPathSegment, markLegacy = true, lyricsData = true)
                    }
                }
                currentCoroutineContext().ensureActive()
                (result as? TaggerResult.Replied)?.value?.report?.takeIf { it.error == null }
            } ?: return@withContext null

            val timed = report.synchronizedLyrics.orEmpty()
            if (timed.isEmpty() && report.embeddedLyrics.isEmpty()) return@withContext null
            val marked = mapOf("SYLT" to timed.map { it.text }, "LYRICS" to report.embeddedLyrics)
            val preference = report.content?.key?.let { UserData.database(app).trackLegacyEncodings().choiceForKey(Hex.bytes(it)) }
            val decoded = preference.decode(marked, usesCyrillicTagLanguage(app), LibrarySettings(app).readLegacyEncoding()).properties
            val synchronizedText = decoded.getValue("SYLT")
            if (synchronizedText.any { it.isNotBlank() }) {
                val lines = timed.mapIndexed { index, row -> LyricLine(row.startMs, synchronizedText[index]) }
                return@withContext LyricsContent.Timed(lines.sortedBy { it.startMs })
            }
            var plain: LyricsContent.Plain? = null
            for (text in decoded.getValue("LYRICS")) {
                when (val lyrics = parseLyrics(text)) {
                    is LyricsContent.Timed -> return@withContext lyrics
                    is LyricsContent.Plain -> if (plain == null) plain = lyrics
                    null -> Unit
                }
            }
            plain
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "Embedded lyrics could not be read", e)
            null
        }
    }

    private suspend fun openFile(uri: Uri): ParcelFileDescriptor? = suspendCancellableCoroutine { continuation ->
        val signal = CancellationSignal()
        continuation.invokeOnCancellation {
            // A provider can stall while opening the file or handling the cancellation signal.
            Dispatchers.IO.dispatch(continuation.context, Runnable { runCatching { signal.cancel() } })
        }
        Dispatchers.IO.dispatch(continuation.context, Runnable {
            if (!continuation.isActive) return@Runnable
            val opened = runCatching { app.contentResolver.openFileDescriptor(uri, "r", signal) }
            opened.fold(
                onSuccess = { file ->
                    continuation.resume(file) { _, undelivered, _ -> runCatching { undelivered?.close() } }
                },
                onFailure = continuation::resumeWithException,
            )
        })
    }

    private companion object {
        const val TAG = "EmbeddedLyricsSource"
        val tagReads = Mutex()
    }
}

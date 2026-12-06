package io.github.lorddetson.piplayer

import android.content.ClipDescription
import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import androidx.core.content.IntentCompat

/** An audio share conveys one content URI, often repeated in the stream extra and the framework's clip data. */
internal object SharedAudio {

    private const val AUDIO = "audio/*"
    private const val OGG = "application/ogg"

    val mimeTypes: Array<String> get() = arrayOf(AUDIO, OGG)

    fun uri(intent: Intent): Uri? {
        val type = intent.type
        if (intent.action != Intent.ACTION_SEND || type == null || !isAudio(type)) return null
        if (intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION == 0) return null

        return try {
            val data = intent.data
            val clipUris = intent.clipData?.let { clip -> (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri } }.orEmpty()
            val streams = buildSet {
                data?.let(::add)
                if (intent.hasExtra(Intent.EXTRA_STREAM)) {
                    add(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java) ?: return null)
                }
                addAll(clipUris)
            }
            // Android normally copies an EXTRA_STREAM into ClipData on delivery. Only data and clip URIs carry grants.
            streams.singleOrNull()?.takeIf { isContent(it) && (it == data || it in clipUris) }
        } catch (_: RuntimeException) {
            // Extras, including values parcelled by another app, may be malformed.
            null
        }
    }

    /** A provider may only know that the file is a stream of bytes. The review validates the actual audio. */
    fun validate(uri: Uri, canRead: (Uri) -> Boolean, contentType: (Uri) -> String?): Uri? {
        if (!isContent(uri)) return null
        return try {
            if (!canRead(uri)) return null
            val type = contentType(uri)?.lowercase()
            uri.takeIf { type == null || type == "application/octet-stream" || isAudio(type) }
        } catch (_: RuntimeException) {
            null
        }
    }

    private fun isContent(uri: Uri) =
        uri.scheme == ContentResolver.SCHEME_CONTENT && !uri.authority.isNullOrBlank()

    private fun isAudio(type: String) = type == OGG || ClipDescription.compareMimeTypes(type, AUDIO)
}

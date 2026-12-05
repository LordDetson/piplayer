package io.github.lorddetson.piplayer.tagging.write

import android.net.Uri
import io.github.lorddetson.piplayer.playback.lyrics.SidecarPaths
import java.io.Closeable
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

internal val playbackTagWriteGate = TagWriteGate()

/** Keeps a tag write exclusive with playback of the same file, including playback that starts during a write. */
internal class TagWriteGate {
    private val lock = ReentrantLock()
    private val released = lock.newCondition()
    private val availability = MutableStateFlow(0L)
    private val readers = HashMap<String, Int>()
    private val writers = HashSet<String>()
    private var reserved = emptySet<String>()

    fun reservePlayback(current: String?, next: String?) = lock.withLock {
        val updated = setOfNotNull(current?.let(::keyOf), next?.let(::keyOf))
        val mayRelease = reserved.any { it !in updated }
        reserved = updated
        if (mayRelease) availability.value++
    }

    /** Called on the playback loader thread before opening a descriptor. */
    fun beginRead(uri: String): Closeable = lock.withLock {
        val key = keyOf(uri)
        while (key in writers) released.await()
        readers[key] = readers.getOrDefault(key, 0) + 1
        lease {
            val count = readers.getValue(key)
            if (count == 1) {
                readers.remove(key)
                availability.value++
            } else {
                readers[key] = count - 1
            }
        }
    }

    fun tryWrite(uri: String, document: String? = null): Closeable? = lock.withLock {
        val keys = setOfNotNull(keyOf(uri), document?.let(::keyOf))
        if (!keys.all(::canWrite)) return@withLock null
        writers.addAll(keys)
        lease {
            writers.removeAll(keys)
            released.signalAll()
            availability.value++
        }
    }

    suspend fun awaitAnyWritable(uris: Set<String>) {
        require(uris.isNotEmpty())
        val keys = uris.map(::keyOf)
        availability.first { lock.withLock { keys.any(::canWrite) } }
    }

    suspend fun awaitAnyDocumentWritable(uris: List<Pair<String, String>>) {
        require(uris.isNotEmpty())
        val keys = uris.map { (media, doc) -> keyOf(media) to keyOf(doc) }
        availability.first { lock.withLock { keys.any { (media, doc) -> canWrite(media) && canWrite(doc) } } }
    }

    private fun canWrite(key: String) = key !in reserved && key !in readers && key !in writers

    // MediaStore uses one external database for shared storage. Playback also sees its synthetic collection URI.
    private fun keyOf(uri: String): String {
        val media = MEDIA_STORE_ITEM.matchEntire(uri)
        if (media != null) {
            val (volume, row) = media.destructured
            val id = row.toLongOrNull() ?: return uri
            val collection = if (volume == "internal") volume else "external"
            return "content://media/$collection/audio/media/$id"
        }
        if (uri.startsWith(EXTERNAL_DOCUMENTS) || uri.startsWith(MEDIA_DOCUMENTS)) {
            val parts = Uri.parse(uri).pathSegments
            val id = when {
                parts.size == 2 && parts[0] == "document" -> parts[1]
                parts.size == 4 && parts[0] == "tree" && parts[2] == "document" -> parts[3]
                else -> return uri
            }
            if (uri.startsWith(EXTERNAL_DOCUMENTS)) {
                val location = SidecarPaths.tree(id) ?: return uri
                return "storage:${location.volume}:${location.segments.joinToString("/")}"
            }
            if (id.startsWith("audio:")) {
                val row = id.removePrefix("audio:").toLongOrNull() ?: return uri
                return "content://media/external/audio/media/$row"
            }
        }
        return uri
    }

    private fun lease(release: () -> Unit): Closeable = object : Closeable {
        private var closed = false

        override fun close() = lock.withLock {
            if (!closed) {
                closed = true
                release()
            }
        }
    }

    private companion object {
        const val EXTERNAL_DOCUMENTS = "content://com.android.externalstorage.documents/"
        const val MEDIA_DOCUMENTS = "content://com.android.providers.media.documents/"
        val MEDIA_STORE_ITEM = Regex("""content://media/([a-zA-Z0-9_-]+)/(?:audio/media|file)/([0-9]+)(?:[?#].*)?""")
    }
}

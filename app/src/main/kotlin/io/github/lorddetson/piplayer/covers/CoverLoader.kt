package io.github.lorddetson.piplayer.covers

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Semaphore
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext

/** Where the pictures of [CoverStep]s come from. */
fun interface CoverSources<I : Any> {
    /**
     * The picture of [step], decoded for [size] (a step of [CoverSizes]); null when the source has none. Throws when it
     * cannot tell, such as when the file cannot be opened now; that is not remembered.
     */
    suspend fun load(step: CoverStep, size: Int): I?
}

/** How pictures go to and come from the disk cache, and what they weigh in memory. */
interface ImageCodec<I : Any> {
    fun encode(image: I): ByteArray?

    fun decode(bytes: ByteArray, size: Int): I?

    fun weight(image: I): Long

    /** Whether [bytes] from the disk cache are a picture this codec wrote, before they are handed out undecoded. */
    fun isEncoded(bytes: ByteArray): Boolean = true
}

/**
 * Loads covers (docs/library.md §13.3): the first source of [plan] with a picture wins. Pictures of cached steps are kept
 * in memory, up to [memoryWeight], and on [disk]; both remember a source without a picture.
 */
class CoverLoader<I : Any>(
    private val plan: suspend (CoverRequest) -> List<CoverStep>,
    private val sources: CoverSources<I>,
    private val codec: ImageCodec<I>,
    private val disk: CoverDiskCache?,
    memoryWeight: Long,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    /** Told of what failed, for the log. */
    private val failures: (Exception) -> Unit = {},
) {

    /** A request's cover in memory: its picture, or null when no source had one. */
    private class Slot<I : Any>(val image: I?)

    private val memory = MemoryLru<String, Slot<I>>(memoryWeight) { slot -> slot.image?.let(codec::weight) ?: EMPTY_WEIGHT }

    /** At most [PARALLEL_LOADS] loads at a time, also while one waits on a thread of its own (a binder call, a read). */
    private val permits = Semaphore(PARALLEL_LOADS)

    /**
     * Raised by [invalidate]; a load that began before a change does not keep its result in memory. Compared and put, and
     * raised and cleared, under one lock, so that no old result lands between a raise and its clearing.
     */
    @Volatile
    var generation = 0L
        private set
    private val memoryLock = Any()

    private fun memoryKey(request: CoverRequest, step: Int) = "$request@$step"

    /** The cover of [request] at [px] if memory holds it; never blocks. */
    fun peek(request: CoverRequest, px: Int): I? = memory.get(memoryKey(request, CoverSizes.step(px)))?.image

    /** The cover of [request] for a view [px] wide, or null when no source has one. */
    suspend fun load(request: CoverRequest, px: Int): I? {
        val step = CoverSizes.step(px)
        val cached = CoverSizes.cached(step)
        val key = memoryKey(request, step)
        if (cached) memory.get(key)?.let { return it.image }
        val started = synchronized(memoryLock) { generation }
        return withPlace { place -> loadNow(request, step, cached, key, started, place) }
    }

    /** Exports freshly encoded bytes from a decoded picture. A corrupt disk hit is reloaded as it is for a view. */
    internal suspend fun encodedForExport(request: CoverRequest, px: Int): ByteArray? = withContext(dispatcher) {
        load(request, px)?.let(codec::encode)
    }

    /**
     * One of the [PARALLEL_LOADS] places, held from when it is given until [release] or the end of the load, whichever
     * comes first; a remote step gives it back before it waits for its turn (docs/library.md §13.3).
     */
    private inner class Place {
        private val held = AtomicBoolean(true)

        fun release() {
            if (held.compareAndSet(true, false)) permits.release()
        }
    }

    /** [block] with a place of its own, which is given back at the end if [block] has not given it back before. */
    private suspend fun <T> withPlace(block: suspend (Place) -> T): T {
        permits.acquire()
        val place = Place()
        try {
            return block(place)
        } finally {
            place.release()
        }
    }

    private suspend fun loadNow(request: CoverRequest, step: Int, cached: Boolean, key: String, started: Long, place: Place): I? =
        withContext(dispatcher) {
            val steps = try {
                plan(request)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The library cannot be read now (a rebuild, a lost permission): no cover, and nothing remembered.
                failures(e)
                return@withContext null
            }
            var image: I? = null
            var known = steps.isNotEmpty()
            var cacheRequest = cached
            for (source in steps) {
                // The plan puts remote steps last, so every step after the place is given back is remote too.
                if (source.remote) place.release()
                // Both the cover and a fallback after it depend on a live grant and the folder's current contents.
                if (source is CoverStep.Folder) cacheRequest = false
                val result = try {
                    picture(source, step, cached)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Not known now, so neither remembered as none nor as anything else.
                    failures(e)
                    known = false
                    continue
                }
                if (result != null) {
                    image = result
                    known = true
                    break
                }
            }
            ensureActive()
            if (cacheRequest && known) synchronized(memoryLock) { if (generation == started) memory.put(key, Slot(image)) }
            image
        }

    /**
     * Whether the disk cache keeps what [source] gives at a step that is [cached] or not: every cached step, and a remote
     * step's picture at every step, which would otherwise be asked for again at each show (docs/library.md §13.3).
     */
    private fun onDisk(source: CoverStep, cached: Boolean) = disk != null && source !is CoverStep.Folder && (cached || source.remote)

    /** The picture of [source] at [step], from the disk cache when it holds it. */
    private suspend fun picture(source: CoverStep, step: Int, cached: Boolean): I? {
        val diskKey = "${source.key}@$step"
        val onDisk = onDisk(source, cached)
        if (onDisk && disk != null) {
            when (val hit = disk.read(diskKey)) {
                Cached.Nothing -> return null
                is Cached.Picture -> codec.decode(hit.bytes, step)?.let { return it }
                null -> Unit
            }
        }
        val image = sources.load(source, step)
        // A load cancelled meanwhile stores nothing.
        coroutineContext.ensureActive()
        if (onDisk) {
            // Only an embedded picture's absence is remembered on disk: it holds while the file stays the same. A missing own
            // copy costs a look at the file, and a missing thumbnail may come with an image put into the folder later, which
            // changes nothing of the file (memory still remembers it until the library changes).
            remember(source, diskKey, image, image?.let(codec::encode))
        }
        return image
    }

    /**
     * The cover of [request] for a controller at [px] as the codec's bytes (docs/library.md §13.8.4), or null when no
     * source has one, the library cannot be read now, the load took longer than [timeoutMs] once it had its permit, or
     * [wanted] said no when it got the permit (the reader has gone). A disk hit is served as stored, without decoding,
     * unless the codec does not take it for its own; memory only answers that a request has no cover, since encoding a
     * decoded picture again costs more than reading the file.
     */
    suspend fun encoded(
        request: CoverRequest,
        px: Int,
        timeoutMs: Long = Long.MAX_VALUE,
        wanted: () -> Boolean = { true },
    ): ByteArray? {
        val step = CoverSizes.step(px)
        val cached = CoverSizes.cached(step)
        if (cached && memory.get(memoryKey(request, step))?.let { it.image == null } == true) return null
        return withPlace { place ->
            if (!wanted()) return@withPlace null
            // The time counts from here: a wait in line behind the app's own loads is not the load's. A remote step's wait
            // for its turn counts, though it holds no place.
            withTimeoutOrNull(timeoutMs) { withContext(dispatcher) { encodedNow(request, step, cached, place) } }
        }
    }

    private suspend fun encodedNow(request: CoverRequest, step: Int, cached: Boolean, place: Place): ByteArray? {
        val steps = try {
            plan(request)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failures(e)
            return null
        }
        for (source in steps) {
            if (source.remote) place.release()
            val result = try {
                bytesOf(source, step, cached)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failures(e)
                continue
            }
            when (result) {
                Encoded.None -> continue
                Encoded.Unencodable -> return null
                is Encoded.Bytes -> return result.bytes
            }
        }
        return null
    }

    /** What a source gave a controller: a picture's bytes, none, or a picture the codec could not encode. */
    private sealed interface Encoded {
        class Bytes(val bytes: ByteArray) : Encoded

        data object None : Encoded

        /** The app would show this source's picture, so the search ends here as it does in [load]. */
        data object Unencodable : Encoded
    }

    /** The bytes of [source] at [step]: from the disk cache as stored, or loaded, encoded and stored. */
    private suspend fun bytesOf(source: CoverStep, step: Int, cached: Boolean): Encoded {
        val diskKey = "${source.key}@$step"
        val onDisk = onDisk(source, cached)
        if (onDisk && disk != null) {
            when (val hit = disk.read(diskKey)) {
                Cached.Nothing -> return Encoded.None
                // A file that is no picture of the codec's is loaded again and replaced, as a failed decode is in the app.
                is Cached.Picture -> if (codec.isEncoded(hit.bytes)) return Encoded.Bytes(hit.bytes)
                null -> Unit
            }
        }
        val image = sources.load(source, step)
        coroutineContext.ensureActive()
        val bytes = image?.let(codec::encode)
        if (onDisk) remember(source, diskKey, image, bytes)
        return when {
            bytes != null -> Encoded.Bytes(bytes)
            image != null -> Encoded.Unencodable
            else -> Encoded.None
        }
    }

    /** Stores what [source] gave on disk: a picture's [bytes], or the absence of an embedded picture (see [picture]). */
    private fun remember(source: CoverStep, diskKey: String, image: I?, bytes: ByteArray?) {
        val store = disk ?: return
        if (bytes != null) store.write(diskKey, bytes) else if (image == null && source is CoverStep.Embedded) store.write(diskKey, null)
    }

    /**
     * The picture of the one [step] for a view [px] wide, through the disk cache as [load] reads it, or null when the step
     * has none (docs/library.md §18.3).
     */
    suspend fun step(step: CoverStep, px: Int): I? {
        val size = CoverSizes.step(px)
        return withPlace { place ->
            if (step.remote) place.release()
            withContext(dispatcher) { picture(step, size, CoverSizes.cached(size)) }
        }
    }

    /** Own covers or the library changed: what memory holds may be stale. */
    fun invalidate() {
        synchronized(memoryLock) {
            generation++
            memory.clear()
        }
    }

    /** Forgets everything, on disk too; tests start so. */
    fun clear() {
        invalidate()
        disk?.clear()
    }

    companion object {
        const val PARALLEL_LOADS = 4

        /** What remembering that a request has no cover weighs. */
        private const val EMPTY_WEIGHT = 64L
    }
}

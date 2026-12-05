package io.github.lorddetson.piplayer.tagging

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.DeadObjectException
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.Process
import android.system.Os
import io.github.lorddetson.piplayer.library.Library
import io.github.lorddetson.piplayer.library.db.LibraryDatabase
import io.github.lorddetson.piplayer.library.identity.LibraryTrackRefs
import io.github.lorddetson.piplayer.nativelib.taglib.Id3v1WritePolicy
import io.github.lorddetson.piplayer.tagging.contentkey.DurationCheck
import io.github.lorddetson.piplayer.tagging.contentkey.DurationPlan
import java.io.File
import java.util.Base64
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json

/** A reply of `:tagger`; [viaFile] tells whether it crossed through a file (docs/library.md §4.2). */
data class TagRead(val report: TagReport, val viaFile: Boolean)

/**
 * Calls `:tagger` from the main process, one call at a time, counting each against its file (docs/library.md §4.3).
 * Binds the service on the first call and unbinds after [idle] without calls.
 */
class TaggerClient(
    context: Context,
    counts: UnsafeCounts,
    timeout: Duration = TagReadGuard.DEFAULT_TIMEOUT,
    private val idle: Duration = IDLE,
) {

    private val app = context.applicationContext
    private val guard = TagReadGuard(counts, timeout)
    private val spillDir = spillDir(app)
    private val handler = Handler(Looper.getMainLooper())
    private val unbindWhenIdle = Runnable { close() }
    private val lock = Any()
    private var connection: Connection? = null
    private var cleaned = false

    /** One binding; Android connects it again after `:tagger` dies, until it gives up on the binding. */
    private inner class Connection : ServiceConnection {
        @Volatile
        var service = CompletableDeferred<ITagger>()

        @Volatile
        var died = false

        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            val tagger = ITagger.Stub.asInterface(binder)
            if (!service.complete(tagger)) service = CompletableDeferred(tagger)
        }

        override fun onServiceDisconnected(name: ComponentName) {
            if (service.isCompleted) service = CompletableDeferred()
        }

        override fun onBindingDied(name: ComponentName) {
            died = true
        }

        override fun onNullBinding(name: ComponentName) {
            died = true
        }
    }

    /** Whether the client holds a binding to the service now. */
    val isBound: Boolean get() = synchronized(lock) { connection != null }

    /**
     * Reads the tags of [file], which stays open and the caller's, for [target]. With [markLegacy] the caller decodes the
     * text in legacy encodings (`LegacyText`). With [background] the read runs at background priority. With [lyricsData]
     * the same guarded read returns embedded lyrics with the content identity.
     */
    suspend fun read(
        target: TagTarget,
        file: ParcelFileDescriptor,
        fileName: String?,
        markLegacy: Boolean = false,
        background: Boolean = false,
        frontCoverData: Boolean = false,
        legacyId3Data: Boolean = false,
        lyricsData: Boolean = false,
    ): TaggerResult<TagRead> = call(target) { tagger, kill ->
        guard.run(target, kill, background) {
            val reply = reaching { tagger.read(file, fileName, markLegacy, frontCoverData, legacyId3Data, lyricsData) }
            TagRead(TagReplies.unpack(reply.body, spillDir), viaFile = reply.body is TagReplyBody.InFile)
        }
    }

    /** Runs a write under the same crash and timeout guard as reads. Audio and tag values travel by descriptor. */
    suspend fun writeWorkingCopy(
        target: TagTarget,
        file: ParcelFileDescriptor,
        changes: Map<String, List<String>>,
        id3v1Policy: Id3v1WritePolicy = Id3v1WritePolicy.UPDATE_IF_PRESENT,
        frontCovers: List<TagArtwork>? = null,
        restoreId3v1: ByteArray? = null,
    ): TaggerResult<Boolean> = call(target) { tagger, kill ->
        guard.run(target, kill, background = true) {
            val legacy = restoreId3v1?.let { Base64.getEncoder().encodeToString(it) }
            withEdits(TagFileEdits(changes, id3v1Policy, frontCovers, legacy)) { descriptor ->
                reaching { tagger.writeWorkingCopy(file, descriptor) }
            }
        }
    }

    internal suspend fun previewId3v1(
        target: TagTarget,
        tag: ByteArray,
        changes: Map<String, List<String>>,
    ): TaggerResult<Set<String>?> = call(target) { tagger, kill ->
        guard.run(target, kill) {
            withEdits(TagFileEdits(changes)) { descriptor -> reaching { tagger.previewId3v1(tag, descriptor)?.toSet() } }
        }
    }

    private inline fun <T> withEdits(changes: TagFileEdits, block: (ParcelFileDescriptor) -> T): T {
        val edits = File.createTempFile("changes-", ".json", spillDir.apply { mkdirs() })
        try {
            edits.writeText(Json.encodeToString(changes))
            return ParcelFileDescriptor.open(edits, ParcelFileDescriptor.MODE_READ_ONLY).use(block)
        } finally {
            edits.delete()
        }
    }

    /**
     * Carries out what [plan] leaves to do for [file], which stays open and the caller's (docs/library.md §7). The
     * length, or null when no extractor can read the file. Cancelling the call ends it at once: it kills `:tagger`.
     */
    suspend fun walkDuration(target: TagTarget, file: ParcelFileDescriptor, plan: DurationPlan): TaggerResult<Long?> =
        call(target) { tagger, kill ->
            guard.run(target, kill, TagReadGuard.walkTimeout(file.statSize)) {
                val flacEndOf = if (plan.check == DurationCheck.FLAC_END) plan.headerMs ?: NO_HEADER else NO_HEADER
                reaching { tagger.walkDuration(file, flacEndOf) }.takeIf { it >= 0 }
            }
        }

    /** One call of `:tagger` for [target], given the service and how to end its process. */
    private suspend fun <T> call(
        target: TagTarget,
        block: suspend (ITagger, kill: () -> Unit) -> TaggerResult<T>,
    ): TaggerResult<T> {
        // Not even a binding for an unsafe file.
        if (guard.isUnsafe(target)) return TaggerResult.Unsafe
        handler.removeCallbacks(unbindWhenIdle)
        try {
            val (tagger, pid) = connected() ?: return TaggerResult.Unavailable
            return block(tagger) { Process.killProcess(pid) }
        } finally {
            handler.postDelayed(unbindWhenIdle, idle.inWholeMilliseconds)
        }
    }

    private inline fun <T> reaching(binderCall: () -> T): T = try {
        binderCall()
    } catch (e: DeadObjectException) {
        throw TaggerDiedException(e)
    }

    /** Unbinds now; a later call binds again. */
    fun close() {
        handler.removeCallbacks(unbindWhenIdle)
        synchronized(lock) {
            connection?.let(app::unbindService)
            connection = null
        }
    }

    /**
     * The service and its process ID; once more if `:tagger` died just before. Null when it cannot be reached in time.
     * A timeout must end here: as a cancellation it would look to the caller as if it had been stopped itself.
     */
    private suspend fun connected(): Pair<ITagger, Int>? = try {
        val tagger = service()
        try {
            tagger to withContext(Dispatchers.IO) { tagger.pid() }
        } catch (_: DeadObjectException) {
            val again = service()
            again to withContext(Dispatchers.IO) { again.pid() }
        }
    } catch (_: TimeoutCancellationException) {
        null
    } catch (_: DeadObjectException) {
        null
    }

    /** The live service, bound anew when there is no binding or Android gave up on it. */
    private suspend fun service(): ITagger {
        val current = synchronized(lock) {
            connection?.takeIf { it.died }?.let {
                app.unbindService(it)
                connection = null
            }
            connection ?: bind()
        }
        val tagger = withTimeout(BIND_TIMEOUT) { current.service.await() }
        if (tagger.asBinder().isBinderAlive) return tagger
        // Dead and not yet reported: wait for Android to connect the binding again.
        current.service = CompletableDeferred()
        return withTimeout(BIND_TIMEOUT) { current.service.await() }
    }

    private fun bind(): Connection {
        if (!cleaned) {
            // Replies left by a process that died before the main process read them.
            spillDir.listFiles()?.forEach(File::delete)
            cleaned = true
        }
        val fresh = Connection()
        // When the system refuses, the wait for the service times out.
        if (app.bindService(Intent(app, TaggerService::class.java), fresh, Context.BIND_AUTO_CREATE)) connection = fresh
        return fresh
    }

    companion object {
        val IDLE = 30.seconds
        private val BIND_TIMEOUT = 10.seconds
        private const val NO_HEADER = -1L

        /** Where `:tagger` writes replies too large to cross inline. */
        fun spillDir(context: Context) = File(context.cacheDir, "tagger")
    }
}

/** A file outside the library, named by [uri], with the size and modification time of the open [file]. */
fun outsideTarget(uri: String, file: ParcelFileDescriptor): TagTarget.Outside {
    val stat = Os.fstat(file.fileDescriptor)
    return TagTarget.Outside(uri, stat.st_size, stat.st_mtim.tv_sec * 1_000 + stat.st_mtim.tv_nsec / 1_000_000)
}

/**
 * The main process's client, counting in the library database through the library's lock, so that a rebuild cannot close
 * the database under a count.
 */
object Tagger {

    // The client holds the application context only, which lives as long as the process.
    @SuppressLint("StaticFieldLeak")
    @Volatile
    private var client: TaggerClient? = null

    fun client(context: Context): TaggerClient = client ?: synchronized(this) {
        client ?: run {
            val app = context.applicationContext
            val access = object : LibraryTrackRefs.Access {
                override fun <T> read(block: (LibraryDatabase) -> T): T = Library.read(app, block)
            }
            TaggerClient(app, LibraryUnsafeCounts(access)).also { client = it }
        }
    }
}

package io.github.lorddetson.piplayer.library.identity

import android.util.Log
import androidx.room3.withWriteTransaction
import io.github.lorddetson.piplayer.library.db.KeyedFileRow
import io.github.lorddetson.piplayer.library.db.LibraryDatabase
import io.github.lorddetson.piplayer.library.db.UnreadPlace
import io.github.lorddetson.piplayer.library.playlists.PlaylistHints
import io.github.lorddetson.piplayer.library.sync.LibrarySync
import io.github.lorddetson.piplayer.library.tagpass.DurationSource
import io.github.lorddetson.piplayer.library.tagpass.TagPass
import io.github.lorddetson.piplayer.tagging.TagReadGuard
import io.github.lorddetson.piplayer.userdata.TrackIdentityEntity
import io.github.lorddetson.piplayer.userdata.UserDatabase
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import io.github.lorddetson.piplayer.library.sync.LibraryStatus
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The attach pass (docs/library.md §8.2): reads the files of the library database while no sync writes, and writes the
 * identities of the user database in one transaction. It writes nothing into the library database, and it does not
 * raise the user database's change counter, as attaching is no decision of the user.
 */
class IdentityAttacher(
    private val library: LibraryDatabase,
    private val user: UserDatabase,
    private val sync: LibrarySync,
    /** The identities that user data refers to; none in M2a, favorites and playlists add theirs from M2b. */
    private val holders: suspend () -> Set<Long> = { emptySet() },
    /** Step 4; null leaves it out. */
    private val fingerprints: FingerprintStep? = null,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Whether the library knows its files; before its first sync every identity would look missing. */
    private val ready: () -> Boolean = { true },
    /** Called after every pass, whatever it wrote: the mirror follows the keys (docs/library.md §15.4). */
    private val afterPass: () -> Unit = {},
    /** The hints of playlist entries for step 5, and the linking of entries without an identity (docs/library.md §16.2). */
    private val playlists: io.github.lorddetson.piplayer.library.playlists.PlaylistLinks? = null,
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = Mutex()
    private val requests = Channel<Unit>(Channel.CONFLATED)
    private val idle = MutableStateFlow(true)
    private val lock = Any()
    private var pending = false

    init {
        scope.launch {
            for (request in requests) {
                val run = synchronized(lock) { pending.also { pending = false } }
                if (run) {
                    try {
                        attach()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "The attach pass failed", e)
                    }
                }
                synchronized(lock) { if (!pending) idle.value = true }
            }
        }
    }

    /** Asks for a pass in the background; requests during a pass collapse into one more pass after it. */
    fun request() {
        synchronized(lock) {
            pending = true
            idle.value = false
        }
        requests.trySend(Unit)
    }

    /** Waits until no pass runs and none is asked for. */
    suspend fun awaitIdle() {
        idle.first { it }
    }

    /** Asks for a pass after every sync that changed the files of a library that knows them. */
    fun follow(status: Flow<LibraryStatus>) {
        scope.launch {
            status.filter { it.known }.map { it.revision }.distinctUntilChanged().drop(1).collect { request() }
        }
    }

    fun close() {
        requests.close()
        scope.cancel()
    }

    /** [close], then waits until a pass under way has ended, so that the databases may be closed. */
    suspend fun closeAndJoin() {
        close()
        scope.coroutineContext[Job]?.join()
        running.withLock { }
    }

    /** One pass now, after any that runs; what it wrote. */
    suspend fun attach(): AttachPlan = running.withLock {
        if (!ready()) return@withLock AttachPlan(emptyList(), emptyList(), emptyList())
        val now = clock()
        // The places of the files the tag pass has not read yet and will still read, at which a missing identity waits
        // (TI §10.2). They are read first: a file the tag pass reads in between is then also keyed, and step 1 attaches.
        val (files, unreadPlaces) = sync.exclusive {
            val dao = library.library()
            val unreadPlaces = dao.unreadPlaces(TagPass.READER_VERSION, TagReadGuard.UNSAFE_COUNT)
            dao.keyedFiles().map(::keyed) to unreadPlaces
        }
        fun UnreadPlace.place() = Place(volume, relativePath, displayName)
        val unread = unreadPlaces.mapTo(HashSet()) { it.place() }
        // Only a file the tag pass has not tried yet holds back the file step 3 would give the waiting identity.
        val untried = unreadPlaces.filterNot { it.tried }.mapTo(HashSet()) { it.place() }
        val dao = user.identities()
        val stored = dao.identities()
        val holding = holders()
        val hints = playlists?.identityHints().orEmpty()
        val plan = IdentityMatcher.plan(files, stored.map(::identity), holding, now, unread, untried)
        if (!plan.isEmpty) {
            write(plan, stored.associateBy { it.id }, now)
            changes.value++
        }
        // Step 4, the stronger evidence, before step 5 (TI §3.1): both take over files the plan gave new identities.
        if (holding.isNotEmpty()) fingerprints?.let { step -> takeOver { identities -> step.takeovers(files, identities, holding, unread) } }
        if (hints.isNotEmpty()) takeOver { identities -> PlaylistHints.takeovers(files, identities, holding, hints, unread) }
        // Entries without an identity take the one of the file their hints name, now that every settled file has one.
        playlists?.link(files)
        dropStaleFingerprints(now)
        afterPass()
        plan
    }

    private suspend fun write(plan: AttachPlan, stored: Map<Long, TrackIdentityEntity>, now: Long) {
        val dao = user.identities()
        user.withWriteTransaction {
            // Deleted first: a key an identity gives up may be taken by another in the same pass. The holders are read
            // again here, since user data may have come for one since the plan read them (docs/library.md §8.1).
            if (plan.deleted.isNotEmpty()) {
                val holding = holders()
                plan.deleted.filter { it !in holding }.chunked(CHUNK).forEach { ids ->
                    // Listening outcomes keep no identity and go with it (docs/library.md §8.1, §15.7).
                    user.listens().deleteEventsOf(ids)
                    user.listens().deleteCountsOf(ids)
                    dao.delete(ids)
                }
            }
            if (plan.updated.isNotEmpty()) {
                // Apply may have made or moved an identity since the plan read them (TI §10.2 "An identity at Apply"): an
                // identity it changed keeps what Apply gave it, and no identity takes a key another one holds now.
                val current = dao.identities()
                val byId = current.associateBy { it.id }
                val holderOf = current.associate { (Hex.text(it.contentKey) to it.startMs) to it.id }
                val valid = plan.updated.filter { byId[it.id] == stored[it.id] }
                val validIds = valid.mapTo(HashSet()) { it.id }
                // In two steps, so that two identities that swap keys never hold one key at once.
                val moved = valid.filter { holderOf[it.contentKey to it.startMs].let { holder -> holder == null || holder in validIds } }
                    .map { it.entity(stored.getValue(it.id)) }
                val keysChanged = moved.filter { !it.contentKey.contentEquals(stored.getValue(it.id).contentKey) }
                if (keysChanged.isNotEmpty()) dao.updateAll(keysChanged.map { it.copy(contentKey = placeholder(it.id)) })
                dao.updateAll(moved)
                keysChanged.map { it.id }.chunked(CHUNK).forEach { user.trackLegacyEncodings().markPending(it) }
            }
            plan.created.chunked(CHUNK).forEach { files ->
                val current = dao.withKeys(files.map { Hex.bytes(it.contentKey) }).associateBy { Hex.text(it.contentKey) }
                val (unclaimed, held) = files.partition { it.contentKey !in current }
                if (unclaimed.isNotEmpty()) dao.addAll(unclaimed.map { it.newIdentity(now) })

                // A lyrics offset can create a holder after planning. Attach it in place so its data keeps the same ID.
                val arrived = held.mapNotNull { file ->
                    val row = current.getValue(file.contentKey)
                    if (row.id in stored || row.missingSince == null || row.hintVolumeName != null ||
                        row.hintRelativePath != null || row.hintDisplayName != null
                    ) return@mapNotNull null
                    identity(row).following(file).entity(row)
                }
                if (arrived.isNotEmpty()) dao.updateAll(arrived)
            }
        }
    }

    /**
     * Steps 4 and 5: a missing identity takes over the file of a new identity without user data, which goes. What
     * [find] found is checked again in the write transaction against the identities and holders of that moment, since
     * user data may have been written for the new identity meanwhile (the attach pass never deletes an identity that
     * holds data). The replaced identity's album members become the missing one's (docs/library.md §15.3), and so do its
     * listening outcomes, which never keep it from a takeover (§15.7).
     */
    private suspend fun takeOver(find: suspend (List<Identity>) -> List<Takeover>) {
        val dao = user.identities()
        val found = find(dao.identities().map(::identity))
        if (found.isEmpty()) return
        val wrote = user.withWriteTransaction {
            val stored = dao.identities()
            val takeovers = Takeover.stillValid(found, stored.map(::identity), holders())
            if (takeovers.isEmpty()) return@withWriteTransaction false
            val byId = stored.associateBy { it.id }
            takeovers.forEach { takeover ->
                user.favorites().copyMembers(from = takeover.replacedId, to = takeover.missingId)
                user.favorites().removeMembersOf(takeover.replacedId)
                user.listens().moveEvents(from = takeover.replacedId, to = takeover.missingId)
                user.listens().addCounts(from = takeover.replacedId, to = takeover.missingId)
                user.listens().deleteEventsOf(listOf(takeover.replacedId))
                user.listens().deleteCountsOf(listOf(takeover.replacedId))
            }
            dao.delete(takeovers.map { it.replacedId })
            dao.updateAll(takeovers.map { identity(byId.getValue(it.missingId)).following(it.file).entity(byId.getValue(it.missingId)) })
            takeovers.map { it.missingId }.chunked(CHUNK).forEach { user.trackLegacyEncodings().markPending(it) }
            true
        }
        if (wrote) changes.value++
    }

    private suspend fun dropStaleFingerprints(now: Long) {
        val dao = library.library()
        val stale = dao.staleFingerprints(now - IdentityMatcher.KEEP_MISSING_MS)
        if (stale.isEmpty()) return
        val held = user.identities().identities().mapTo(HashSet()) { Hex.text(it.contentKey) }
        stale.filterNot { it in held }.chunked(CHUNK).forEach { dao.deleteFingerprints(it) }
    }

    private fun placeholder(id: Long) = ByteArray(32).also { java.nio.ByteBuffer.wrap(it).putLong(Long.MIN_VALUE + id) }

    private fun keyed(row: KeyedFileRow) = KeyedFile(
        fileId = row.fileId,
        contentKey = row.contentKey,
        place = Place(row.volume, row.relativePath, row.displayName),
        size = row.size,
        durationMs = row.durationMs,
        settled = row.durationSource !in PENDING,
        recordingMbid = Hex.mbidText(Hex.mbidBytes(row.recordingMbid)),
        format = row.format,
        tagsRead = row.tagsRead,
    )

    private fun KeyedFile.newIdentity(now: Long) = TrackIdentityEntity(
        contentKey = Hex.bytes(contentKey),
        durationMs = durationMs,
        recordingMbid = Hex.mbidBytes(recordingMbid),
        hintVolumeName = place.volume,
        hintRelativePath = place.relativePath,
        hintDisplayName = place.displayName,
        hintSize = size,
        createdAt = now,
        missingSince = null,
    )

    private fun Identity.entity(old: TrackIdentityEntity) = old.copy(
        contentKey = Hex.bytes(contentKey),
        durationMs = durationMs,
        recordingMbid = Hex.mbidBytes(recordingMbid),
        hintVolumeName = hint?.volume,
        hintRelativePath = hint?.relativePath,
        hintDisplayName = hint?.displayName,
        hintSize = hintSize,
        missingSince = missingSince,
    )

    companion object {
        /**
         * Raised after every pass that wrote identities, in any library of the process: covers that follow an identity
         * may now belong to another file (docs/library.md §13.3).
         */
        val changes = kotlinx.coroutines.flow.MutableStateFlow(0L)

        private const val TAG = "IdentityAttacher"
        private const val CHUNK = 500
        private val PENDING = setOf(DurationSource.PENDING_WALK, DurationSource.PENDING_FLAC_END)

        fun identity(entity: TrackIdentityEntity): Identity {
            val volume = entity.hintVolumeName
            val path = entity.hintRelativePath
            val name = entity.hintDisplayName
            return Identity(
                id = entity.id,
                contentKey = Hex.text(entity.contentKey),
                durationMs = entity.durationMs,
                recordingMbid = Hex.mbidText(entity.recordingMbid),
                hint = if (volume != null && path != null && name != null) Place(volume, path, name) else null,
                hintSize = entity.hintSize,
                createdAt = entity.createdAt,
                missingSince = entity.missingSince,
                startMs = entity.startMs,
            )
        }
    }
}

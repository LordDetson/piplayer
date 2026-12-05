package io.github.lorddetson.piplayer.library.identity

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lorddetson.piplayer.TestFiles
import io.github.lorddetson.piplayer.covers.CoverCopy
import io.github.lorddetson.piplayer.covers.OwnCovers
import io.github.lorddetson.piplayer.library.FakeMediaIndex
import io.github.lorddetson.piplayer.library.FakeMediaIndex.Companion.PRIMARY
import io.github.lorddetson.piplayer.library.FakeMediaIndex.Companion.row
import io.github.lorddetson.piplayer.library.FakeRules
import io.github.lorddetson.piplayer.library.db.LibraryDatabase
import io.github.lorddetson.piplayer.library.playlists.EntryHint
import io.github.lorddetson.piplayer.library.playlists.PlaylistLinks
import io.github.lorddetson.piplayer.library.sync.IndexRow
import io.github.lorddetson.piplayer.library.sync.LibrarySync
import io.github.lorddetson.piplayer.library.tagpass.DurationSource
import androidx.room3.useReaderConnection
import androidx.room3.useWriterConnection
import io.github.lorddetson.piplayer.userdata.Favorites
import io.github.lorddetson.piplayer.userdata.ListenOutcome
import io.github.lorddetson.piplayer.userdata.Listens
import io.github.lorddetson.piplayer.userdata.NewEntry
import io.github.lorddetson.piplayer.userdata.PlayStats
import io.github.lorddetson.piplayer.userdata.PlaylistEntity
import io.github.lorddetson.piplayer.userdata.PlaylistEntryEntity
import io.github.lorddetson.piplayer.userdata.Playlists
import io.github.lorddetson.piplayer.userdata.TrackIdentityEntity
import io.github.lorddetson.piplayer.userdata.TrackLyricsOffset
import io.github.lorddetson.piplayer.userdata.TrackLyricsOffsets
import io.github.lorddetson.piplayer.userdata.UserDatabase
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The attach pass on a fake media index and the real databases (docs/library.md §8.2): the keys the tag pass would
 * store are set directly, so a test can move, rename and change files as it likes.
 */
@RunWith(AndroidJUnit4::class)
class IdentityAttacherTest {

    private val context = TestFiles.targetContext
    private val library = LibraryDatabase.open(context, file = null)
    private val user = UserDatabase.open(context, name = null)
    private val index = FakeMediaIndex()
    private val sync = LibrarySync(library, index, mayRead = { true }, FakeRules())
    private var now = 1_800_000_000_000L
    private val attacher = IdentityAttacher(library, user, sync, clock = { now })

    @After
    fun close() {
        attacher.close()
        sync.close()
        library.close()
        user.close()
    }

    private fun key(n: Int) = "%064x".format(n)

    /** Stores what the tag pass would store for the file of index row [mediaStoreId]. */
    private suspend fun keyed(mediaStoreId: Long, key: String, durationMs: Long = 200_000, source: String = DurationSource.HEADER) {
        val file = library.library().files().single { it.mediaStoreId == mediaStoreId }
        library.library().setContent(file.id, key, durationMs, source)
    }

    private suspend fun fileId(mediaStoreId: Long) = library.library().files().single { it.mediaStoreId == mediaStoreId }.id

    private suspend fun identities() = user.identities().identities()

    private fun place(row: IndexRow) = Triple(row.volume, row.relativePath, row.displayName)

    @Test
    fun everyKeyedFileWithASettledLengthGetsAnIdentityWithItsPlace() = runBlocking<Unit> {
        val a = row(1, path = "Music/A/", name = "a.mp3")
        index.volume().rows = listOf(a, row(2), row(3))
        sync.sync()
        keyed(1, key(1))
        keyed(2, key(2), source = DurationSource.PENDING_WALK)

        attacher.attach()

        val stored = identities().single()
        assertThat(stored.contentKey).isEqualTo(Hex.bytes(key(1)))
        assertThat(Triple(stored.hintVolumeName, stored.hintRelativePath, stored.hintDisplayName)).isEqualTo(place(a))
        assertThat(stored.hintSize).isEqualTo(a.size)
        assertThat(stored.durationMs).isEqualTo(200_000)
        assertThat(stored.createdAt).isEqualTo(now)
        assertThat(stored.missingSince).isNull()
    }

    @Test
    fun aPassThatChangesNothingWritesNothingAndRaisesNoCounter() = runBlocking<Unit> {
        index.volume().rows = listOf(row(1))
        sync.sync()
        keyed(1, key(1))
        attacher.attach()
        val before = identities()

        val plan = attacher.attach()

        assertThat(plan.isEmpty).isTrue()
        assertThat(identities().map { it.id }).isEqualTo(before.map { it.id })
        assertThat(user.user().changeCounter()).isZero()
    }

    @Test
    fun aFileMovedInTheIndexKeepsItsIdentityAndTheHintFollows() = runBlocking<Unit> {
        index.volume().rows = listOf(row(1, path = "Music/A/"))
        sync.sync()
        keyed(1, key(1))
        attacher.attach()
        val id = identities().single().id

        // The same index row in another folder: an incremental sync keeps the file and what the pass found.
        index.volume().rows = listOf(row(1, path = "Music/B/", generation = 10))
        sync.sync()
        attacher.attach()

        with(identities().single()) {
            assertThat(this.id).isEqualTo(id)
            assertThat(hintRelativePath).isEqualTo("Music/B/")
        }
    }

    @Test
    fun aFileCopiedAndDeletedUnderANewIndexIdKeepsItsIdentityByKey() = runBlocking<Unit> {
        index.volume().rows = listOf(row(1, path = "Music/A/", name = "song.mp3"))
        sync.sync()
        keyed(1, key(1))
        attacher.attach()
        val id = identities().single().id

        index.volume().rows = listOf(row(2, path = "Music/Renamed/", name = "Song (2).mp3", generation = 10))
        sync.sync()
        attacher.attach()
        // The new file is not read yet: the identity waits as missing, and is not deleted.
        assertThat(identities().single().missingSince).isEqualTo(now)

        now += 60_000
        keyed(2, key(1))
        attacher.attach()

        with(identities().single()) {
            assertThat(this.id).isEqualTo(id)
            assertThat(hintDisplayName).isEqualTo("Song (2).mp3")
            assertThat(missingSince).isNull()
        }
    }

    @Test
    fun anIndexRebuildWithNewIdsKeepsTheFileAndItsIdentity() = runBlocking<Unit> {
        index.volume().rows = listOf(row(1, name = "a.mp3"), row(2, name = "b.mp3"))
        sync.sync()
        keyed(1, key(1))
        keyed(2, key(2))
        attacher.attach()
        val before = identities().associate { it.hintDisplayName to it.id }
        val fileA = fileId(1)

        index.volume().version = "2"
        index.volume().rows = listOf(row(101, name = "a.mp3"), row(102, name = "b.mp3"))
        sync.sync()
        attacher.attach()

        assertThat(fileId(101)).isEqualTo(fileA)
        assertThat(identities().associate { it.hintDisplayName to it.id }).isEqualTo(before)
    }

    @Test
    fun aFileWhoseAudioChangedInPlaceKeepsItsIdentity() = runBlocking<Unit> {
        index.volume().rows = listOf(row(1))
        sync.sync()
        keyed(1, key(1))
        attacher.attach()
        val id = identities().single().id

        // A gain tool rewrote the frames: another size, so the sync forgets the key until the pass reads it again.
        index.volume().rows = listOf(row(1, generation = 10).copy(size = 9_999))
        sync.sync()
        keyed(1, key(2), durationMs = 200_300)
        attacher.attach()

        with(identities().single()) {
            assertThat(this.id).isEqualTo(id)
            assertThat(contentKey).isEqualTo(Hex.bytes(key(2)))
            assertThat(hintSize).isEqualTo(9_999)
        }
    }

    @Test
    fun aDeletedFilesIdentityGoesMissingAndIsDeletedThirtyDaysLater() = runBlocking<Unit> {
        index.volume().rows = listOf(row(1))
        sync.sync()
        keyed(1, key(1))
        attacher.attach()

        index.volume().rows = emptyList()
        sync.sync()
        attacher.attach()
        assertThat(identities().single().missingSince).isEqualTo(now)

        now += IdentityMatcher.KEEP_MISSING_MS - 1
        attacher.attach()
        assertThat(identities()).hasSize(1)

        now += 1
        attacher.attach()
        assertThat(identities()).isEmpty()
    }

    /** Writes [sql] into the user database. */
    private suspend fun execute(sql: String) = user.useWriterConnection { c -> c.usePrepared(sql) { it.step() } }

    /** Each `play_stats` row: identity, play count and the folded listening counts (docs/library.md §15.7). */
    private suspend fun counts(): List<List<Long>> = user.useReaderConnection { c ->
        c.usePrepared("SELECT identity_id, play_count, early_skips, late_skips, finished FROM play_stats ORDER BY identity_id") { s ->
            buildList { while (s.step()) add(List(5) { s.getLong(it) }) }
        }
    }

    @Test
    fun anIdentityWithOnlyListeningOutcomesIsDeletedThirtyDaysAfterItWentMissingWithThem() = runBlocking<Unit> {
        index.volume().rows = listOf(row(1), row(2))
        sync.sync()
        keyed(1, key(1))
        keyed(2, key(2))
        attacher.attach()
        val (listened, played) = identities().sortedBy { it.id }.map { it.id }
        Listens(user).record(listened, startedAt = 5, listenedMs = 4_000, durationMs = 200_000, ListenOutcome.EARLY_SKIP)
        Listens(user).record(played, startedAt = 6, listenedMs = 4_000, durationMs = 200_000, ListenOutcome.EARLY_SKIP)
        execute(
            "INSERT INTO play_stats (identity_id, play_count, listened_ms, last_played_at, early_skips, late_skips, finished) " +
                "VALUES ($listened, 0, 0, NULL, 1, 2, 3), ($played, 4, 1000, 7, 1, 0, 0)",
        )
        val real = IdentityAttacher(library, user, sync, holders = { user.user().identitiesHoldingData().toSet() }, clock = { now })

        try {
            index.volume().rows = emptyList()
            sync.sync()
            real.attach()
            now += IdentityMatcher.KEEP_MISSING_MS
            real.attach()

            // Listening outcomes keep no identity (docs/library.md §8.1, §15.7): it goes, and its outcomes go with it; the
            // identity with a play stays with its own.
            assertThat(identities().map { it.id }).containsExactly(played)
            assertThat(user.listens().events().map { it.identityId }).containsExactly(played)
            assertThat(counts()).containsExactly(listOf(played, 4L, 1L, 0L, 0L))
        } finally {
            real.close()
        }
    }

    @Test
    fun anIdentityThatHoldsUserDataStays() = runBlocking<Unit> {
        index.volume().rows = listOf(row(1))
        sync.sync()
        keyed(1, key(1))
        attacher.attach()
        val id = identities().single().id
        val holding = IdentityAttacher(library, user, sync, holders = { setOf(id) }, clock = { now })

        try {
            index.volume().rows = emptyList()
            sync.sync()
            holding.attach()
            now += 10 * IdentityMatcher.KEEP_MISSING_MS
            holding.attach()

            assertThat(identities().map { it.id }).containsExactly(id)
        } finally {
            holding.close()
        }
    }

    @Test
    fun lyricsOffsetFollowsWholeFileIdentityWhenFirstIndexed() = runBlocking<Unit> {
        val offset = TrackLyricsOffsets(user) { now }
        val contentKey = key(1)
        // A local file can be played from outside the library before it is indexed.
        offset.adjust(contentKey, 100)
        val holding = IdentityAttacher(library, user, sync, holders = { user.user().identitiesHoldingData().toSet() }, clock = { now })
        try {
            index.volume().rows = listOf(row(1))
            sync.sync()
            keyed(1, contentKey)
            holding.attach()

            val indexed = identities().single()
            assertThat(indexed.startMs).isZero()
            assertThat(indexed.missingSince).isNull()
            assertThat(offset.observe(contentKey).first()).isEqualTo(100)

            index.volume().rows = emptyList()
            sync.sync()
            holding.attach()
            now += IdentityMatcher.KEEP_MISSING_MS
            holding.attach()
            assertThat(identities().map { it.id }).containsExactly(indexed.id)
            assertThat(offset.observe(contentKey).first()).isEqualTo(100)

            index.volume().rows = listOf(row(2, name = "renamed.mp3", path = "Music/Another/"))
            sync.sync()
            keyed(2, contentKey)
            holding.attach()
            val reattached = identities().single()
            assertThat(reattached.id).isEqualTo(indexed.id)
            assertThat(reattached.missingSince).isNull()
            assertThat(reattached.hintDisplayName).isEqualTo("renamed.mp3")
            assertThat(offset.observe(contentKey).first()).isEqualTo(100)
        } finally {
            holding.close()
        }
    }

    @Test
    fun theFingerprintStepComesBeforeThePlaylistHints() = runBlocking<Unit> {
        index.volume().rows = listOf(row(1, path = "Music/A/", name = "a.mp3"), row(2, path = "Music/B/", name = "b.mp3"))
        sync.sync()
        keyed(1, key(1))
        keyed(2, key(2))
        attacher.attach()
        val (a, b) = identities().sortedBy { it.id }.map { it.id }
        // A sounds like the new file (only A's old key has a cached fingerprint, and it matches); B's playlist entry
        // names the new file by name and length.
        val sounds = object : FingerprintSource {
            override suspend fun cached(contentKey: String) =
                if (contentKey == key(1)) CachedPrint(intArrayOf(1), library.library().keyedFiles().firstOrNull()?.format) else null
            override suspend fun compute(file: KeyedFile) = intArrayOf(1)
        }
        val hints = object : PlaylistLinks {
            override suspend fun identityHints() = mapOf(b to listOf(EntryHint(PRIMARY, "Music/B/", "b.mp3", 200_000)))
            override suspend fun link(files: List<KeyedFile>) = Unit
        }
        val ordered = IdentityAttacher(
            library, user, sync, holders = { setOf(a, b) }, fingerprints = FingerprintStep(sounds, similar = { _, _ -> true }),
            clock = { now }, playlists = hints,
        )

        try {
            index.volume().rows = listOf(row(3, path = "Music/New/", name = "b.mp3", generation = 10))
            sync.sync()
            keyed(3, key(3))
            now += 1
            ordered.attach()

            val byId = identities().associateBy { it.id }
            assertThat(byId.getValue(a).contentKey).isEqualTo(Hex.bytes(key(3)))
            assertThat(byId.getValue(b).contentKey).isEqualTo(Hex.bytes(key(2)))
            assertThat(byId.getValue(b).missingSince).isNotNull()
            assertThat(byId.keys).containsExactlyInAnyOrder(a, b)
        } finally {
            ordered.close()
        }
    }

    /**
     * Identity A held data and went missing; a new file b.mp3 (key 3) arrived, and the pass gave it a new identity N.
     * Runs [pass] with an attacher whose step 4 matches every file (while A's old key is [fingerprinted]) and calls
     * [onCached] and [onCompute] as hooks, so that a test writes user data at a set point between the plan and a
     * takeover; the real user data is the holders.
     */
    private suspend fun afterTakeoverRace(
        hints: PlaylistLinks? = null,
        fingerprinted: Boolean = true,
        onCached: suspend (String) -> Unit = {},
        onCompute: suspend (KeyedFile) -> Unit = {},
        pass: suspend (a: Long) -> Unit,
    ) {
        index.volume().rows = listOf(row(1, path = "Music/A/", name = "a.mp3"))
        sync.sync()
        keyed(1, key(1))
        attacher.attach()
        val a = identities().single().id
        user.favorites().add(a, now)
        val format = library.library().keyedFiles().single().format
        val sounds = object : FingerprintSource {
            override suspend fun cached(contentKey: String): CachedPrint? {
                onCached(contentKey)
                return if (fingerprinted && contentKey == key(1)) CachedPrint(intArrayOf(1), format) else null
            }

            override suspend fun compute(file: KeyedFile): IntArray {
                onCompute(file)
                return intArrayOf(1)
            }
        }
        val racing = IdentityAttacher(
            library, user, sync, holders = { user.user().identitiesHoldingData().toSet() },
            fingerprints = FingerprintStep(sounds, similar = { _, _ -> true }), clock = { now }, playlists = hints,
        )
        try {
            index.volume().rows = listOf(row(3, path = "Music/New/", name = "b.mp3", generation = 10))
            sync.sync()
            keyed(3, key(3))
            now += 1
            racing.attach()
            pass(a)
        } finally {
            racing.close()
        }
    }

    private suspend fun idOfKey(key: String) = user.identities().idOfKey(Hex.bytes(key))

    @Test
    fun step4LeavesANewIdentityThatGainedAFavoriteWhileItFingerprinted() = runBlocking<Unit> {
        // The user favorites the new file while step 4 fingerprints it: N holds data now and must stay.
        afterTakeoverRace(onCompute = { file -> user.favorites().add(idOfKey(file.contentKey)!!, now) }) { a ->
            val n = idOfKey(key(3))
            assertThat(n).isNotNull().isNotEqualTo(a)
            assertThat(user.favorites().favorites().map { it.identityId }).containsExactlyInAnyOrder(a, n)
            assertThat(identities().single { it.id == a }.missingSince).isNotNull()
        }
    }

    @Test
    fun step5LeavesANewIdentityThatGainedAPlaylistEntryMeanwhile() = runBlocking<Unit> {
        // A's entry names b.mp3 by name and length; while step 4 runs, the user adds b.mp3 to a playlist under N.
        var entry = 0L
        val hints = object : PlaylistLinks {
            override suspend fun identityHints() =
                mapOf(identities().minOf { it.id } to listOf(EntryHint(PRIMARY, "Music/A/", "b.mp3", 200_000)))
            override suspend fun link(files: List<KeyedFile>) = Unit
        }
        afterTakeoverRace(
            hints = hints,
            // No fingerprint for A: step 4 takes nothing, so the takeover is step 5's.
            fingerprinted = false,
            onCached = { contentKey ->
                if (contentKey == key(1) && entry == 0L) {
                    val playlist = user.playlists().addPlaylist(PlaylistEntity(name = "P", createdAt = now, updatedAt = now))
                    user.playlists().addEntries(listOf(PlaylistEntryEntity(
                        playlistId = playlist, position = 0, identityId = idOfKey(key(3))!!, hintVolumeName = null,
                        hintRelativePath = null, hintDisplayName = null, hintDurationMs = null, hintContentKey = null,
                        hintRecordingMbid = null, hintTitle = null, hintArtist = null,
                    )))
                    entry = user.playlists().entries(playlist).single().id
                }
            },
        ) { a ->
            val n = user.playlists().entry(entry)!!.identityId
            assertThat(identities().map { it.id }).contains(n)
            assertThat(identities().single { it.id == n }.contentKey).isEqualTo(Hex.bytes(key(3)))
            assertThat(identities().single { it.id == a }.missingSince).isNotNull()
        }
    }

    @Test
    fun aTakeoverMovesTheAlbumMembersOfTheIdentityItReplaces() = runBlocking<Unit> {
        // A mirror run during step 4 records N on a referenced album; A takes over b.mp3 and so takes N's place there.
        afterTakeoverRace(onCompute = { file -> user.favorites().addMember("album", idOfKey(file.contentKey)!!) }) { a ->
            assertThat(idOfKey(key(3))).isEqualTo(a)
            assertThat(user.favorites().members().filter { m -> identities().any { it.id == m.identityId } }.map { it.albumKey to it.identityId })
                .containsExactly("album" to a)
        }
    }

    @Test
    fun listeningWhileStep4FingerprintsNeitherKeepsTheNewIdentityNorIsLost() = runBlocking<Unit> {
        // The user plays b.mp3 for a moment under N while step 4 fingerprints it (docs/library.md §8.1, §15.7): A still
        // takes the file over, and the outcome becomes A's.
        afterTakeoverRace(
            onCompute = { file ->
                Listens(user).record(idOfKey(file.contentKey)!!, startedAt = 5, listenedMs = 1_000, durationMs = 200_000, ListenOutcome.EARLY_SKIP)
            },
        ) { a ->
            assertThat(idOfKey(key(3))).isEqualTo(a)
            assertThat(identities().map { it.id }).containsExactly(a)
            assertThat(user.listens().events().map { it.identityId to it.startedAt }).containsExactly(a to 5L)
        }
    }

    @Test
    fun aTakeoverAddsTheFoldedListeningCountsOfTheIdentityItReplaces() = runBlocking<Unit> {
        var replaced = 0L
        afterTakeoverRace(
            onCompute = { file ->
                if (replaced == 0L) {
                    replaced = idOfKey(file.contentKey)!!
                    val a = idOfKey(key(1))!!
                    // A has counts of its own and an event at the same start as one of N's, which stays A's alone.
                    Listens(user).record(a, startedAt = 5, listenedMs = 1_000, durationMs = 200_000, ListenOutcome.EARLY_SKIP)
                    Listens(user).record(replaced, startedAt = 5, listenedMs = 9_000, durationMs = 200_000, ListenOutcome.EARLY_SKIP)
                    Listens(user).record(replaced, startedAt = 6, listenedMs = 200_000, durationMs = 200_000, ListenOutcome.FINISHED)
                    execute(
                        "INSERT INTO play_stats (identity_id, play_count, listened_ms, last_played_at, early_skips, late_skips, finished) " +
                            "VALUES ($a, 0, 0, NULL, 1, 1, 1), ($replaced, 0, 0, NULL, 2, 0, 5)",
                    )
                }
            },
        ) { a ->
            assertThat(idOfKey(key(3))).isEqualTo(a)
            assertThat(counts()).containsExactly(listOf(a, 0L, 3L, 1L, 6L))
            assertThat(user.listens().events().map { Triple(it.identityId, it.startedAt, it.listenedMs) })
                .containsExactly(Triple(a, 5L, 1_000L), Triple(a, 6L, 200_000L))
        }
    }

    @Test
    fun userDataForANewIdentityATakeoverDeletedGoesToTheIdentityThatTookItsFile() = runBlocking<Unit> {
        // Each writer read N for b.mp3 while step 4 fingerprinted, and writes after the takeover deleted N: what it
        // writes must go to A, which holds b.mp3's key now (docs/library.md §8.2), not to N, which nothing shows.
        val playlists = Playlists(user) { now }
        val dir = File(context.cacheDir, "attacher-covers").apply { deleteRecursively(); mkdirs() }
        var stale = 0L
        var playlist = 0L
        var removed: PlaylistEntryEntity? = null
        try {
            afterTakeoverRace(
                onCompute = { file ->
                    if (stale == 0L) {
                        stale = idOfKey(file.contentKey)!!
                        // An entry of N removed now, before the takeover's transaction, is put back by an undo later.
                        playlist = playlists.create("P")
                        playlists.add(playlist, listOf(NewEntry(stale, PRIMARY, "Music/New/", "b.mp3", 200_000, contentKey = Hex.bytes(file.contentKey))))
                        removed = playlists.remove(playlists.entries(playlist).single().id)
                    }
                },
            ) { a ->
                assertThat(idOfKey(key(3))).isEqualTo(a)
                assertThat(identities().map { it.id }).doesNotContain(stale)
                val heldKey = Hex.bytes(key(3))

                val favorited = Favorites(user) { now }.set(stale, favorite = true, contentKey = heldKey)
                val played = PlayStats(user).record(stale, startedAt = 5, listenedMs = 6, contentKey = heldKey)
                playlists.add(playlist, listOf(NewEntry(stale, PRIMARY, "Music/New/", "b.mp3", 200_000, contentKey = heldKey)))
                playlists.restore(removed!!)
                File(dir, "c.jpg").writeBytes(byteArrayOf(1))
                val covered = OwnCovers(user, dir).setTrack(stale, CoverCopy("c.jpg", 1, 1), contentKey = heldKey)

                assertThat(user.favorites().favorites().map { it.identityId }).containsOnly(a)
                assertThat(user.plays().events().map { it.identityId }).containsExactly(a)
                assertThat(playlists.entries(playlist).map { it.identityId }).containsExactly(a, a)
                assertThat(user.covers().trackCovers().map { it.identityId }).containsExactly(a)
                assertThat(user.user().identitiesHoldingData()).containsExactly(a)
                assertThat(favorited).isTrue()
                assertThat(played).isEqualTo(a)
                assertThat(covered).isTrue()
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun userDataForADeletedIdentityWhoseKeyNoIdentityHoldsIsNotWritten() = runBlocking<Unit> {
        // N went and no identity holds the key the writer read: a song's data has nowhere to go, an entry keeps its
        // hints without an identity for the linking of a later pass, and the cover's copy goes.
        index.volume().rows = listOf(row(1))
        sync.sync()
        keyed(1, key(1))
        attacher.attach()
        val gone = identities().single().id
        user.identities().delete(listOf(gone))
        val nobodys = Hex.bytes(key(9))
        val playlists = Playlists(user) { now }
        val playlist = playlists.create("P")
        val dir = File(context.cacheDir, "attacher-covers").apply { deleteRecursively(); mkdirs() }
        try {
            val favorited = Favorites(user) { now }.set(gone, favorite = true, contentKey = nobodys)
            val played = PlayStats(user).record(gone, startedAt = 5, listenedMs = 6, contentKey = nobodys)
            playlists.add(playlist, listOf(NewEntry(gone, PRIMARY, "Music/", "a.mp3", 200_000, contentKey = nobodys)))
            File(dir, "c.jpg").writeBytes(byteArrayOf(1))
            val covered = OwnCovers(user, dir).setTrack(gone, CoverCopy("c.jpg", 1, 1), contentKey = nobodys)

            assertThat(user.favorites().favorites()).isEmpty()
            assertThat(user.plays().events()).isEmpty()
            assertThat(playlists.entries(playlist).single().identityId).isNull()
            assertThat(playlists.entries(playlist).single().hintDisplayName).isEqualTo("a.mp3")
            assertThat(user.covers().trackCovers()).isEmpty()
            assertThat(File(dir, "c.jpg")).doesNotExist()
            assertThat(user.user().identitiesHoldingData()).isEmpty()
            assertThat(favorited).isFalse()
            assertThat(played).isNull()
            assertThat(covered).isFalse()
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun aMissingIdentityThatGainsAnEntryWhileThePassPlansIsNotDeleted() = runBlocking<Unit> {
        // An identity missing for 30 days without data: while the pass plans its deletion, an undo puts its entry back.
        // The deletion is checked again in the pass's write transaction (docs/library.md §8.1), so the entry keeps it.
        index.volume().rows = listOf(row(1))
        sync.sync()
        keyed(1, key(1))
        attacher.attach()
        val id = identities().single().id
        index.volume().rows = emptyList()
        sync.sync()
        attacher.attach()
        now += IdentityMatcher.KEEP_MISSING_MS
        val playlists = Playlists(user) { now }
        val playlist = playlists.create("P")
        var reads = 0
        val racing = IdentityAttacher(
            library, user, sync,
            holders = {
                val holding = user.user().identitiesHoldingData().toSet()
                if (reads++ == 0) {
                    playlists.add(playlist, listOf(NewEntry(id, PRIMARY, "Music/", "a.mp3", 200_000, contentKey = Hex.bytes(key(1)))))
                }
                holding
            },
            clock = { now },
        )
        try {
            racing.attach()

            assertThat(identities().map { it.id }).containsExactly(id)
            assertThat(playlists.entries(playlist).single().identityId).isEqualTo(id)
        } finally {
            racing.close()
        }
    }

    @Test
    fun theRequestedPassRunsInTheBackground() = runBlocking<Unit> {
        index.volume().rows = listOf(row(1), row(2, volume = PRIMARY))
        sync.sync()
        keyed(1, key(1))
        keyed(2, key(2))

        attacher.request()
        attacher.awaitIdle()

        assertThat(identities()).hasSize(2)
    }

    @Test
    fun anOffsetSavedDuringPlanningKeepsItsIdentityAndAttachesInThatPass() = runBlocking<Unit> {
        val song = row(1, path = "Music/First/", name = "first.mp3")
        index.volume().rows = listOf(song, row(2))
        sync.sync()
        keyed(1, key(1))
        keyed(2, key(2))

        var savedId: Long? = null
        val racing = IdentityAttacher(
            library, user, sync,
            holders = {
                if (savedId == null) {
                    savedId = user.identities().add(
                        TrackIdentityEntity(
                            contentKey = Hex.bytes(key(1)), startMs = 0, durationMs = null, recordingMbid = null,
                            hintVolumeName = null, hintRelativePath = null, hintDisplayName = null, hintSize = null,
                            createdAt = now, missingSince = now,
                        ),
                    ).also { user.trackLyricsOffsets().save(TrackLyricsOffset(it, 100)) }
                }
                user.user().identitiesHoldingData().toSet()
            },
            clock = { now },
        )
        try {
            racing.attach()

            val id = checkNotNull(savedId)
            val stored = identities().single { it.id == id }
            assertThat(stored.missingSince).isNull()
            assertThat(Triple(stored.hintVolumeName, stored.hintRelativePath, stored.hintDisplayName)).isEqualTo(place(song))
            assertThat(user.trackLyricsOffsets().offset(id)).isEqualTo(100)
            assertThat(identities().map { Hex.text(it.contentKey) }).containsExactlyInAnyOrder(key(1), key(2))
        } finally {
            racing.closeAndJoin()
        }
    }
}

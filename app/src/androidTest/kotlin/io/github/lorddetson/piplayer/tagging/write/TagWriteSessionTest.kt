package io.github.lorddetson.piplayer.tagging.write

import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lorddetson.piplayer.TestFiles
import io.github.lorddetson.piplayer.fakes.Fixtures
import io.github.lorddetson.piplayer.library.values.DecidedField
import io.github.lorddetson.piplayer.nativelib.taglib.Id3v1WritePolicy
import io.github.lorddetson.piplayer.tagging.TagArtwork
import io.github.lorddetson.piplayer.tagging.TagReadGuard
import io.github.lorddetson.piplayer.tagging.TagTarget
import io.github.lorddetson.piplayer.tagging.TaggerResult
import io.github.lorddetson.piplayer.tagging.TaggerTesting
import io.github.lorddetson.piplayer.userdata.TagApplyItem
import io.github.lorddetson.piplayer.userdata.FileReferences
import io.github.lorddetson.piplayer.userdata.TagApplyQueue
import io.github.lorddetson.piplayer.userdata.TagWriteJournal
import io.github.lorddetson.piplayer.userdata.UserDatabase
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TagWriteSessionTest {
    private val context = TestFiles.targetContext
    private val library = TaggerTesting.freshDatabase("tag-write-session-library.db")
    private val client = TaggerTesting.client(library.first, TagReadGuard.DEFAULT_TIMEOUT)
    private val databaseName = "tag-write-session-user.db"
    private val directory = File(context.cacheDir, "tag-write-session-test")
    private val original = TestFiles.copy("playback/tagged-44100-stereo.mp3")
    private val uri = Uri.parse("content://test-fixture/audio/1")
    private val access = object : TagWriteAccess {
        override fun requestAccess(files: List<Uri>) = error("The activity owns consent")
        override fun openForWrite(file: Uri): ParcelFileDescriptor {
            check(file == uri)
            return ParcelFileDescriptor.open(original, ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_TRUNCATE)
        }
    }

    @After
    fun close() {
        client.close()
        library.first.close()
        context.deleteDatabase(databaseName)
        directory.deleteRecursively()
    }

    @Test
    fun anApprovedWriteAfterRestartUsesTheJournalAndPreservesTheAudioKey() = runBlocking<Unit> {
        val initialBytes = original.readBytes()
        val target = target()
        val db = UserDatabase.open(context, databaseName)
        val queued: QueuedTagWrite.Ready
        try {
            val result = session(db).prepare(target) {
                TagDiff.between(it.properties, mapOf("TITLE" to listOf("Approved after reopening")))
            }
            assertThat(result).isInstanceOf(QueuedTagWrite.Ready::class.java)
            queued = result as QueuedTagWrite.Ready
            assertThat(original.readBytes()).isEqualTo(initialBytes)
            val pending = requireNotNull(TagWriteJournal(db).entry(queued.id))
            assertThat(pending.state).isEqualTo("pending")
            assertThat(TagWriteRecord.decode(pending.diff)?.writtenPartHashes)
                .containsEntry(DecidedField.TITLE.code, FileReferences.hash("Approved after reopening"))
        } finally {
            db.close()
        }
        val reopened = UserDatabase.open(context, databaseName)
        try {
            val indexed = mutableListOf<Uri>()
            val writer = session(reopened, object : TagWriteAccess by access {
                override suspend fun onVerified(file: Uri) {
                    assertThat(TagWriteJournal(reopened).entry(queued.id)?.state).isEqualTo("verified")
                    indexed += file
                }
            })
            assertThat(writer.write(queued.id, target, consent = false)).isEqualTo(WriteBackResult.NEEDS_CONSENT)
            assertThat(original.readBytes()).isEqualTo(initialBytes)
            assertThat(indexed).isEmpty()
            assertThat(writer.write(queued.id, target, consent = true)).isEqualTo(WriteBackResult.VERIFIED)
            assertThat(indexed).containsExactly(uri)
            val after = TestFiles.open(original).use {
                (client.read(target.taggerTarget, it, original.name) as TaggerResult.Replied).value.report
            }
            assertThat(after.content?.key).isEqualTo(target.contentKey)
            assertThat(after.properties["TITLE"]).containsExactly("Approved after reopening")
            assertThat(TagWriteJournal(reopened).entry(queued.id)?.state).isEqualTo("verified")
            assertThat(TagWriteJournal(reopened).interrupted()).isEmpty()
            assertThat(writer.write(queued.id, target, consent = true)).isEqualTo(WriteBackResult.VERIFIED)
            assertThat(indexed).containsExactly(uri)
        } finally {
            reopened.close()
        }
    }

    @Test
    fun aCoverOnlyWriteCanBeVerifiedAndUndoneFromItsSnapshot() = runBlocking<Unit> {
        TestFiles.assets.open("playback/cover-back-then-front.mp3").use { source ->
            original.outputStream().use { source.copyTo(it) }
        }
        val target = target()
        val before = read(target)
        val replacement = Fixtures.bytes("caa/front-250.jpg")
        val artwork = TagArtwork.of("image/jpeg", "", replacement)
        val database = UserDatabase.open(context, databaseName)
        try {
            val writer = session(database)
            val selected = writer.prepare(target) { report -> TagDiff(report.properties, emptyMap(), frontCovers = listOf(artwork)) }
            assertThat(selected).isInstanceOf(QueuedTagWrite.Ready::class.java)
            val written = selected as QueuedTagWrite.Ready
            assertThat(writer.write(written.id, target, consent = true)).isEqualTo(WriteBackResult.VERIFIED)

            val after = read(target)
            assertThat(after.content?.key).isEqualTo(target.contentKey)
            assertThat(after.properties).isEqualTo(before.properties)
            assertThat(after.pictures.single { it.pictureType == "Front Cover" }.sizeBytes).isEqualTo(replacement.size)
            assertThat(after.pictures.single { it.pictureType == "Back Cover" }).isEqualTo(before.pictures.single { it.pictureType == "Back Cover" })

            val undo = requireNotNull(writer.prepareUndo(written.id, target))
            val reversal = undo.queued as QueuedTagWrite.Ready
            assertThat(writer.write(reversal.id, target, consent = false)).isEqualTo(WriteBackResult.NEEDS_CONSENT)
            assertThat(writer.write(reversal.id, target, consent = true)).isEqualTo(WriteBackResult.VERIFIED)
            assertThat(read(target).pictures).isEqualTo(before.pictures)
            assertThat(read(target).content?.key).isEqualTo(target.contentKey)

            val second = writer.prepare(target) { report ->
                TagDiff(report.properties, emptyMap(), frontCovers = listOf(artwork))
            } as QueuedTagWrite.Ready
            assertThat(writer.write(second.id, target, consent = true)).isEqualTo(WriteBackResult.VERIFIED)
            val external = artwork.copy(description = "Edited elsewhere")
            ParcelFileDescriptor.open(original, ParcelFileDescriptor.MODE_READ_WRITE).use {
                assertThat(client.writeWorkingCopy(target.taggerTarget, it, emptyMap(), frontCovers = listOf(external)))
                    .isEqualTo(TaggerResult.Replied(true))
            }
            val conflict = requireNotNull(writer.prepareUndo(second.id, target))
            assertThat(conflict.queued).isEqualTo(QueuedTagWrite.Skipped(PreparationFailure.NO_CHANGES))
            assertThat(conflict.conflicts).containsExactly(FRONT_COVER)
            assertThat(read(target).pictures.single { it.pictureType == FRONT_COVER }.description).isEqualTo("Edited elsewhere")
        } finally {
            database.close()
        }
    }

    @Test
    fun anId3v1OnlyRemovalRequiresConsentAndUndoRestoresTheExactFile() = runBlocking<Unit> {
        loadLegacyFixture()
        val before = original.readBytes()
        val target = target()
        val database = UserDatabase.open(context, databaseName)
        try {
            val writer = session(database)
            val queued = writer.prepare(target, id3v1Policy = Id3v1WritePolicy.REMOVE) {
                TagDiff(it.properties, emptyMap())
            }
            assertThat(queued).isInstanceOf(QueuedTagWrite.Ready::class.java)
            val written = queued as QueuedTagWrite.Ready
            assertThat(writer.write(written.id, target, consent = false)).isEqualTo(WriteBackResult.NEEDS_CONSENT)
            assertThat(original.readBytes()).isEqualTo(before)
            assertThat(writer.write(written.id, target, consent = true)).isEqualTo(WriteBackResult.VERIFIED)
            assertThat(original.readBytes()).isEqualTo(before.copyOf(before.size - 128))
            assertThat(read(target).content?.key).isEqualTo(target.contentKey)
            assertThat(writer.historyForTrack(target.identityId).single().legacyId3Change)
                .isEqualTo(LegacyId3Change(java.util.Base64.getEncoder().encodeToString(before.takeLast(128).toByteArray()), null))

            val undo = requireNotNull(writer.prepareUndo(written.id, target))
            assertThat(undo.conflicts).isEmpty()
            assertThat(undo.queued).isInstanceOf(QueuedTagWrite.Ready::class.java)
            val reversal = undo.queued as QueuedTagWrite.Ready
            assertThat(writer.write(reversal.id, target, consent = false)).isEqualTo(WriteBackResult.NEEDS_CONSENT)
            assertThat(original.readBytes()).isEqualTo(before.copyOf(before.size - 128))
            assertThat(writer.write(reversal.id, target, consent = true)).isEqualTo(WriteBackResult.VERIFIED)
            assertThat(original.readBytes()).isEqualTo(before)
        } finally {
            database.close()
        }
    }

    @Test
    fun updatingAFieldFromId3v1CanRestoreTheOriginalFallbackWithoutAddingAnId3v2Value() = runBlocking<Unit> {
        loadLegacyFixture()
        val initialBytes = original.readBytes()
        val target = target()
        val before = read(target)
        val database = UserDatabase.open(context, databaseName)
        try {
            val writer = session(database)
            val written = writer.prepare(target) {
                TagDiff.between(it.properties, mapOf("TITLE" to listOf("Fits ID3v1")))
            } as QueuedTagWrite.Ready
            assertThat(writer.write(written.id, target, consent = true)).isEqualTo(WriteBackResult.VERIFIED)
            assertThat(original.readBytes().takeLast(128)).isNotEqualTo(initialBytes.takeLast(128))

            val undo = requireNotNull(writer.prepareUndo(written.id, target))
            assertThat(undo.conflicts).isEmpty()
            assertThat(writer.write((undo.queued as QueuedTagWrite.Ready).id, target, consent = true))
                .isEqualTo(WriteBackResult.VERIFIED)
            assertThat(original.readBytes().takeLast(128)).isEqualTo(initialBytes.takeLast(128))
            assertThat(read(target).properties).isEqualTo(before.properties)
            val after = TestFiles.open(original).use {
                (client.read(target.taggerTarget, it, original.name, legacyId3Data = true) as TaggerResult.Replied).value.report
            }
            assertThat(after.legacyId3?.otherProperties).doesNotContainKey("TITLE")
        } finally {
            database.close()
        }
    }

    @Test
    fun undoRestoresTheExactTextOfAnExistingId3v2FrameAlongsideId3v1() = runBlocking<Unit> {
        loadLegacyFixture()
        val target = target()
        val decomposed = "Beyonce\u0301"
        ParcelFileDescriptor.open(original, ParcelFileDescriptor.MODE_READ_WRITE).use {
            assertThat(client.writeWorkingCopy(
                target.taggerTarget, it, mapOf("TITLE" to listOf(decomposed)), Id3v1WritePolicy.LEAVE_UNTOUCHED,
            )).isEqualTo(TaggerResult.Replied(true))
        }
        assertThat(read(target).properties["TITLE"]).containsExactly(decomposed)
        val database = UserDatabase.open(context, databaseName)
        try {
            val writer = session(database)
            val written = queued(writer, target)
            assertThat(writer.write(written.id, target, consent = true)).isEqualTo(WriteBackResult.VERIFIED)
            val undo = requireNotNull(writer.prepareUndo(written.id, target))
            assertThat(undo.queued).isInstanceOf(QueuedTagWrite.Ready::class.java)
            assertThat(writer.write((undo.queued as QueuedTagWrite.Ready).id, target, consent = true)).isEqualTo(WriteBackResult.VERIFIED)
            assertThat(read(target).properties["TITLE"]).containsExactly(decomposed)
        } finally {
            database.close()
        }
    }

    @Test
    fun undoKeepsExternallyEditedId3v1ButCanRestoreTheId3v2Field() = runBlocking<Unit> {
        loadLegacyFixture()
        val target = target()
        val database = UserDatabase.open(context, databaseName)
        try {
            val writer = session(database)
            val written = writer.prepare(target) {
                TagDiff.between(it.properties, mapOf("TITLE" to listOf("Fits ID3v1")))
            } as QueuedTagWrite.Ready
            assertThat(writer.write(written.id, target, consent = true)).isEqualTo(WriteBackResult.VERIFIED)
            val external = original.readBytes().takeLast(128).toByteArray().also { tag -> tag[3] = 'X'.code.toByte() }
            ParcelFileDescriptor.open(original, ParcelFileDescriptor.MODE_READ_WRITE).use {
                assertThat(client.writeWorkingCopy(target.taggerTarget, it, emptyMap(), restoreId3v1 = external))
                    .isEqualTo(TaggerResult.Replied(true))
            }

            val undo = requireNotNull(writer.prepareUndo(written.id, target))
            assertThat(undo.conflicts).containsExactly(LEGACY_ID3V1)
            val reversal = undo.queued as QueuedTagWrite.Ready
            assertThat(writer.write(reversal.id, target, consent = true)).isEqualTo(WriteBackResult.VERIFIED)
            assertThat(original.readBytes().takeLast(128).toByteArray()).isEqualTo(external)
            assertThat(read(target).properties["TITLE"]).containsExactly("Xits ID3v1")
        } finally {
            database.close()
        }
    }

    @Test
    fun anInterruptedStreamCanBeRecoveredFromItsVerifiedPrefix() = runBlocking<Unit> {
        val target = target()
        val db = UserDatabase.open(context, databaseName)
        try {
            val session = session(db)
            val queued = queued(session, target)
            val record = checkNotNull(TagWriteJournal(db).entry(queued.id))
            val copy = File(directory, "copies/${record.copyPath}")
            val verifiedBytes = copy.readBytes()

            val interrupted = object : TagWriteAccess by access {
                override fun openForWrite(file: Uri): ParcelFileDescriptor {
                    original.writeBytes(verifiedBytes.copyOf(verifiedBytes.size / 2))
                    throw IOException("Test interruption after truncation")
                }
            }
            assertThat(session(db, interrupted).write(queued.id, target, consent = true)).isEqualTo(WriteBackResult.INTERRUPTED)
            assertThat(TagWriteJournal(db).interrupted().single().state).isEqualTo("streaming")

            assertThat(session.write(queued.id, target, consent = true)).isEqualTo(WriteBackResult.VERIFIED)
            assertThat(original.readBytes()).isEqualTo(verifiedBytes)
            assertThat(copy.exists()).isFalse()
        } finally {
            db.close()
        }
    }

    @Test
    fun backgroundWritesCheckTheWritableDescriptorAndReconfirmAuthorizationBeforeTruncation() = runBlocking<Unit> {
        val target = target()
        val db = UserDatabase.open(context, databaseName)
        try {
            val writer = session(db)
            val writeJournal = TagWriteJournal(db)
            val before = original.readBytes()
            val replacement = File(directory, "replacement.mp3")
            val edited = before + byteArrayOf(1)
            var writable = replacement
            var authorized = false
            var editDuringAuthorization = false
            var authorizationChecks = 0
            val backgroundAccess = object : TagWriteAccess by backgroundAccess() {
                override suspend fun openForBackgroundWrite(file: Uri): ParcelFileDescriptor =
                    ParcelFileDescriptor.open(writable, ParcelFileDescriptor.MODE_READ_WRITE)

                override suspend fun authorizeBackgroundWrite(
                    file: Uri,
                    journal: suspend () -> Unit,
                    truncate: () -> Unit,
                ) {
                    authorizationChecks++
                    assertThat(writeJournal.interrupted().single().state).isEqualTo("pending")
                    if (!authorized) throw SecurityException("The selected tree is no longer approved")
                    if (editDuringAuthorization) original.writeBytes(edited)
                    journal()
                    truncate()
                    assertThat(writeJournal.interrupted().single().state).isEqualTo("streaming")
                }
            }
            val queued = queuedForBackground(writer, target, db, backgroundAccess)
            replacement.writeBytes(before)

            assertThat(writer.write(queued.id, target, consent = true)).isEqualTo(WriteBackResult.NEEDS_CONSENT)
            assertThat(writer.write(queued.id, target, consent = true, backgroundAccess))
                .isEqualTo(WriteBackResult.SOURCE_CHANGED)
            assertThat(replacement.readBytes()).isEqualTo(before)
            assertThat(writeJournal.entry(queued.id)?.state).isEqualTo("pending")
            assertThat(authorizationChecks).isZero()

            writable = original
            assertThat(writer.write(queued.id, target, consent = true, backgroundAccess))
                .isEqualTo(WriteBackResult.NEEDS_CONSENT)
            assertThat(original.readBytes()).isEqualTo(before)
            assertThat(writeJournal.entry(queued.id)?.state).isEqualTo("pending")
            assertThat(authorizationChecks).isEqualTo(1)

            authorized = true
            editDuringAuthorization = true
            assertThat(writer.write(queued.id, target, consent = true, backgroundAccess))
                .isEqualTo(WriteBackResult.SOURCE_CHANGED)
            assertThat(original.readBytes()).isEqualTo(edited)
            assertThat(writeJournal.entry(queued.id)?.state).isEqualTo("pending")

            original.writeBytes(before)
            editDuringAuthorization = false
            assertThat(writer.write(queued.id, target, consent = true, backgroundAccess))
                .isEqualTo(WriteBackResult.VERIFIED)
            assertThat(authorizationChecks).isEqualTo(3)
            assertThat(read(target).properties["TITLE"]).containsExactly("From the background working copy")
        } finally {
            db.close()
        }
    }

    @Test
    fun backgroundRecoveryVerifiesTheFullyWrittenCopyWithoutOpeningAWriteDescriptor() = runBlocking<Unit> {
        val target = target()
        val db = UserDatabase.open(context, databaseName)
        try {
            val writer = session(db)
            val journal = TagWriteJournal(db)
            val indexed = mutableListOf<Uri>()
            val backgroundAccess = object : TagWriteAccess by backgroundAccess() {
                override suspend fun openForBackgroundWrite(file: Uri): ParcelFileDescriptor =
                    error("The original was opened for writing")
                override suspend fun onVerified(file: Uri) {
                    indexed += file
                }
            }
            val queued = queuedForBackground(writer, target, db, backgroundAccess)
            val entry = checkNotNull(journal.entry(queued.id))
            val copy = File(directory, "copies/${entry.copyPath}")
            assertThat(journal.beginStreaming(queued.id)).isTrue()
            original.writeBytes(copy.readBytes())

            assertThat(writer.write(queued.id, target, consent = true, backgroundAccess))
                .isEqualTo(WriteBackResult.VERIFIED)
            assertThat(journal.entry(queued.id)?.state).isEqualTo("verified")
            assertThat(indexed).containsExactly(uri)
            assertThat(copy.exists()).isFalse()
        } finally {
            db.close()
        }
    }

    @Test
    fun backgroundApprovalCannotBeReplacedAfterPreparingAWorkingCopy() = runBlocking<Unit> {
        val target = target()
        val db = UserDatabase.open(context, databaseName)
        try {
            val writer = session(db)
            val journal = TagWriteJournal(db)
            val originalBytes = original.readBytes()
            val approval = backgroundAccess()
            val queued = queuedForBackground(writer, target, db, approval)
            val replacement = object : TagWriteAccess by approval {
                override val backgroundApproval = "different approval"
            }

            assertThat(writer.write(queued.id, target, consent = true, replacement))
                .isEqualTo(WriteBackResult.NEEDS_CONSENT)
            val pending = checkNotNull(journal.entry(queued.id))
            assertThat(pending.state).isEqualTo("pending")
            assertThat(TagWriteRecord.decode(pending.diff)?.backgroundApproval).isEqualTo(approval.backgroundApproval)
            assertThat(original.readBytes()).isEqualTo(originalBytes)
            assertThat(File(directory, "copies/${pending.copyPath}").exists()).isTrue()

            assertThat(writer.write(queued.id, target, consent = true, approval)).isEqualTo(WriteBackResult.VERIFIED)
        } finally {
            db.close()
        }
    }

    @Test
    fun backgroundWriteKeepsTheOriginalWhenApprovalChangesAfterJournaling() = runBlocking<Unit> {
        val target = target()
        val db = UserDatabase.open(context, databaseName)
        try {
            val writer = session(db)
            val writeJournal = TagWriteJournal(db)
            val originalBytes = original.readBytes()
            val approval = backgroundAccess()
            val queued = queuedForBackground(writer, target, db, approval)
            val entry = checkNotNull(writeJournal.entry(queued.id))
            val copy = File(directory, "copies/${entry.copyPath}")
            val editedBytes = copy.readBytes()
            var changeDecisionAfterJournal = true
            var liveApproval = approval.backgroundApproval
            val rechecking = object : TagWriteAccess by approval {
                override suspend fun authorizeBackgroundWrite(file: Uri, journal: suspend () -> Unit, truncate: () -> Unit) {
                    assertThat(liveApproval).isEqualTo(backgroundApproval)
                    journal()
                    assertThat(writeJournal.entry(queued.id)?.state).isEqualTo("streaming")
                    assertThat(original.readBytes()).isEqualTo(originalBytes)
                    if (changeDecisionAfterJournal) liveApproval = "changed decision"
                    if (liveApproval != backgroundApproval) throw SecurityException("The approved decision changed after journaling")
                    truncate()
                }
            }

            assertThat(writer.write(queued.id, target, consent = true, rechecking)).isEqualTo(WriteBackResult.NEEDS_CONSENT)
            assertThat(writeJournal.entry(queued.id)?.state).isEqualTo("pending")
            assertThat(original.readBytes()).isEqualTo(originalBytes)
            assertThat(copy.readBytes()).isEqualTo(editedBytes)
            assertThat(writer.historyForTrack(target.identityId)).isEmpty()

            assertThat(writeJournal.beginStreaming(queued.id)).isTrue()
            liveApproval = approval.backgroundApproval
            assertThat(writer.write(queued.id, target, consent = true, rechecking)).isEqualTo(WriteBackResult.NEEDS_CONSENT)
            assertThat(writeJournal.entry(queued.id)?.state).isEqualTo("streaming")
            assertThat(original.readBytes()).isEqualTo(originalBytes)

            changeDecisionAfterJournal = false
            liveApproval = approval.backgroundApproval
            assertThat(writer.write(queued.id, target, consent = true, rechecking)).isEqualTo(WriteBackResult.VERIFIED)
            assertThat(original.readBytes()).isEqualTo(editedBytes)
            assertThat(writer.historyForTrack(target.identityId).map { it.id }).containsExactly(queued.id)
            assertThat(copy.exists()).isFalse()
        } finally {
            db.close()
        }
    }

    @Test
    fun completedBackgroundRecoveryKeepsItsCopyIfAuthorizationIsRevokedBeforeJournalVerification() = runBlocking<Unit> {
        val target = target()
        val db = UserDatabase.open(context, databaseName)
        try {
            val writer = session(db)
            val journal = TagWriteJournal(db)
            val approval = backgroundAccess()
            val queued = queuedForBackground(writer, target, db, approval)
            val entry = checkNotNull(journal.entry(queued.id))
            val copy = File(directory, "copies/${entry.copyPath}")
            val finishedBytes = copy.readBytes()
            assertThat(journal.beginStreaming(queued.id)).isTrue()
            original.writeBytes(finishedBytes)

            var readOpened = false
            var revoked = true
            val recovery = object : TagWriteAccess by approval {
                override fun openForBackgroundRead(file: Uri): ParcelFileDescriptor {
                    readOpened = true
                    return approval.openForBackgroundRead(file)
                }

                override suspend fun openForBackgroundWrite(file: Uri): ParcelFileDescriptor =
                    error("The completed file was opened for writing")

                override suspend fun authorizeBackgroundVerification(file: Uri, action: suspend () -> Unit) {
                    assertThat(readOpened).isTrue()
                    assertThat(journal.entry(queued.id)?.state).isEqualTo("streaming")
                    if (revoked) throw SecurityException("The selected tree is no longer approved")
                    action()
                    assertThat(journal.entry(queued.id)?.state).isEqualTo("verified")
                }
            }

            assertThat(writer.write(queued.id, target, consent = true, recovery)).isEqualTo(WriteBackResult.NEEDS_CONSENT)
            assertThat(journal.entry(queued.id)?.state).isEqualTo("streaming")
            assertThat(writer.historyForTrack(target.identityId)).isEmpty()
            assertThat(copy.readBytes()).isEqualTo(finishedBytes)
            assertThat(original.readBytes()).isEqualTo(finishedBytes)

            revoked = false
            assertThat(writer.write(queued.id, target, consent = true, recovery)).isEqualTo(WriteBackResult.VERIFIED)
            assertThat(copy.exists()).isFalse()
        } finally {
            db.close()
        }
    }

    @Test
    fun backgroundRecoveryOnlyReplacesAnAuthenticatedPrefixOnTheOriginalInode() = runBlocking<Unit> {
        val target = target()
        val db = UserDatabase.open(context, databaseName)
        try {
            val writer = session(db)
            val journal = TagWriteJournal(db)
            val backgroundAccess = backgroundAccess()
            val queued = queuedForBackground(writer, target, db, backgroundAccess)
            val entry = checkNotNull(journal.entry(queued.id))
            val verifiedBytes = File(directory, "copies/${entry.copyPath}").readBytes()
            val prefix = verifiedBytes.copyOf(verifiedBytes.size / 2)
            val foreign = prefix.copyOf().apply { this[0] = (this[0].toInt() xor 1).toByte() }
            assertThat(journal.beginStreaming(queued.id)).isTrue()
            original.writeBytes(foreign)

            assertThat(writer.write(queued.id, target, consent = true, backgroundAccess))
                .isEqualTo(WriteBackResult.SOURCE_CHANGED)
            assertThat(original.readBytes()).isEqualTo(foreign)

            original.writeBytes(prefix)
            assertThat(writer.write(queued.id, target, consent = true, backgroundAccess))
                .isEqualTo(WriteBackResult.VERIFIED)
            assertThat(original.readBytes()).isEqualTo(verifiedBytes)
        } finally {
            db.close()
        }
    }

    @Test
    fun aFileChangedAfterPreparationIsKept() = runBlocking<Unit> {
        val target = target()
        val db = UserDatabase.open(context, databaseName)
        try {
            val session = session(db)
            val queued = queued(session, target)
            ParcelFileDescriptor.open(original, ParcelFileDescriptor.MODE_READ_WRITE).use {
                assertThat(client.writeWorkingCopy(target.taggerTarget, it, mapOf("TITLE" to listOf("External edit"))))
                    .isEqualTo(TaggerResult.Replied(true))
            }
            val externallyEdited = original.readBytes()

            assertThat(session.write(queued.id, target, consent = true)).isEqualTo(WriteBackResult.SOURCE_CHANGED)
            assertThat(original.readBytes()).isEqualTo(externallyEdited)
            assertThat(TagWriteJournal(db).entry(queued.id)?.state).isEqualTo("pending")
        } finally {
            db.close()
        }
    }

    @Test
    fun aFileTruncatedBeforeTheFirstAttemptIsKept() = runBlocking<Unit> {
        val target = target()
        val db = UserDatabase.open(context, databaseName)
        try {
            val session = session(db)
            val queued = queued(session, target)
            original.writeBytes(byteArrayOf())

            assertThat(session.write(queued.id, target, consent = true)).isEqualTo(WriteBackResult.SOURCE_CHANGED)
            assertThat(original.length()).isZero()
        } finally {
            db.close()
        }
    }

    @Test
    fun undoRestoresUnchangedKeysAndLeavesConflictsVisible() = runBlocking<Unit> {
        val db = UserDatabase.open(context, databaseName)
        try {
            val target = target().copy(batchUuid = ByteArray(16) { 3 })
            val session = session(db)
            val journal = TagWriteJournal(db)
            val before = read(target)
            val queued = session.prepare(target) {
                TagDiff.between(it.properties, mapOf("TITLE" to listOf("Written title"), "ALBUM" to listOf("Written album")))
            } as QueuedTagWrite.Ready
            assertThat(session.write(queued.id, target, consent = true)).isEqualTo(WriteBackResult.VERIFIED)
            assertThat(journal.forTrack(target.identityId).map { it.id }).containsExactly(queued.id)
            assertThat(journal.forBatch(checkNotNull(target.batchUuid)).map { it.id }).containsExactly(queued.id)
            ParcelFileDescriptor.open(original, ParcelFileDescriptor.MODE_READ_WRITE).use {
                assertThat(client.writeWorkingCopy(target.taggerTarget, it, mapOf("TITLE" to listOf("External title"))))
                    .isEqualTo(TaggerResult.Replied(true))
            }

            val undo = requireNotNull(session.prepareUndo(queued.id, target))
            assertThat(undo.conflicts).containsExactly("TITLE")
            assertThat(session.prepareUndo(queued.id, target)).isEqualTo(undo)
            val reversal = undo.queued as QueuedTagWrite.Ready
            assertThat(session.write(reversal.id, target, consent = true)).isEqualTo(WriteBackResult.VERIFIED)

            val after = read(target)
            assertThat(after.properties["TITLE"]).containsExactly("External title")
            assertThat(after.properties["ALBUM"]).isEqualTo(before.properties["ALBUM"])
            assertThat(journal.entry(queued.id)?.undoneAt).isNotNull()
            assertThat(journal.forTrack(target.identityId).map { it.id }).containsExactly(reversal.id, queued.id)
            assertThat(session.prepareUndo(queued.id, target)).isNull()

            val history = session.historyForTrack(target.identityId)
            assertThat(history.map { it.id }).containsExactly(reversal.id, queued.id)
            assertThat(history[0].undoOf).isEqualTo(queued.id)
            assertThat(history[0].changes["ALBUM"]?.after).isEqualTo(before.properties["ALBUM"].orEmpty())
            assertThat(history[0].conflicts).containsExactly("TITLE")
            assertThat(history[1].undoneAt).isNotNull()
        } finally {
            db.close()
        }
    }

    @Test
    fun aGroupWritesOnlyTheAvailableFilesAfterConsent() = runBlocking<Unit> {
        val target = target()
        val database = UserDatabase.open(context, databaseName)
        try {
            val queue = TagApplyQueue(database)
            val item = TagApplyItem(
                planId = "apply", fileId = 1, contentKey = target.contentKey, decisionId = checkNotNull(target.decisionId),
                volumeName = target.volume, relativePath = target.relativePath, displayName = target.displayName,
            )
            val unavailable = item.copy(fileId = 2, displayName = "missing.mp3")
            queue.save(listOf(item, unavailable))
            val playback = TagWriteGate()
            val work = TagApplyWork(queue, session(database), target = { target.takeIf { _ -> it.fileId == item.fileId } }, playback = playback) { _, _ ->
                { report -> TagDiff.between(report.properties, mapOf("TITLE" to listOf("One approved file"))) }
            }
            val originalBytes = original.readBytes()
            val group = work.nextGroup(item.planId)
            assertThat(group.files).isEqualTo(mapOf(item.fileId to target.uri))

            work.apply(group, consent = false)
            assertThat(original.readBytes()).isEqualTo(originalBytes)
            assertThat(queue.remaining(item.planId)).containsExactly(item, unavailable)

            playback.reservePlayback(target.uri.toString(), null)
            work.apply(group, consent = true)
            assertThat(original.readBytes()).isEqualTo(originalBytes)
            assertThat(queue.remaining(item.planId)).containsExactly(item, unavailable)

            val stop = CompletableDeferred<Unit>()
            val waiting = CompletableDeferred<Unit>()
            val paused = async {
                work.applyWhenAvailable(group, stop) { blocked ->
                    if (blocked.isNotEmpty()) waiting.complete(Unit)
                }
            }
            withTimeout(10_000) { waiting.await() }
            stop.complete(Unit)
            withTimeout(10_000) { paused.await() }
            assertThat(original.readBytes()).isEqualTo(originalBytes)
            assertThat(queue.remaining(item.planId)).containsExactly(item, unavailable)

            val resumed = async(start = CoroutineStart.UNDISPATCHED) { work.applyWhenAvailable(group) }
            try {
                delay(100)
                assertThat(resumed.isActive).isTrue()
                assertThat(original.readBytes()).isEqualTo(originalBytes)
                playback.reservePlayback(null, null)
                withTimeout(10_000) { resumed.await() }
            } finally {
                resumed.cancel()
            }
            assertThat(read(target).properties["TITLE"]).containsExactly("One approved file")
            assertThat(queue.remaining(item.planId)).containsExactly(unavailable)
            assertThat(queue.results(item.planId)).isEqualTo(mapOf("written" to 1, "queued" to 1))
        } finally {
            database.close()
        }
    }

    @Test
    fun theJournalUsesTheTagPassHashForAFileWithLegacyTags() = runBlocking<Unit> {
        loadLegacyFixture()
        val target = target()
        val database = UserDatabase.open(context, databaseName)
        try {
            val session = session(database)
            val prepared = queued(session, target)
            assertThat(session.write(prepared.id, target, consent = true)).isEqualTo(WriteBackResult.VERIFIED)
            val raw = TestFiles.open(original).use {
                val result = client.read(target.taggerTarget, it, original.name, markLegacy = true) as TaggerResult.Replied
                result.value.report.properties
            }

            assertThat(raw["ARTIST"]).isNotEqualTo(read(target).properties["ARTIST"])
            assertThat(TagWriteJournal(database).entry(prepared.id)?.tagHash).isEqualTo(tagPropertiesHash(raw))
        } finally {
            database.close()
        }
    }

    private fun loadLegacyFixture() {
        TestFiles.assets.open("tagging/legacy-id3v1.mp3").use { source ->
            original.outputStream().use { source.copyTo(it) }
        }
    }

    private suspend fun read(target: TagWriteTarget) = TestFiles.open(original).use {
        (client.read(target.taggerTarget, it, original.name) as TaggerResult.Replied).value.report
    }

    private suspend fun queued(session: TagWriteSession, target: TagWriteTarget) = session.prepare(target) {
        TagDiff.between(it.properties, mapOf("TITLE" to listOf("From the working copy")))
    } as QueuedTagWrite.Ready

    private fun backgroundAccess() = object : TagWriteAccess by access {
        override val backgroundApproval = "original approval"
        override fun openForBackgroundRead(file: Uri): ParcelFileDescriptor = TestFiles.open(original)
        override suspend fun openForBackgroundWrite(file: Uri): ParcelFileDescriptor =
            ParcelFileDescriptor.open(original, ParcelFileDescriptor.MODE_READ_WRITE)
        override suspend fun authorizeBackgroundWrite(file: Uri, journal: suspend () -> Unit, truncate: () -> Unit) {
            journal()
            truncate()
        }
        override suspend fun authorizeBackgroundVerification(file: Uri, action: suspend () -> Unit) = action()
    }

    private suspend fun queuedForBackground(
        writer: TagWriteSession,
        target: TagWriteTarget,
        database: UserDatabase,
        access: TagWriteAccess,
    ): QueuedTagWrite.Ready {
        val item = TagApplyItem(
            planId = "background", fileId = 1, contentKey = target.contentKey, decisionId = checkNotNull(target.decisionId),
            volumeName = target.volume, relativePath = target.relativePath, displayName = target.displayName,
        )
        TagApplyQueue(database).save(listOf(item))
        return writer.prepareForApply(target, item, Id3v1WritePolicy.UPDATE_IF_PRESENT, backgroundAccess = access) {
            TagDiff.between(it.properties, mapOf("TITLE" to listOf("From the background working copy")))
        } as QueuedTagWrite.Ready
    }

    private suspend fun target(): TagWriteTarget {
        val tagTarget = TagTarget.Outside(uri.toString(), original.length(), 1)
        val report = TestFiles.open(original).use {
            (client.read(tagTarget, it, original.name) as TaggerResult.Replied).value.report
        }
        return TagWriteTarget(
            uri, tagTarget, 7, 8, null, "external_primary", "Music/", original.name, checkNotNull(report.content).key,
        )
    }

    private fun session(database: UserDatabase, access: TagWriteAccess = this.access) = TagWriteSession(
        directory, client, TagWriteJournal(database), access, { TestFiles.open(original) }, { Long.MAX_VALUE },
    )
}

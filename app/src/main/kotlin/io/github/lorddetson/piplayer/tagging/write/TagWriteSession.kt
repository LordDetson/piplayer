package io.github.lorddetson.piplayer.tagging.write

import android.net.Uri
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import android.util.Log
import io.github.lorddetson.piplayer.library.identity.Hex
import io.github.lorddetson.piplayer.library.values.DecisionContent
import io.github.lorddetson.piplayer.library.values.TrackTags
import io.github.lorddetson.piplayer.nativelib.taglib.Id3v1WritePolicy
import io.github.lorddetson.piplayer.tagging.TagArtwork
import io.github.lorddetson.piplayer.tagging.TagReport
import io.github.lorddetson.piplayer.tagging.TagTarget
import io.github.lorddetson.piplayer.tagging.TaggerClient
import io.github.lorddetson.piplayer.tagging.TaggerResult
import io.github.lorddetson.piplayer.tagging.fingerprints
import io.github.lorddetson.piplayer.userdata.AppliedChangeEntity
import io.github.lorddetson.piplayer.userdata.FileReferences
import io.github.lorddetson.piplayer.userdata.TagApplyItem
import io.github.lorddetson.piplayer.userdata.TagBackupEntity
import io.github.lorddetson.piplayer.userdata.TagWriteJournal
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

internal data class TagWriteTarget(
    val uri: Uri,
    val taggerTarget: TagTarget,
    val identityId: Long,
    val decisionId: Long?,
    val batchUuid: ByteArray?,
    val volume: String,
    val relativePath: String,
    val displayName: String,
    val contentKey: String,
)

internal data class VerifiedTagRead(val stamp: Stamp, val report: TagReport)

internal sealed interface QueuedTagWrite {
    data class Ready(val id: Long) : QueuedTagWrite
    data class Skipped(val reason: PreparationFailure) : QueuedTagWrite
}

internal data class TagUndo(val queued: QueuedTagWrite, val conflicts: Set<String>)

internal data class TagWriteHistoryEntry(
    val id: Long,
    val displayName: String,
    val at: Long,
    val undoneAt: Long?,
    val undoOf: Long?,
    val changes: Map<String, TagChange>,
    val conflicts: Set<String>,
    val coverChange: TagChange? = null,
    val legacyId3Change: LegacyId3Change? = null,
)

internal class TagWriteSession(
    private val directory: File,
    private val tagger: TaggerClient,
    private val journal: TagWriteJournal,
    private val access: TagWriteAccess,
    private val openForRead: (Uri) -> ParcelFileDescriptor,
    availableBytes: (File) -> Long,
    private val onLibraryWrite: (suspend (Long, TagWriteTarget, VerifiedTagRead) -> Unit)? = null,
) {
    private val copies = File(directory, "copies")
    private val snapshots = File(directory, "snapshots")
    private val preparation = TagWritePreparation(copies, tagger, availableBytes)
    private val writing = Mutex()

    suspend fun abandonPending(id: Long) = writing.withLock {
        withContext(Dispatchers.IO) {
            val entry = journal.entry(id) ?: return@withContext
            if (journal.abandonPending(id)) {
                val copy = File(copies, entry.copyPath)
                if (copy.canonicalFile.parentFile == copies.canonicalFile) copy.delete()
            }
        }
    }

    suspend fun historyForTrack(identityId: Long): List<TagWriteHistoryEntry> = withContext(Dispatchers.IO) {
        history(journal.forTrack(identityId))
    }

    suspend fun historyForBatch(batchUuid: ByteArray): List<TagWriteHistoryEntry> = withContext(Dispatchers.IO) {
        history(journal.forBatch(batchUuid))
    }

    suspend fun undoableForBatch(batchUuid: ByteArray): List<AppliedChangeEntity> = withContext(Dispatchers.IO) {
        journal.forBatch(batchUuid).filter { entry ->
            entry.undoneAt == null && TagWriteRecord.decode(entry.diff)?.let { it.undoOf == null } == true
        }
    }

    private fun history(entries: List<AppliedChangeEntity>): List<TagWriteHistoryEntry> =
        entries.mapNotNull { entry ->
            val record = TagWriteRecord.decode(entry.diff) ?: return@mapNotNull null
            TagWriteHistoryEntry(
                entry.id, entry.displayName, entry.verifiedAt ?: entry.createdAt, entry.undoneAt,
                record.undoOf, record.changes, record.conflicts, record.coverChange, record.legacyId3Change,
            )
        }

    suspend fun prepareUndo(id: Long, target: TagWriteTarget): TagUndo? = writing.withLock {
        val original = undoable(id, target) ?: return@withLock null
        val record = TagWriteRecord.decode(original.diff) ?: return@withLock null
        for (pending in journal.resumableForTrack(target.identityId)) {
            if (!pending.matches(target)) continue
            val reversal = TagWriteRecord.decode(pending.diff) ?: continue
            if (reversal.undoOf == id) return@withLock TagUndo(QueuedTagWrite.Ready(pending.id), reversal.conflicts)
        }
        val coverChange = record.coverChange
        val savedCovers = if (coverChange != null) readCoverSnapshot(journal.backup(original.backupId)) else null
        var conflicts = emptySet<String>()
        val queued = prepare(
            target, undoOf = id, item = null, inspectFrontCovers = coverChange != null,
            id3v1Policy = Id3v1WritePolicy.LEAVE_UNTOUCHED,
            verifyId3v2 = record.id3v2Changes != null,
        ) { report ->
            var selected = if (record.id3v2Changes != null) {
                TagDiff.undo(checkNotNull(report.mpegId3v2Properties), record.id3v2Changes)
            } else {
                TagDiff.undo(report.properties, record.changes)
            }
            record.legacyId3Change?.let { change ->
                selected = if (report.legacyId3?.rawTag == change.after) {
                    selected.copy(restoreId3v1 = change.before.orEmpty())
                } else {
                    selected.copy(conflicts = selected.conflicts + LEGACY_ID3V1)
                }
            }
            if (coverChange != null) {
                selected = if (savedCovers != null && savedCovers.fingerprints() == coverChange.before &&
                    report.frontCovers?.fingerprints() == coverChange.after
                ) selected.copy(frontCovers = savedCovers) else selected.copy(conflicts = selected.conflicts + FRONT_COVER)
            }
            selected.also { conflicts = it.conflicts }
        }
        TagUndo(queued, conflicts)
    }

    suspend fun prepare(
        target: TagWriteTarget,
        inspectFrontCovers: Boolean = false,
        id3v1Policy: Id3v1WritePolicy = Id3v1WritePolicy.UPDATE_IF_PRESENT,
        diff: (TagReport) -> TagDiff?,
    ): QueuedTagWrite =
        prepare(target, undoOf = null, item = null, inspectFrontCovers, id3v1Policy, diff = diff)

    suspend fun prepareForApply(
        target: TagWriteTarget,
        item: TagApplyItem,
        id3v1Policy: Id3v1WritePolicy,
        diff: (TagReport) -> TagDiff,
    ): QueuedTagWrite = prepareForApply(target, item, id3v1Policy, backgroundAccess = null, diff)

    suspend fun prepareForApply(
        target: TagWriteTarget,
        item: TagApplyItem,
        id3v1Policy: Id3v1WritePolicy,
        backgroundAccess: TagWriteAccess?,
        diff: (TagReport) -> TagDiff,
    ): QueuedTagWrite =
        prepare(target, undoOf = null, item, id3v1Policy = id3v1Policy, backgroundAccess = backgroundAccess, diff = diff)

    private suspend fun prepare(
        target: TagWriteTarget,
        undoOf: Long?,
        item: TagApplyItem?,
        inspectFrontCovers: Boolean = false,
        id3v1Policy: Id3v1WritePolicy = Id3v1WritePolicy.UPDATE_IF_PRESENT,
        verifyId3v2: Boolean = false,
        backgroundAccess: TagWriteAccess? = null,
        diff: (TagReport) -> TagDiff?,
    ): QueuedTagWrite = withContext(Dispatchers.IO) {
        val backgroundApproval = backgroundAccess?.let {
            it.backgroundApproval?.takeIf(String::isNotBlank) ?: throw SecurityException("No background write approval")
        }
        val result = preparation.prepare(
            target.taggerTarget, { openOriginal(target.uri, backgroundAccess) }, target.displayName, target.contentKey,
            inspectFrontCovers, id3v1Policy, verifyId3v2, diff,
        )
        if (result is PreparationFailure) return@withContext QueuedTagWrite.Skipped(result)
        val copy = result as PreparedTagCopy
        val snapshot = File(snapshots, copy.file.nameWithoutExtension + ".json")
        val artworkSnapshot = copy.coverChange?.let { File(snapshots, copy.file.nameWithoutExtension + "-covers.json") }
        var journaled = false
        try {
            if (!snapshots.isDirectory && !snapshots.mkdirs()) throw IOException("Could not create the tag snapshot directory")
            snapshot.outputStream().use {
                it.write(Json.encodeToString(copy.before.properties).toByteArray())
                it.fd.sync()
            }
            artworkSnapshot?.outputStream()?.use {
                it.write(Json.encodeToString(checkNotNull(copy.before.frontCovers)).encodeToByteArray())
                it.fd.sync()
            }
            val at = System.currentTimeMillis()
            val backup = TagBackupEntity(
                identityId = target.identityId, volumeName = target.volume, relativePath = target.relativePath,
                displayName = target.displayName, createdAt = at, tagsPath = "snapshots/${snapshot.name}",
                tagsHash = sha256(snapshot), coverPath = artworkSnapshot?.let { "snapshots/${it.name}" },
                coverHash = artworkSnapshot?.let(::sha256), id3Version = copy.before.id3Version,
            )
            val entry = AppliedChangeEntity(
                identityId = target.identityId, decisionId = target.decisionId, batchUuid = target.batchUuid,
                backupId = 0, volumeName = target.volume, relativePath = target.relativePath,
                displayName = target.displayName, state = "pending", copyPath = copy.file.name,
                copySize = copy.file.length(), copySha256 = copy.sha256, expectedContentKey = Hex.bytes(target.contentKey),
                tagHash = copy.tagHash,
                diff = TagWriteRecord(
                    copy.originalSha256, copy.originalDevice, copy.originalInode, copy.diff.changes, undoOf, copy.diff.conflicts,
                    markedTagHash = true,
                    coverChange = copy.coverChange,
                    legacyId3Change = copy.legacyId3Change,
                    id3v2Changes = copy.id3v2Changes,
                    writtenPartHashes = writtenPartHashes(copy),
                    background = backgroundAccess != null,
                    backgroundApproval = backgroundApproval,
                ).encode(),
                createdAt = at,
            )
            val id = withContext(NonCancellable) {
                val written = if (item == null) journal.prepare(backup, entry) else journal.prepareForApply(backup, entry, item)
                journaled = written != null
                written
            }
            if (id == null) QueuedTagWrite.Skipped(PreparationFailure.QUEUE_CHANGED) else QueuedTagWrite.Ready(id)
        } catch (_: IOException) {
            QueuedTagWrite.Skipped(PreparationFailure.UNVERIFIED)
        } finally {
            if (!journaled) {
                snapshot.delete()
                artworkSnapshot?.delete()
                copy.file.delete()
            }
        }
    }

    private fun writtenPartHashes(copy: PreparedTagCopy): Map<Int, Int> {
        val before = DecisionContent.ofTags(TrackTags.from(copy.before.properties))
        val after = DecisionContent.ofTags(TrackTags.from(copy.after.properties))
        return buildMap {
            for ((part, value) in after) {
                if (before[part] != value) put(part.code, FileReferences.hash(value))
            }
        }
    }

    private suspend fun readCoverSnapshot(backup: TagBackupEntity?): List<TagArtwork>? = withContext(Dispatchers.IO) {
        val path = backup?.coverPath ?: return@withContext null
        val hash = backup.coverHash ?: return@withContext null
        try {
            val file = File(directory, path).canonicalFile
            if (file.parentFile != snapshots.canonicalFile || !MessageDigest.isEqual(hash, sha256(file))) return@withContext null
            Json.decodeFromString<List<TagArtwork>>(file.readText())
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    suspend fun write(
        id: Long,
        target: TagWriteTarget,
        consent: Boolean,
        backgroundAccess: TagWriteAccess? = null,
    ): WriteBackResult = writing.withLock {
        withContext(Dispatchers.IO) {
            if (!consent) return@withContext WriteBackResult.NEEDS_CONSENT
            val entry = journal.entry(id) ?: return@withContext WriteBackResult.JOURNAL_CHANGED
            if (!entry.matches(target)) return@withContext WriteBackResult.SOURCE_CHANGED
            val copy = File(copies, entry.copyPath)
            try {
                val record = TagWriteRecord.decode(entry.diff) ?: return@withContext WriteBackResult.INVALID_COPY
                if (record.background != (backgroundAccess != null)) return@withContext WriteBackResult.NEEDS_CONSENT
                if (record.background && (record.backgroundApproval.isNullOrBlank() ||
                        record.backgroundApproval != backgroundAccess?.backgroundApproval)
                ) return@withContext WriteBackResult.NEEDS_CONSENT
                if (entry.state == "verified") return@withContext WriteBackResult.VERIFIED
                if (record.background && entry.state !in BACKGROUND_WRITE_STATES) return@withContext WriteBackResult.JOURNAL_CHANGED
                if (copy.canonicalFile.parentFile != copies.canonicalFile) return@withContext WriteBackResult.INVALID_COPY
                if (record.undoOf != null && undoable(record.undoOf, target) == null) {
                    return@withContext WriteBackResult.JOURNAL_CHANGED
                }
                var recovering = entry.state != "pending"
                val recoverCompleted = record.background && recovering
                var restoreFailedState = recoverCompleted && entry.state == "failed"
                var verifiedRead: VerifiedTagRead? = null
                val refreshLibrary = onLibraryWrite != null && target.taggerTarget is TagTarget.LibraryFile
                TagWriteBack(
                    journal = object : TagWriteBack.Journal {
                        // Keep the background entry recoverable until both final transitions can run under live approval.
                        override suspend fun streamed(): Boolean = backgroundAccess != null || markStreamed()

                        private suspend fun markStreamed(): Boolean {
                            if (restoreFailedState) {
                                if (!journal.beginStreaming(id)) return false
                                restoreFailedState = false
                            }
                            return journal.streamed(id)
                        }

                        override suspend fun verified(stamp: Stamp) = finishAuthorized {
                            journal.verified(
                                id, stamp.size, stamp.modifiedMs, System.currentTimeMillis(), record.undoOf, record.writtenPartHashes,
                                refreshLibrary = refreshLibrary,
                            )
                        }

                        override suspend fun failed() = finishAuthorized { journal.failed(id) }

                        private suspend fun finishAuthorized(action: suspend () -> Boolean): Boolean {
                            if (backgroundAccess == null) return action()
                            var committed = false
                            backgroundAccess.authorizeBackgroundVerification(target.uri) {
                                if (!markStreamed() || !action()) throw JournalChanged()
                                committed = true
                            }
                            return committed
                        }
                    },
                    stream = {
                        if (backgroundAccess == null) {
                            if (!sourceCanBeReplaced(target, record, copy, recovering)) throw SourceChanged()
                            if (!journal.beginStreaming(id)) throw JournalChanged()
                            ParcelFileDescriptor.AutoCloseOutputStream(access.openForWrite(target.uri)).use { output ->
                                copy.inputStream().use { it.copyTo(output) }
                                output.fd.sync()
                            }
                        } else {
                            streamToBackground(id, target.uri, record, copy, recovering, backgroundAccess)
                            restoreFailedState = false
                        }
                        recovering = true
                    },
                    verify = { verifyOriginal(target, entry, record, backgroundAccess).also { verifiedRead = it }?.stamp },
                ).run(copy, entry.copySize, entry.copySha256, consent, recoverCompleted).also { result ->
                    if (result == WriteBackResult.VERIFIED) {
                        if (refreshLibrary) {
                            try {
                                checkNotNull(onLibraryWrite).invoke(id, target, checkNotNull(verifiedRead))
                            } catch (error: CancellationException) {
                                throw error
                            } catch (error: Exception) {
                                Log.w("TagWriteSession", "The verified write is waiting for a library refresh", error)
                            }
                        }
                        (backgroundAccess ?: access).onVerified(target.uri)
                    }
                }
            } catch (_: SourceChanged) {
                WriteBackResult.SOURCE_CHANGED
            } catch (_: JournalChanged) {
                WriteBackResult.JOURNAL_CHANGED
            } catch (_: SecurityException) {
                WriteBackResult.NEEDS_CONSENT
            } catch (_: IOException) {
                // The original may be partial. Keep the working copy and journal for explicit recovery.
                WriteBackResult.INTERRUPTED
            }
        }
    }

    private fun openOriginal(uri: Uri, backgroundAccess: TagWriteAccess?): ParcelFileDescriptor =
        backgroundAccess?.openForBackgroundRead(uri) ?: openForRead(uri)

    private suspend fun streamToBackground(
        id: Long,
        uri: Uri,
        record: TagWriteRecord,
        copy: File,
        recovering: Boolean,
        access: TagWriteAccess,
    ) = access.openForBackgroundWrite(uri).use { descriptor ->
        val before = stat(descriptor)
        fun matchesIdentity(info: StructStat) = access.matchesBackgroundFile(uri, record.originalDevice, record.originalInode, info)
        if (!OsConstants.S_ISREG(before.st_mode) || !matchesIdentity(before) || before.st_nlink == 0L) throw SourceChanged()

        val fd = descriptor.fileDescriptor
        var markedStreaming = false
        var truncateAttempted = false
        try {
            Os.lseek(fd, 0, OsConstants.SEEK_SET)
            // These streams borrow the descriptor. The ParcelFileDescriptor owns it for the whole write.
            FileInputStream(fd).use { input ->
                if (!MessageDigest.isEqual(sha256(input), record.originalSha256)) {
                    if (!recovering || before.st_size >= copy.length()) throw SourceChanged()
                    Os.lseek(fd, 0, OsConstants.SEEK_SET)
                    val prefix = copy.inputStream().use { expected ->
                        isPrefix(DataInputStream(input), DataInputStream(expected), before.st_size)
                    }
                    if (!prefix) throw SourceChanged()
                }
            }
            Os.lseek(fd, 0, OsConstants.SEEK_SET)
            val writeContext = currentCoroutineContext()
            access.authorizeBackgroundWrite(
                uri,
                journal = {
                    writeContext.ensureActive()
                    if (!before.sameSnapshot(stat(descriptor))) throw SourceChanged()
                    withContext(NonCancellable) {
                        if (!journal.beginStreaming(id)) throw JournalChanged()
                        markedStreaming = true
                    }
                },
                truncate = {
                    writeContext.ensureActive()
                    val live = stat(descriptor)
                    if (!before.sameSnapshot(live) || !matchesIdentity(live)) throw SourceChanged()
                    truncateAttempted = true
                    Os.ftruncate(fd, 0)
                },
            )
            if (!truncateAttempted) throw SecurityException("The selected file was not authorized for truncation")
            FileOutputStream(fd).use { output ->
                copy.inputStream().use { it.copyTo(output) }
                output.fd.sync()
            }
        } catch (error: ErrnoException) {
            throw IOException(error)
        } finally {
            if (!recovering && markedStreaming && !truncateAttempted) {
                try {
                    withContext(NonCancellable) { journal.restorePendingBeforeTruncate(id) }
                } catch (error: Exception) {
                    Log.w("TagWriteSession", "The untouched file keeps its streaming journal marker", error)
                }
            }
        }
    }

    private fun sourceCanBeReplaced(target: TagWriteTarget, record: TagWriteRecord, copy: File, recovering: Boolean): Boolean {
        val first = openForRead(target.uri)
        val unchanged = ParcelFileDescriptor.AutoCloseInputStream(first).use { input ->
            if (!stat(first).sameFile(record)) return false
            MessageDigest.isEqual(sha256(input), record.originalSha256)
        }
        if (unchanged) return true
        if (!recovering) return false

        // If an earlier stream stopped after truncation, the bytes on disk are a prefix of the verified copy.
        val original = openForRead(target.uri)
        return ParcelFileDescriptor.AutoCloseInputStream(original).use { input ->
            val info = stat(original)
            info.sameFile(record) && info.st_size <= copy.length() && copy.inputStream().use { expected ->
                isPrefix(DataInputStream(input), DataInputStream(expected), info.st_size)
            }
        }
    }

    private suspend fun verifyOriginal(
        target: TagWriteTarget,
        entry: AppliedChangeEntity,
        record: TagWriteRecord,
        backgroundAccess: TagWriteAccess?,
    ): VerifiedTagRead? {
        val descriptor = openOriginal(target.uri, backgroundAccess)
        return ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
            val info = stat(descriptor)
            if (record.background && (!OsConstants.S_ISREG(info.st_mode) || info.st_nlink == 0L)) return null
            val sameFile = backgroundAccess?.matchesBackgroundFile(target.uri, record.originalDevice, record.originalInode, info)
                ?: info.sameFile(record)
            if (!sameFile || info.st_size != entry.copySize) return null
            if (!MessageDigest.isEqual(sha256(input), entry.copySha256)) return null
            val result = tagger.read(
                target.taggerTarget, descriptor, target.displayName, markLegacy = record.markedTagHash, background = true,
            ) as? TaggerResult.Replied
            val report = result?.value?.report
            if (report == null || report.error != null || report.content?.key != target.contentKey ||
                !MessageDigest.isEqual(tagPropertiesHash(report.properties), entry.tagHash)
            ) {
                // The verified copy is already installed. Leave it intact if the tagger cannot verify it now.
                if (record.background) throw IOException("Could not verify the installed tags")
                return null
            }
            if (record.background && !info.sameSnapshot(stat(descriptor))) throw SourceChanged()
            if (record.background) descriptor.fileDescriptor.sync()
            verifiedRead(descriptor, info, report)
        }
    }

    /** Recovery only reads the current file. It does not need the old write grant or rewrite its bytes. */
    suspend fun readForLibrary(target: TagWriteTarget): VerifiedTagRead? = withContext(Dispatchers.IO) {
        openForRead(target.uri).use { descriptor ->
            val info = stat(descriptor)
            val result = tagger.read(target.taggerTarget, descriptor, target.displayName, markLegacy = true, background = true)
            val report = (result as? TaggerResult.Replied)?.value?.report ?: return@use null
            if (report.error != null || report.content?.key != target.contentKey) return@use null
            verifiedRead(descriptor, info, report)
        }
    }

    private fun verifiedRead(descriptor: ParcelFileDescriptor, before: StructStat, report: TagReport): VerifiedTagRead? {
        val after = stat(descriptor)
        if (after.st_dev != before.st_dev || after.st_ino != before.st_ino || after.st_size != before.st_size ||
            after.st_mtim.tv_sec != before.st_mtim.tv_sec || after.st_mtim.tv_nsec != before.st_mtim.tv_nsec
        ) return null
        val stamp = Stamp(after.st_size, after.st_mtim.tv_sec * 1_000 + after.st_mtim.tv_nsec / 1_000_000)
        return VerifiedTagRead(stamp, report)
    }

    private class SourceChanged : IOException()
    private class JournalChanged : IOException()

    private fun stat(descriptor: ParcelFileDescriptor): StructStat = try {
        Os.fstat(descriptor.fileDescriptor)
    } catch (error: ErrnoException) {
        throw IOException(error)
    }

    private fun StructStat.sameFile(record: TagWriteRecord): Boolean =
        st_dev == record.originalDevice && st_ino == record.originalInode

    private fun StructStat.sameSnapshot(other: StructStat): Boolean =
        st_dev == other.st_dev && st_ino == other.st_ino && st_mode == other.st_mode &&
            st_nlink == other.st_nlink && st_size == other.st_size &&
            st_mtim.tv_sec == other.st_mtim.tv_sec && st_mtim.tv_nsec == other.st_mtim.tv_nsec &&
            st_ctim.tv_sec == other.st_ctim.tv_sec && st_ctim.tv_nsec == other.st_ctim.tv_nsec

    private fun AppliedChangeEntity.matches(target: TagWriteTarget): Boolean =
        identityId == target.identityId && volumeName == target.volume && relativePath == target.relativePath &&
            displayName == target.displayName && expectedContentKey.contentEquals(Hex.bytes(target.contentKey))

    private suspend fun undoable(id: Long, target: TagWriteTarget): AppliedChangeEntity? =
        journal.entry(id)?.takeIf { it.state == "verified" && it.undoneAt == null && it.matches(target) }

    private fun isPrefix(original: DataInputStream, expected: DataInputStream, size: Long): Boolean {
        val observedBytes = ByteArray(DEFAULT_BUFFER_SIZE)
        val expectedBytes = ByteArray(DEFAULT_BUFFER_SIZE)
        var left = size
        while (left > 0) {
            val count = minOf(left, observedBytes.size.toLong()).toInt()
            original.readFully(observedBytes, 0, count)
            expected.readFully(expectedBytes, 0, count)
            for (index in 0 until count) if (observedBytes[index] != expectedBytes[index]) return false
            left -= count
        }
        return original.read() == -1
    }

}

internal const val FRONT_COVER = "Front Cover"
internal const val LEGACY_ID3V1 = "ID3v1"
private val BACKGROUND_WRITE_STATES = setOf("pending", "streaming", "streamed", "failed")

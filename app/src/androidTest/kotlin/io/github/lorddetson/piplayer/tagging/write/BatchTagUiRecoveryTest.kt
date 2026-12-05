package io.github.lorddetson.piplayer.tagging.write

import android.content.ContentUris
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.MediaStore
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.lorddetson.piplayer.PiPlayerApplication
import io.github.lorddetson.piplayer.TestFiles
import io.github.lorddetson.piplayer.library.Library
import io.github.lorddetson.piplayer.library.db.BatchEntity
import io.github.lorddetson.piplayer.library.db.BatchFileEntity
import io.github.lorddetson.piplayer.library.identity.Hex
import io.github.lorddetson.piplayer.library.tagpass.DurationSource
import io.github.lorddetson.piplayer.library.values.DecidedField
import io.github.lorddetson.piplayer.library.values.DecisionKind
import io.github.lorddetson.piplayer.settings.ProtectedField
import io.github.lorddetson.piplayer.tagging.TagReadGuard
import io.github.lorddetson.piplayer.tagging.TagTarget
import io.github.lorddetson.piplayer.tagging.TaggerResult
import io.github.lorddetson.piplayer.tagging.TaggerTesting
import io.github.lorddetson.piplayer.userdata.DecisionCodec
import io.github.lorddetson.piplayer.userdata.DecisionEntity
import io.github.lorddetson.piplayer.userdata.TrackIdentityEntity
import io.github.lorddetson.piplayer.userdata.TrackMetadataEntity
import io.github.lorddetson.piplayer.userdata.UserData
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.assertj.core.api.Assertions.assertThat
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The host supplies indexed, shell-owned fixtures. Grant dialogs are accepted from the real app UI. */
@RunWith(AndroidJUnit4::class)
class BatchTagUiRecoveryTest {
    private val context = TestFiles.targetContext

    @Test
    fun preparesOrChecksTheSystemConsentFixture() = runBlocking<Unit> {
        val arguments = InstrumentationRegistry.getArguments()
        val phase = arguments.getString("batchUiPhase")
        assumeTrue(phase in setOf("seed", "review", "check", "applyRecovery"))
        check(Build.HARDWARE == "ranchu") { "This fixture uses the app's databases on a test emulator" }
        val run = requireNotNull(arguments.getString("batchUiRun"))
        require(run.matches(Regex("[a-z0-9]{8,32}")))
        val volume = arguments.getString("batchUiVolume") ?: MediaStore.VOLUME_EXTERNAL_PRIMARY
        val fileCount = arguments.getString("batchUiFileCount")?.toInt() ?: FILE_COUNT
        require(fileCount in 1..FILE_COUNT)
        val expectedWritten = arguments.getString("batchUiWritten")?.toInt() ?: fileCount
        require(expectedWritten in 0..fileCount)
        val expectedReady = arguments.getString("batchUiReady")?.toInt() ?: fileCount
        require(expectedReady in 0..fileCount)
        val batch = UUID.nameUUIDFromBytes("batch-ui-$run".toByteArray()).toString()
        val folder = "Music/PiPlayer-Ui-Recovery-$run/"
        val title = "PiPlayer recovered $run"
        val app = context.applicationContext as PiPlayerApplication
        val writer = app.batchTagWriter
        if (phase == "seed") {
            check(Library.mayRead(context))
            Library.sync(context).sync()
            val database = Library.database(context)
            val files = database.library().files().filter {
                it.volumeName == volume && it.relativePath == folder
            }.sortedBy { it.displayName }
            assertThat(files).hasSize(fileCount)
            assertThat(database.batches().batch(batch)).isNull()
            val first = files.first()
            val collection = MediaStore.Audio.Media.getContentUri(first.volumeName)
            val client = TaggerTesting.client(database, TagReadGuard.DEFAULT_TIMEOUT)
            val content = try {
                val uri = ContentUris.withAppendedId(collection, first.mediaStoreId)
                checkNotNull(context.contentResolver.openFileDescriptor(uri, "r")).use { descriptor ->
                    val target = TagTarget.Outside(uri.toString(), descriptor.statSize, 0)
                    val read = client.read(target, descriptor, first.displayName) as TaggerResult.Replied
                    checkNotNull(read.value.report.content)
                }
            } finally {
                client.close()
            }
            val user = UserData.database(context)
            val key = Hex.bytes(content.key)
            val existing = user.identities().idOfKey(key)?.let { user.identities().identity(it) }
            check(existing == null || existing.hintRelativePath == folder) { "Use audio bytes unique to this fixture run" }
            val at = System.currentTimeMillis()
            val identity = existing?.id ?: user.identities().add(TrackIdentityEntity(
                contentKey = key, durationMs = null, recordingMbid = null,
                hintVolumeName = first.volumeName, hintRelativePath = folder, hintDisplayName = first.displayName,
                hintSize = first.size, createdAt = at, missingSince = null,
            ))
            val decision = user.decisions().add(DecisionEntity(
                identityId = identity, batchUuid = Hex.mbidBytes(batch), kind = DecisionKind.APPLY.code,
                fields = DecisionCodec.bits(setOf(ProtectedField.TITLE)), createdAt = at,
            ))
            user.decisions().addMetadata(listOf(TrackMetadataEntity(decision, DecidedField.TITLE.code, title.toByteArray())))
            for (file in files) database.library().setContent(file.id, content.key, 2_000, DurationSource.HEADER)
            database.batches().save(BatchEntity(batch, at, BatchEntity.SOURCE_FOLDER, BatchEntity.STATUS_DONE))
            database.batches().addFiles(files.mapIndexed { position, row -> BatchFileEntity(batch, position, row.id) })
            val group = writer.nextGroup(batch)
            assertThat(group.files).hasSize(fileCount)
            assertThat(withContext(Dispatchers.IO) { writer.request(group) }).isNotNull()
            Log.i(LOG_TAG, "seeded $batch with $fileCount files requiring system consent")
        } else if (phase == "review") {
            val indexed = Library.database(context).library().files().filter { it.volumeName == volume && it.relativePath == folder }
            assertThat(indexed).hasSize(fileCount)
            val aliases = indexed.flatMap { file ->
                listOf(
                    MediaStore.Audio.Media.getContentUri(volume), MediaStore.Files.getContentUri(volume),
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL),
                ).map { ContentUris.withAppendedId(it, file.mediaStoreId) }
            }.distinct()
            fun writePermission(uri: Uri) = context.checkUriPermission(uri, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            val before = aliases.associateWith(::writePermission)
            val review = writer.reviewBackground(batch)
            assertThat(review.files).hasSize(expectedReady)
            assertThat(review.unavailable).isEqualTo(fileCount - expectedReady)
            assertThat(review.files).allMatch { it.volume == volume && it.path == folder }
            assertThat(aliases.associateWith(::writePermission)).isEqualTo(before)
            Log.i(LOG_TAG, "reviewed $batch: $expectedReady of $fileCount files ready, MediaStore permissions unchanged")
        } else if (phase == "applyRecovery") {
            val background = app.backgroundTagApply
            val prior = background.observe(batch).first()
            val review = writer.reviewBackground(batch, BackgroundTagReviewMode.RECOVERY)
            assertThat(review.unavailable).isZero()
            assertThat(review.files).hasSize(expectedReady)
            assertThat(background.start(review)).isTrue()
            val finished = withTimeout(90_000) {
                background.observe(batch).first { record ->
                    record != null && record.id != prior?.id && record.state != BackgroundTagRunState.ACTIVE
                }
            }
            val completed = requireNotNull(finished)
            assertThat(completed.state).isEqualTo(BackgroundTagRunState.FINISHED)
            assertThat(completed.settled).isEqualTo(expectedWritten)
            assertThat(completed.unavailable).isZero()
        } else {
            val result = writer.results(batch)
            val expectedResults = buildMap {
                if (expectedWritten > 0) put("written", expectedWritten)
                if (expectedWritten < fileCount) put("queued", fileCount - expectedWritten)
            }
            assertThat(result).isEqualTo(expectedResults)
            val history = writer.historyForBatch(batch)
            assertThat(history).hasSize(expectedWritten)
            assertThat(history).allMatch { it.changes["TITLE"]?.after == listOf(title) }
            val database = Library.database(context)
            val files = database.library().files().filter { it.volumeName == volume && it.relativePath == folder }
            assertThat(files).hasSize(fileCount)
            val client = TaggerTesting.client(database, TagReadGuard.DEFAULT_TIMEOUT)
            try {
                var matchingTitles = 0
                for (file in files) {
                    val uri = ContentUris.withAppendedId(MediaStore.Audio.Media.getContentUri(volume), file.mediaStoreId)
                    checkNotNull(context.contentResolver.openFileDescriptor(uri, "r")).use { descriptor ->
                        val target = TagTarget.Outside(uri.toString(), descriptor.statSize, 0)
                        val report = (client.read(target, descriptor, file.displayName) as TaggerResult.Replied).value.report
                        assertThat(report.error).isNull()
                        assertThat(report.content?.key).isEqualTo(file.contentKey)
                        if (report.properties["TITLE"] == listOf(title)) matchingTitles++
                    }
                }
                assertThat(matchingTitles).isEqualTo(expectedWritten)
            } finally {
                client.close()
            }
            Log.i(LOG_TAG, "verified $expectedWritten of $fileCount files in $batch")
        }
    }

    private companion object {
        const val FILE_COUNT = 500
        const val LOG_TAG = "BatchTagUiRecovery"
    }
}

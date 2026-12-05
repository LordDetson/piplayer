package io.github.lorddetson.piplayer.playback

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.CancellationSignal
import android.provider.DocumentsContract
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lorddetson.piplayer.TestFiles
import io.github.lorddetson.piplayer.playback.lyrics.LyricsFolderCleanupWarning
import io.github.lorddetson.piplayer.playback.lyrics.LyricsFolderDocuments
import io.github.lorddetson.piplayer.playback.lyrics.LyricsFolderGrants
import io.github.lorddetson.piplayer.playback.lyrics.LyricsFolderWriteStatus
import io.github.lorddetson.piplayer.ui.settings.FolderWritePicker
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LyricsFolderWriteTest {
    private val path = "Music/PiPlayerTest-${UUID.randomUUID()}"
    private val uri = treeUri("ABCD-1234:$path")
    private val selection = checkNotNull(LyricsFolderGrants.localTree(uri))
    private val file = TestSettings(uri)
    private val documents = TestDocuments(uri)
    private val folders = LyricsFolderGrants(TestFiles.targetContext, file, documents)

    @After
    fun cleanUp() = runBlocking<Unit> {
        file.fail = false
        folders.trees().forEach { folders.remove(it) }
    }

    @Test
    fun legacyReadSelectionNeedsExplicitWriteAccessAndCheckingItDoesNotCreateAnything() = runBlocking<Unit> {
        assertThat(status()).isEqualTo(LyricsFolderWriteStatus.GrantRequired)
        assertThat(folders.hasPersistedRead(selection)).isTrue()
        folders.checkWrite(selection)
        assertThat(documents.created).isEmpty()
    }

    @Test
    fun backgroundOwnershipNeedsLiveModesAndTheSameGenerationAfterReopening() = runBlocking<Unit> {
        documents.modes[uri.toString()] = READ or WRITE
        assertThat(folders.writableTrees()).isEmpty()
        assertThat(folders.grantWrite(uri, OFFERED, uri)).isTrue()
        val first = requireNotNull(folders.writableGrants()[selection])
        val reopened = LyricsFolderGrants(TestFiles.targetContext, file, documents)
        assertThat(reopened.writableTrees()).containsExactly(selection)
        assertThat(reopened.withWriteGrant(selection, first) { "same" }).isEqualTo("same")
        assertThat(documents.created).isEmpty()

        documents.modes[uri.toString()] = READ
        assertThat(reopened.withWriteGrant<String>(selection, first) { error("No live write grant") }).isNull()
        assertThat(reopened.grantWrite(uri, OFFERED, uri)).isTrue()
        assertThat(reopened.writableGrants()[selection]).isNotEqualTo(first)
        assertThat(reopened.withWriteGrant<String>(selection, first) { error("Stale generation") }).isNull()
    }

    @Test
    fun wrongPathsOrVolumesMissingFlagsAndDeniedTakeKeepTheOldReadGrant() = runBlocking<Unit> {
        val child = DocumentsContract.buildDocumentUriUsingTree(uri, selection.documentId)
        for (invalid in listOf(treeUri("ABCD-1234:$path/Nested"), treeUri("1234-ABCD:$path"), child)) {
            assertThat(folders.grantWrite(invalid, OFFERED, uri)).isFalse()
        }
        assertThat(folders.grantWrite(uri, OFFERED, treeUri("abcd-1234:$path"))).isFalse()
        assertThat(folders.grantWrite(uri, READ or PERSIST, uri)).isFalse()
        assertThat(folders.grantWrite(uri, WRITE, uri)).isFalse()
        assertThat(documents.takes).isEmpty()
        documents.offered = READ
        assertThat(folders.grantWrite(uri, OFFERED, uri)).isFalse()
        assertOnlyOldRead()
    }

    @Test
    fun theWritePickerReturnsTheActualPermissionFlagsAndIgnoresCancellation() {
        val picker = FolderWritePicker()
        val initial = DocumentsContract.buildDocumentUriUsingTree(uri, selection.documentId)
        val request = picker.createIntent(TestFiles.targetContext, initial)
        assertThat(request.action).isEqualTo(Intent.ACTION_OPEN_DOCUMENT_TREE)
        assertThat(request.flags and OFFERED).isEqualTo(OFFERED)
        val data = Intent().setData(uri).addFlags(READ or PERSIST)
        val pick = checkNotNull(picker.parseResult(Activity.RESULT_OK, data))
        assertThat(pick.uri).isEqualTo(uri)
        assertThat(pick.flags).isEqualTo(READ or PERSIST)
        assertThat(picker.parseResult(Activity.RESULT_CANCELED, data)).isNull()
        assertThat(picker.parseResult(Activity.RESULT_OK, Intent())).isNull()
    }

    @Test
    fun androidMustActuallyHoldWriteAndASettingsFailureReleasesOnlyNewlyTakenModes() = runBlocking<Unit> {
        documents.offered = READ
        documents.rejectUnavailable = false
        assertThat(folders.grantWrite(uri, OFFERED, uri)).isFalse()
        assertOnlyOldRead()

        documents.offered = READ or WRITE
        file.fail = true
        assertThat(folders.grantWrite(uri, OFFERED, uri)).isFalse()
        assertOnlyOldRead()
        assertThat(documents.releases.last()).isEqualTo(uri to WRITE)
        assertThat(status()).isEqualTo(LyricsFolderWriteStatus.GrantRequired)
    }

    @Test
    fun replacingAnOwnedTreeReleasesItsModesAndRemovingItsReplacementKeepsTheQueueFile() = runBlocking<Unit> {
        enableWrite()
        val queuedFile = Uri.parse("content://example.org/document/music")
        documents.modes[queuedFile.toString()] = READ
        val sameFolder = treeUri("abcd-1234:$path")
        assertThat(folders.grantWrite(sameFolder, OFFERED, uri)).isTrue()

        assertThat(documents.modes).containsExactlyInAnyOrderEntriesOf(
            mapOf(queuedFile.toString() to READ, sameFolder.toString() to (READ or WRITE)),
        )
        val replacement = folders.trees().single()
        assertThat(replacement.uri).isEqualTo(sameFolder.toString())
        assertThat(folders.remove(replacement)).isTrue()
        assertThat(documents.modes).containsExactlyEntriesOf(mapOf(queuedFile.toString() to READ))
        assertThat(folders.trees()).isEmpty()
    }

    @Test
    fun aSuccessfulCheckCreatesWritesClosesAndDeletesOneUniqueImmediateChild() = runBlocking<Unit> {
        enableWrite()
        repeat(2) {
            folders.checkWrite(selection)
            assertThat(status()).isEqualTo(LyricsFolderWriteStatus.Verified)
        }
        assertThat(documents.created).hasSize(2).doesNotHaveDuplicates()
        assertThat(documents.opened).containsExactlyElementsOf(documents.returned)
        assertThat(documents.closed).isEqualTo(2)
        assertThat(documents.bytes.size()).isPositive()
        assertThat(documents.deleted).containsExactlyElementsOf(documents.returned)
    }

    @Test
    fun aMismatchedCreateResultDoesNotOpenOrDeleteAnything() = runBlocking<Unit> {
        enableWrite()
        val wrongTree = treeUri("ABCD-1234:$path/Nested")
        val otherProvider = DocumentsContract.buildTreeDocumentUri("example.org", selection.documentId)
        val candidates = listOf<(String) -> Uri?>(
            { DocumentsContract.buildDocumentUriUsingTree(wrongTree, "${selection.documentId}/$it") },
            { DocumentsContract.buildDocumentUriUsingTree(otherProvider, "${selection.documentId}/$it") },
            { DocumentsContract.buildDocumentUriUsingTree(uri, "${selection.documentId}/Nested/$it") },
            { DocumentsContract.buildDocumentUriUsingTree(uri, "1234-ABCD:$path/$it") },
            { DocumentsContract.buildDocumentUriUsingTree(uri, "${selection.documentId}/existing.txt") },
            { DocumentsContract.buildDocumentUri(STORAGE, "${selection.documentId}/$it") },
        )
        for (candidate in candidates) {
            documents.createResult = candidate
            folders.checkWrite(selection)
            val access = folders.status().single()
            assertThat(access.writeStatus).isEqualTo(LyricsFolderWriteStatus.CheckFailed)
            assertThat(access.cleanupWarning).isEqualTo(LyricsFolderCleanupWarning.Unconfirmed(documents.created.last()))
        }
        assertThat(documents.opened).isEmpty()
        assertThat(documents.deleted).isEmpty()
    }

    @Test
    fun aNullCreateResultWarnsAboutTheUnconfirmedChild() = runBlocking<Unit> {
        enableWrite()
        documents.createResult = { name ->
            documents.unreturnedChildren += documents.child(name)
            null
        }

        folders.checkWrite(selection)

        assertUnconfirmedCreate()
    }

    @Test
    fun aCreateErrorWarnsAboutTheUnconfirmedChild() = runBlocking<Unit> {
        enableWrite()
        documents.createResult = { name ->
            documents.unreturnedChildren += documents.child(name)
            throw IOException("The provider lost the create response")
        }

        folders.checkWrite(selection)

        assertUnconfirmedCreate()
    }

    @Test
    fun aCancellationFromCreatePropagatesAndWarnsAboutTheUnconfirmedChild() = runBlocking<Unit> {
        enableWrite()
        val reason = "The provider cancelled before returning the document URI"
        documents.createResult = { name ->
            documents.unreturnedChildren += documents.child(name)
            throw CancellationException(reason)
        }

        val error = runCatching { folders.checkWrite(selection) }.exceptionOrNull()

        assertThat(error).isInstanceOf(CancellationException::class.java).hasMessage(reason)
        assertUnconfirmedCreate()
    }

    @Test
    fun cancellationBeforeCheckingDoesNotTryToCreateOrReportAnUnconfirmedChild() = runBlocking<Unit> {
        enableWrite()
        val cancelledCheck = launch {
            cancel()
            folders.checkWrite(selection)
        }
        cancelledCheck.join()

        assertThat(cancelledCheck.isCancelled).isTrue()
        assertThat(documents.created).isEmpty()
        assertThat(folders.status().single().cleanupWarning).isNull()
        assertThat(status()).isEqualTo(LyricsFolderWriteStatus.Unverified)
    }

    @Test
    fun openWriteAndCloseFailuresEachDeleteTheIdenticalOwnedDocument() = runBlocking<Unit> {
        enableWrite()
        for (failure in listOf("open-null", "open", "write", "close")) {
            documents.failure = failure
            folders.checkWrite(selection)
            assertThat(status()).isEqualTo(LyricsFolderWriteStatus.CheckFailed)
        }
        assertThat(documents.deleted).containsExactlyElementsOf(documents.returned)
        assertThat(documents.deleted).hasSize(4)
    }

    @Test
    fun failedDeletionNamesTheTemporaryDocumentAndNeverReportsVerified() = runBlocking<Unit> {
        enableWrite()
        for (failure in listOf("delete-false", "delete")) {
            documents.failure = failure
            folders.checkWrite(selection)
            val access = folders.status().single()
            assertThat(access.writeStatus).isEqualTo(LyricsFolderWriteStatus.CheckFailed)
            assertThat(access.cleanupWarning).isEqualTo(LyricsFolderCleanupWarning.DeleteFailed(documents.created.last()))
        }
        assertThat(documents.deleted).containsExactlyElementsOf(documents.returned)
    }

    @Test
    fun losingAccessDuringCleanupKeepsThePermissionStatusAndNamedWarning() = runBlocking<Unit> {
        enableWrite()
        documents.failure = "delete-false"
        documents.onDelete = { documents.directory = false }
        folders.checkWrite(selection)

        val missing = folders.status().single()
        assertThat(missing.writeStatus).isEqualTo(LyricsFolderWriteStatus.Unavailable)
        val warning = LyricsFolderCleanupWarning.DeleteFailed(documents.created.single())
        assertThat(missing.cleanupWarning).isEqualTo(warning)

        documents.modes[uri.toString()] = READ
        val revoked = folders.status().single()
        assertThat(revoked.writeStatus).isEqualTo(LyricsFolderWriteStatus.Revoked)
        assertThat(revoked.cleanupWarning).isEqualTo(warning)
        folders.checkWrite(selection)
        assertThat(folders.status().single().cleanupWarning).isEqualTo(warning)
        assertThat(documents.created).hasSize(1)
    }

    @Test
    fun cancelledCheckStillDeletesItsChildAndClearsPendingState() = runBlocking<Unit> {
        enableWrite()
        val started = CountDownLatch(1)
        val proceed = CountDownLatch(1)
        documents.createResult = { name ->
            started.countDown()
            check(proceed.await(5, TimeUnit.SECONDS))
            documents.child(name)
        }
        val checkJob = launch { folders.checkWrite(selection) }
        try {
            assertThat(withContext(Dispatchers.IO) { started.await(5, TimeUnit.SECONDS) }).isTrue()
            assertThat(status()).isEqualTo(LyricsFolderWriteStatus.Checking)
            checkJob.cancel()
        } finally {
            proceed.countDown()
        }
        checkJob.join()
        assertThat(documents.opened).isEmpty()
        assertThat(documents.deleted).containsExactlyElementsOf(documents.returned)
        assertThat(documents.deleted).hasSize(1)
        assertThat(status()).isEqualTo(LyricsFolderWriteStatus.Unverified)
    }

    @Test
    fun removingTheGrantWaitsForAnInProgressCheckToCleanUp() = runBlocking<Unit> {
        enableWrite()
        val started = CountDownLatch(1)
        val proceed = CountDownLatch(1)
        documents.createResult = { name ->
            started.countDown()
            check(proceed.await(5, TimeUnit.SECONDS))
            documents.child(name)
        }
        val checkJob = launch { folders.checkWrite(selection) }
        val removeJob = launch(start = CoroutineStart.LAZY) { assertThat(folders.remove(selection)).isTrue() }
        try {
            assertThat(withContext(Dispatchers.IO) { started.await(5, TimeUnit.SECONDS) }).isTrue()
            removeJob.start()
            assertThat(withTimeoutOrNull(250) { removeJob.join() }).isNull()
            assertThat(documents.releases).isEmpty()
        } finally {
            proceed.countDown()
        }
        checkJob.join()
        removeJob.join()
        assertThat(documents.deleted).hasSize(1)
        assertThat(documents.operations).containsExactly("delete", "release")
    }

    @Test
    fun revokedOrMissingDirectoryInvalidatesTheResultAndPreventsFurtherWrites() = runBlocking<Unit> {
        enableWrite()
        folders.checkWrite(selection)
        assertThat(status()).isEqualTo(LyricsFolderWriteStatus.Verified)
        documents.modes[uri.toString()] = READ
        assertThat(status()).isEqualTo(LyricsFolderWriteStatus.Revoked)
        folders.checkWrite(selection)
        documents.modes[uri.toString()] = READ or WRITE
        assertThat(status()).isEqualTo(LyricsFolderWriteStatus.Unverified)

        folders.checkWrite(selection)
        assertThat(status()).isEqualTo(LyricsFolderWriteStatus.Verified)
        documents.directory = false
        assertThat(status()).isEqualTo(LyricsFolderWriteStatus.Unavailable)
        folders.checkWrite(selection)
        documents.directory = true
        assertThat(status()).isEqualTo(LyricsFolderWriteStatus.Unverified)
        assertThat(documents.created).hasSize(2)
    }

    private suspend fun status() = folders.status().single().writeStatus

    private suspend fun assertUnconfirmedCreate() {
        val name = documents.created.single()
        assertThat(documents.unreturnedChildren).containsExactly(documents.child(name))
        assertThat(documents.returned).isEmpty()
        assertThat(documents.opened).isEmpty()
        assertThat(documents.deleted).isEmpty()
        val access = folders.status().single()
        assertThat(access.cleanupWarning).isEqualTo(LyricsFolderCleanupWarning.Unconfirmed(name))
        assertThat(access.writeStatus).isEqualTo(LyricsFolderWriteStatus.CheckFailed)
    }

    private suspend fun enableWrite() {
        assertThat(folders.grantWrite(uri, OFFERED, uri)).isTrue()
        assertThat(status()).isEqualTo(LyricsFolderWriteStatus.Unverified)
    }

    private suspend fun assertOnlyOldRead() {
        assertThat(folders.trees()).containsExactly(selection)
        assertThat(documents.modes).containsExactlyEntriesOf(mapOf(uri.toString() to READ))
    }

    private class TestSettings(uri: Uri) : DataStore<Preferences> {
        override val data = MutableStateFlow(preferencesOf(stringSetPreferencesKey("lyrics_folder_trees") to setOf(uri.toString())))
        var fail = false

        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
            if (fail) throw IOException("The device settings cannot be written")
            return transform(data.value).also { data.value = it }
        }
    }

    private class TestDocuments(private val tree: Uri) : LyricsFolderDocuments {
        val modes = mutableMapOf(tree.toString() to READ)
        var offered = READ or WRITE
        var rejectUnavailable = true
        var directory = true
        val takes = mutableListOf<Pair<Uri, Int>>()
        val releases = mutableListOf<Pair<Uri, Int>>()
        val created = mutableListOf<String>()
        val returned = mutableListOf<Uri>()
        val unreturnedChildren = mutableListOf<Uri>()
        val opened = mutableListOf<Uri>()
        val deleted = mutableListOf<Uri>()
        val operations = mutableListOf<String>()
        val bytes = ByteArrayOutputStream()
        var closed = 0
        var failure: String? = null
        var createResult: (String) -> Uri? = ::child
        var onDelete: () -> Unit = {}

        override fun persistedModes() = modes.toMap()

        override fun take(uri: Uri, flags: Int) {
            takes += uri to flags
            if (rejectUnavailable && offered and flags != flags) throw SecurityException("The picker did not grant these modes")
            val acquired = offered and flags
            if (acquired != 0) modes[uri.toString()] = modes.getOrDefault(uri.toString(), 0) or acquired
        }

        override fun release(uri: Uri, flags: Int) {
            operations += "release"
            releases += uri to flags
            val remaining = modes.getOrDefault(uri.toString(), 0) and flags.inv()
            if (remaining == 0) modes.remove(uri.toString()) else modes[uri.toString()] = remaining
        }

        override fun isDirectory(uri: Uri, cancellation: CancellationSignal) = directory

        override fun create(parent: Uri, displayName: String): Uri? {
            created += displayName
            return createResult(displayName)?.also { returned += it }
        }

        override fun open(document: Uri): OutputStream? {
            opened += document
            if (failure == "open-null") return null
            if (failure == "open") throw IOException("open")
            return object : OutputStream() {
                override fun write(value: Int) {
                    if (failure == "write") throw IOException("write")
                    bytes.write(value)
                }

                override fun close() {
                    closed++
                    if (failure == "close") throw IOException("close")
                }
            }
        }

        override fun delete(document: Uri): Boolean {
            operations += "delete"
            deleted += document
            onDelete()
            if (failure == "delete") throw IOException("delete")
            return failure != "delete-false"
        }

        fun child(name: String): Uri = DocumentsContract.buildDocumentUriUsingTree(
            tree,
            "${DocumentsContract.getTreeDocumentId(tree)}/$name",
        )
    }

    private companion object {
        const val STORAGE = "com.android.externalstorage.documents"
        const val READ = Intent.FLAG_GRANT_READ_URI_PERMISSION
        const val WRITE = Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        const val PERSIST = Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
        const val OFFERED = READ or WRITE or PERSIST
        fun treeUri(id: String): Uri = DocumentsContract.buildTreeDocumentUri(STORAGE, id)
    }
}

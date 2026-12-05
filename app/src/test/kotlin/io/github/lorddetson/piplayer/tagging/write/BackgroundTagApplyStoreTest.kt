package io.github.lorddetson.piplayer.tagging.write

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import io.github.lorddetson.piplayer.nativelib.taglib.Id3v1WritePolicy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class BackgroundTagApplyStoreTest {
    private val batch = "54f240b0-643f-4421-9bd8-8577935ad48e"
    private val settings = object : DataStore<Preferences> {
        override val data = MutableStateFlow(emptyPreferences())
        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
            transform(data.value).also { data.value = it }
    }

    @Test
    fun `only an explicitly started selection is active after opening the store again`() = runTest {
        val initial = BackgroundTagApplyStore(settings)
        val reviewed = BackgroundTagReview(batch, listOf(pin(1), pin(2)), unavailable = 1)
        assertThat(initial.active()).isEmpty()

        val started = requireNotNull(initial.start(reviewed))
        val reopened = BackgroundTagApplyStore(settings)
        assertThat(reopened.active()).containsExactly(started)
        assertThat(reopened.active().single().files).containsExactlyElementsOf(reviewed.files)
        assertThat(reopened.start(reviewed)).isNull()
        assertThat(reopened.authorize(batch, started.id, 99) { error("Not reviewed") }).isFalse()
    }

    @Test
    fun `settled files stay settled and a stopped intent cannot authorize writes after reopening`() = runTest {
        val initial = BackgroundTagApplyStore(settings)
        val started = requireNotNull(initial.start(BackgroundTagReview(batch, listOf(pin(1), pin(2)), 0)))
        assertThat(initial.settle(batch, started.id, 1, BackgroundTagFileState.SETTLED)).isTrue()
        val reopened = BackgroundTagApplyStore(settings)
        assertThat(reopened.active().single().files.filter { it.state == BackgroundTagFileState.QUEUED }).containsExactly(pin(2))
        assertThat(reopened.authorize(batch, started.id, 1) { error("Already settled") }).isFalse()
        assertThat(reopened.stop(batch, started.id)).isTrue()

        val restarted = BackgroundTagApplyStore(settings)
        assertThat(restarted.active()).isEmpty()
        assertThat(restarted.authorize(batch, started.id, 2) { error("Stopped before restart") }).isFalse()
        val second = requireNotNull(restarted.start(BackgroundTagReview(batch, listOf(pin(2)), 0)))
        assertThat(second.id).isNotEqualTo(started.id)
        assertThat(restarted.authorize(batch, started.id, 2) { error("Stale job") }).isFalse()
        assertThat(restarted.authorize(batch, second.id, 2) {}).isTrue()
        assertThat(restarted.settle(batch, second.id, 2, BackgroundTagFileState.UNAVAILABLE)).isTrue()
        assertThat(restarted.active()).isEmpty()
    }

    @Test
    fun `stop finishes the authorized journal transition and prevents authorization of another file`() = runTest {
        val store = BackgroundTagApplyStore(settings)
        val started = requireNotNull(store.start(BackgroundTagReview(batch, listOf(pin(1), pin(2)), 0)))
        val entered = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val writing = async {
            store.authorize(batch, started.id, 1) {
                entered.complete(Unit)
                finish.await()
            }
        }
        entered.await()
        val stop = async { store.stop(batch, started.id) }
        assertThat(stop.isCompleted).isFalse()
        finish.complete(Unit)
        assertThat(writing.await()).isTrue()
        assertThat(stop.await()).isTrue()
        assertThat(store.authorize(batch, started.id, 2) { error("Stopped before the next write") }).isFalse()
    }

    @Test
    fun `the prepared approval changes when the grant document revision or policy changes`() {
        val file = pin(1)
        val approved = file.approval(batch)
        assertThat(file.copy(state = BackgroundTagFileState.UNAVAILABLE).approval(batch)).isEqualTo(approved)
        assertThat(file.copy(replacesPendingWriteId = 42).approval(batch)).isEqualTo(approved)
        assertThat(file.copy(grant = "different").approval(batch)).isNotEqualTo(approved)
        assertThat(file.copy(documentUri = "different").approval(batch)).isNotEqualTo(approved)
        assertThat(file.copy(revision = "different").approval(batch)).isNotEqualTo(approved)
        assertThat(file.copy(id3v1 = Id3v1WritePolicy.REMOVE).approval(batch)).isNotEqualTo(approved)
    }

    @Test
    fun `only explicit recovery may reuse a prepared background journal entry`() {
        assertThat(BackgroundTagReviewMode.FRESH.accepts(null, null)).isTrue()
        assertThat(BackgroundTagReviewMode.FRESH.accepts(1, "prepared approval")).isFalse()
        assertThat(BackgroundTagReviewMode.RECOVERY.accepts(null, null)).isFalse()
        assertThat(BackgroundTagReviewMode.RECOVERY.accepts(2, null)).isFalse()
        assertThat(BackgroundTagReviewMode.RECOVERY.accepts(3, "prepared approval")).isTrue()
    }

    @Test
    fun `waiting for the card preserves the approved file while another file settles`() = runTest {
        val store = BackgroundTagApplyStore(settings)
        val removable = pin(2).copy(volume = "0000-0000")
        val started = requireNotNull(store.start(BackgroundTagReview(batch, listOf(pin(1), removable), 0)))
        store.waiting(batch, started.id, playback = false, volume = true)
        assertThat(store.settle(batch, started.id, 1, BackgroundTagFileState.SETTLED)).isTrue()

        val restored = BackgroundTagApplyStore(settings).active().single()
        assertThat(restored.waitingForVolume).isTrue()
        assertThat(restored.pending).containsExactly(removable)
        assertThat(restored.settled).isEqualTo(1)
        assertThat(restored.unavailable).isZero()
        assertThat(store.stop(batch, started.id)).isTrue()
        assertThat(BackgroundTagApplyStore(settings).active()).isEmpty()
    }

    @Test
    fun `missing removable storage retries only with the original grant and approval`() = runTest {
        assertThat(backgroundStorageUnavailable(volumeMissing = true, holdsGrant = { true }, stillApproved = { true }))
            .isEqualTo(BackgroundTagAttempt.VOLUME)
        assertThat(backgroundStorageUnavailable(volumeMissing = true, holdsGrant = { false }, stillApproved = { error("No matching grant") }))
            .isEqualTo(BackgroundTagAttempt.UNAVAILABLE)
        assertThat(backgroundStorageUnavailable(volumeMissing = true, holdsGrant = { true }, stillApproved = { false }))
            .isEqualTo(BackgroundTagAttempt.UNAVAILABLE)
        assertThat(backgroundStorageUnavailable(volumeMissing = false, holdsGrant = { error("Volume is present") }, stillApproved = { false }))
            .isEqualTo(BackgroundTagAttempt.UNAVAILABLE)
    }

    private fun pin(fileId: Long) = BackgroundTagFile(
        fileId, 17, "12".repeat(32), "external_primary", "Music/", "$fileId.mp3",
        "content://media/external_primary/audio/media/$fileId",
        "content://com.android.externalstorage.documents/tree/primary%3AMusic/document/primary%3AMusic%2F$fileId.mp3",
        "content://com.android.externalstorage.documents/tree/primary%3AMusic", "grant-generation", "approval-revision", 12, 21 + fileId,
        "file-approval-id", Id3v1WritePolicy.UPDATE_IF_PRESENT, TagCoverPreset.COMPATIBLE,
    )
}

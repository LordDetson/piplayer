package io.github.lorddetson.piplayer.playback

import android.content.ContentUris
import android.content.ContentValues
import android.net.Uri
import android.provider.MediaStore
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import io.github.lorddetson.piplayer.TestFiles
import io.github.lorddetson.piplayer.library.FakeMediaIndex
import io.github.lorddetson.piplayer.library.FakeMediaIndex.Companion.row
import io.github.lorddetson.piplayer.library.Library
import io.github.lorddetson.piplayer.library.LibraryRule
import io.github.lorddetson.piplayer.library.db.IndexedReplayGainRow
import io.github.lorddetson.piplayer.library.db.TrackEntity
import io.github.lorddetson.piplayer.library.values.IndexedReplayGain
import io.github.lorddetson.piplayer.library.values.TrackTags
import io.github.lorddetson.piplayer.playback.PlaybackTesting.fileItem
import io.github.lorddetson.piplayer.playback.PlaybackTesting.onMain
import io.github.lorddetson.piplayer.settings.PlaybackOptionsStore
import io.github.lorddetson.piplayer.settings.ReplayGainMode
import io.github.lorddetson.piplayer.settings.ReplayGainOptions
import io.github.lorddetson.piplayer.ui.GrantAudioPermission
import kotlin.math.pow
import kotlin.math.sqrt
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.data.Offset.offset
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain

@OptIn(UnstableApi::class)
class ReplayGainSnippetIndexTest {
    private val context = TestFiles.targetContext
    private val index = FakeMediaIndex()
    private val store = PlaybackOptionsStore(context)

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(GrantAudioPermission).around(LibraryRule { index })

    @Test
    fun queuedSnippetUsesApeGainIndexedAfterItsQueueSnapshot() = playIndexedSnippet(volumeSpecific = false)

    @Test
    fun volumeSpecificReviewUriUsesTheIndexedGainOfTheSameQueuedFile() = playIndexedSnippet(volumeSpecific = true)

    private fun playIndexedSnippet(volumeSpecific: Boolean) {
        val original = runBlocking { store.current().replayGain }
        val resolver = context.contentResolver
        val stored = checkNotNull(resolver.insert(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "ape-tagged.mp3")
            put(MediaStore.MediaColumns.MIME_TYPE, "audio/mpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, FOLDER)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        try {
            TestFiles.copy("replaygain/ape-tagged.mp3").inputStream().use { input ->
                checkNotNull(resolver.openOutputStream(stored)).use { input.copyTo(it) }
            }
            check(resolver.update(stored, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null) == 1)
            val id = ContentUris.parseId(stored)
            val canonical = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
            assertThat(stored).isNotEqualTo(canonical)
            val source = if (volumeSpecific) stored else canonical
            val dao = Library.database(context).library()
            val fileId = runBlocking {
                index.volume().rows = listOf(row(id, "APE gain", path = FOLDER, name = "ape-tagged.mp3", durationMs = 1_000))
                Library.sync(context).sync()
                Library.sync(context).awaitIdle()
                val file = dao.files().single { it.mediaStoreId == id }
                assertThat(dao.trackOf(file.id)).isNull()
                file.id
            }
            val queue = snapshot(canonical, fileId, inAlbum = volumeSpecific)
            assertThat(queue.track(canonical)).isEqualTo(ReplayGainSnippetQueue.Track(usesAlbum = volumeSpecific, indexedGain = null))

            setGain(ReplayGainOptions())
            val reference = captureReplayGainSnippet(context, source, queue).rms()
            assertThat(reference).isGreaterThan(2_000.0)
            runBlocking {
                dao.addTrack(TrackEntity.of(fileId, TrackTags(trackGainDb = -6.0, trackPeak = 0.125, albumGainDb = -9.0)))
                val indexed = IndexedReplayGainRow(fileId, IndexedReplayGain(-6.0, 0.125, -9.0, null))
                assertThat(dao.indexedReplayGain(MediaStore.VOLUME_EXTERNAL, id)).containsExactly(indexed)
                assertThat(dao.indexedReplayGain(MediaStore.VOLUME_EXTERNAL_PRIMARY, id)).containsExactly(indexed)
            }

            setGain(ReplayGainOptions(mode = ReplayGainMode.AUTOMATIC))
            val normalized = captureReplayGainSnippet(context, source, queue).rms()
            val expectedDb = if (volumeSpecific) -9.0 else -6.0
            assertThat(normalized / reference).describedAs("PCM gain for the stale, matching queue occurrence")
                .isCloseTo(10.0.pow(expectedDb / 20.0), offset(0.02))
        } finally {
            resolver.delete(stored, null, null)
            setGain(original)
        }
    }

    private fun snapshot(source: Uri, fileId: Long, inAlbum: Boolean): ReplayGainSnippetQueue {
        val elsewhere = fileItem("replaygain/plain.mp3")
        val album = if (inAlbum) ReplayGainItem("indexed album") else null
        val preceding = elsewhere.buildUpon().setTag(album).build()
        val target = MediaItem.Builder().setUri(source).setMediaId(fileId.toString()).setTag(album).build()
        return onMain {
            val player = PlaybackPlayer.builder(context, handleAudioFocus = false).build()
            try {
                player.setMediaItems(listOf(elsewhere, preceding, target))
                checkNotNull(player.replayGainSnippetQueue())
            } finally {
                player.release()
            }
        }
    }

    private fun setGain(options: ReplayGainOptions) = runBlocking {
        checkNotNull(store.update { it.copy(replayGain = options) })
    }

    private fun JoinCapture.rms(): Double {
        val frames = 8_000 until 16_000
        assertThat(this.frames).isGreaterThan(frames.last)
        return sqrt(frames.sumOf { left(it).toDouble().pow(2) } / frames.count())
    }

    private companion object {
        const val FOLDER = "Music/PiPlayer replay gain snippet test/"
    }
}

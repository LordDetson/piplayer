package io.github.lorddetson.piplayer.playback.lyrics

import android.content.ContentUris
import android.content.ContentValues
import android.net.Uri
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lorddetson.piplayer.TestFiles
import io.github.lorddetson.piplayer.identification.fingerprint.PipeTestProvider
import io.github.lorddetson.piplayer.library.FakeMediaIndex
import io.github.lorddetson.piplayer.library.Library
import io.github.lorddetson.piplayer.library.LibraryRule
import io.github.lorddetson.piplayer.ui.GrantAudioPermission
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LyricsTrackTest {
    private val context = TestFiles.targetContext
    private val index = FakeMediaIndex()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(GrantAudioPermission).around(LibraryRule { index })

    @Test
    fun anOpenedFileRemainsReadableWhenItsProviderDoesNotExposeMetadata() {
        val uri = PipeTestProvider.uri(context, PipeTestProvider.Mode.COMPLETE).buildUpon()
            .appendQueryParameter("unavailableMetadata", "1").build()
        assertThat(lyricsTrackOf(context, uri.toString(), null)).isEqualTo(LyricsTrack(uri, null))
        context.contentResolver.openFileDescriptor(uri, "r").use { assertThat(it).isNotNull() }
    }

    @Test
    fun anOpenedStorageDocumentKeepsItsSpecificFolderAndVolume() {
        val uri = Uri.parse("content://com.android.externalstorage.documents/document/0000-0000%3AMusic%2FAlbum%2FSong.mp3")
        assertThat(lyricsTrackOf(context, uri.toString(), null)).isEqualTo(
            LyricsTrack(uri, "Song.mp3", volumeName = "0000-0000", relativePath = "Music/Album/"),
        )
    }

    @Test
    fun anIndexedTrackUsesTheCurrentMediaStoreLocationForAnAdjacentSidecar() {
        val resolver = context.contentResolver
        val location = "Music/PIM27CurrentLocation/"
        val name = "pim27-current-location.mp3"
        val uri = checkNotNull(resolver.insert(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "audio/mpeg")
                put(MediaStore.MediaColumns.RELATIVE_PATH, location)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }))
        try {
            val id = ContentUris.parseId(uri)
            val fileId = runBlocking {
                index.volume().rows = listOf(FakeMediaIndex.row(id, "PIM27 location", path = "Music/PIM27PreviousLocation/",
                    name = "pim27-previous-location.mp3", durationMs = 20_000))
                Library.sync(context).sync()
                Library.sync(context).awaitIdle()
                Library.database(context).library().files().single { it.mediaStoreId == id }.id
            }
            val file = checkNotNull(lyricsTrackOf(context, fileId.toString(), null))
            assertThat(file.displayName).isEqualTo(name)
            assertThat(file.relativePath).isEqualTo(location)
            assertThat(file.volumeName).isEqualTo(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } finally {
            resolver.delete(uri, null, null)
        }
    }
}

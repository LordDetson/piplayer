package io.github.lorddetson.piplayer.playback

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.media.browse.MediaBrowser as PlatformBrowser
import android.media.session.MediaController as PlatformController
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionToken
import androidx.media3.session.legacy.MediaBrowserCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import io.github.lorddetson.piplayer.TestFiles
import io.github.lorddetson.piplayer.library.FakeMediaIndex
import io.github.lorddetson.piplayer.library.FakeMediaIndex.Companion.row
import io.github.lorddetson.piplayer.library.Library
import io.github.lorddetson.piplayer.library.LibraryRule
import io.github.lorddetson.piplayer.playback.PlaybackTesting.connectController
import io.github.lorddetson.piplayer.playback.PlaybackTesting.eventually
import io.github.lorddetson.piplayer.playback.PlaybackTesting.onMain
import io.github.lorddetson.piplayer.playback.PlaybackTesting.stopAndRelease
import io.github.lorddetson.piplayer.playback.PlaybackTesting.waitUntil
import io.github.lorddetson.piplayer.ui.GrantAudioPermission
import io.github.lorddetson.piplayer.userdata.UserData
import java.util.UUID
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/** The phone APK's Android Auto browse and playback contract over the legacy media session protocols. */
@OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class AndroidAutoSessionTest {

    private val context = TestFiles.targetContext
    private val component = ComponentName(context, PlaybackService::class.java)
    private val resolver = context.contentResolver
    private val index = FakeMediaIndex().apply { volume() }
    private val inserted = mutableListOf<Uri>()
    private var platformBrowser: PlatformBrowser? = null
    private var player: MediaController? = null
    private var stopServiceOnCleanup = false

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(GrantAudioPermission).around(LibraryRule { index })

    @After
    fun cleanUp() {
        onMain { platformBrowser?.disconnect() }
        player?.stopAndRelease()
        if (stopServiceOnCleanup) stopPlaybackService()
        for (uri in inserted) resolver.delete(uri, null, null)
        if (player != null || stopServiceOnCleanup) runBlocking { PlaybackStateStore.get(context).clear() }
    }

    @Test
    fun theLegacyBrowserRootAdvertisesSearch() {
        val browser = openPlatformBrowser()

        assertThat(onMain { browser.root }).isEqualTo("root")
        assertThat(onMain { browser.extras?.getBoolean("android.media.browse.SEARCH_SUPPORTED") })
            .describedAs("the legacy root advertises search").isTrue()
    }

    @Test
    @SuppressLint("RestrictedApi") // Use Media3's bundled client to send the compat search command through the service.
    fun aCompatBrowserReceivesMatchesAndAnEmptyResultForAMiss() {
        prepareLibrary()
        val connected = SettableFuture.create<Unit>()
        val browser = onMain {
            MediaBrowserCompat(context, component, object : MediaBrowserCompat.ConnectionCallback() {
                override fun onConnected() { connected.set(Unit) }
                override fun onConnectionFailed() { connected.setException(AssertionError("Compat browser connection failed")) }
            }, null).apply { connect() }
        }
        try {
            connected.get(10, TimeUnit.SECONDS)

            val found = compatSearch(browser, "atlas")

            assertThat(found.map { it.description.title.toString() }).containsExactly("Atlas Vale", "Transit", "Blue Frame")
            assertThat(found.take(2)).allSatisfy { assertThat(it.isBrowsable).isTrue() }
            assertThat(found.last().isPlayable).isTrue()
            assertThat(found.map { it.mediaId }).doesNotHaveDuplicates()
            assertThat(compatSearch(browser, MISS)).isEmpty()
        } finally {
            onMain { browser.disconnect() }
        }
    }

    @SuppressLint("RestrictedApi") // Framework MediaBrowser has no search method. Keep the compat client in tests.
    private fun compatSearch(browser: MediaBrowserCompat, query: String): List<MediaBrowserCompat.MediaItem> {
        val result = SettableFuture.create<List<MediaBrowserCompat.MediaItem>>()
        onMain {
            browser.search(query, null, object : MediaBrowserCompat.SearchCallback() {
                override fun onSearchResult(query: String, extras: Bundle?, items: MutableList<MediaBrowserCompat.MediaItem>) {
                    result.set(items)
                }

                override fun onError(query: String, extras: Bundle?) {
                    result.setException(AssertionError("Compat search failed for '$query'"))
                }
            })
        }
        return result.get(10, TimeUnit.SECONDS)
    }

    @Test
    fun aBlankPlatformPlayRequestStartsAllSongsFromAnEmptyQueue() {
        stopPlaybackService()
        runBlocking { PlaybackStateStore.get(context).clear() }
        prepareLibrary(withAudio = true)
        stopServiceOnCleanup = true
        val transport = platformTransport()

        onMain { transport.playFromSearch("", null) }

        val observerFuture = onMain { MediaController.Builder(context, SessionToken(context, component)).buildAsync() }
        try {
            val observer = observerFuture.get(10, TimeUnit.SECONDS).also { player = it }
            expectPlayingQueue(observer, "", "Amber Echo", "Blue Frame", "Coast Line", "Dawn Run")
        } finally {
            if (player == null) onMain { MediaController.releaseFuture(observerFuture) }
        }
    }

    @Test
    fun platformPlayRequestsResolveATitleAnArtistAnAlbumAGenreAndAPlaylist() {
        val files = prepareLibrary(withAudio = true)
        runBlocking {
            val byStoreId = Library.database(context).library().files().associate { it.mediaStoreId to it.id }
            val playlist = UserData.playlists(context).create("Evening Mix")
            Library.playlists(context).addFiles(playlist, listOf(byStoreId.getValue(files[3]), byStoreId.getValue(files[1])))
        }
        val transport = platformTransport()
        val observer = connectController().also { player = it }

        playFromSearch(transport, observer, "amber echo", "Amber Echo")
        playFromSearch(transport, observer, "nora coast", "Coast Line", "Amber Echo", "Dawn Run")
        playFromSearch(transport, observer, "quiet hours", "Coast Line", "Amber Echo")
        playFromSearch(transport, observer, "rock", "Blue Frame", "Amber Echo")
        playFromSearch(transport, observer, "evening mix", "Dawn Run", "Blue Frame")
        playFromSearch(transport, observer, "frame", "Blue Frame")
    }

    @Test
    fun aPlatformPlayMissLeavesTheCurrentQueueIntact() {
        prepareLibrary()
        val callback = PlaybackSessionCallback(context, PlaybackStateStore.get(context)) {}
        val dispatched = SettableFuture.create<ListenableFuture<MediaSession.MediaItemsWithStartPosition>>()
        // The framework returns no result for playFromSearch. Observe the actual resolver's future at the session boundary.
        val observing = object : MediaLibrarySession.Callback by callback {
            override fun onSetMediaItems(
                session: MediaSession,
                controller: MediaSession.ControllerInfo,
                mediaItems: List<MediaItem>,
                startIndex: Int,
                startPositionMs: Long,
            ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> =
                callback.onSetMediaItems(session, controller, mediaItems, startIndex, startPositionMs).also { result ->
                    if (mediaItems.singleOrNull()?.requestMetadata?.searchQuery == MISS) dispatched.set(result)
                }
        }
        val first = PlaybackTesting.fileItem(PlaybackTesting.LONG_FIXTURE).buildUpon().setMediaId("first").build()
        val second = first.buildUpon().setMediaId("second").build()
        val (localPlayer, session) = onMain {
            val exo = ExoPlayer.Builder(context).build()
            val sessionPlayer = SessionPlayer(exo)
            callback.attach(sessionPlayer)
            val session = MediaLibrarySession.Builder(context, sessionPlayer, observing).setId("auto-miss-test").build()
            exo.setMediaItems(listOf(first, second), 1, 0)
            exo to session
        }
        try {
            onMain { PlatformController(context, session.platformToken).transportControls.playFromSearch(MISS, null) }

            val result = dispatched.get(10, TimeUnit.SECONDS)
            assertThatThrownBy { result.get(10, TimeUnit.SECONDS) }
                .isInstanceOf(ExecutionException::class.java)
                .hasCauseInstanceOf(UnsupportedOperationException::class.java)
                .hasRootCauseMessage("Nothing in the library matches the search")
            onMain {
                assertThat((0 until localPlayer.mediaItemCount).map { localPlayer.getMediaItemAt(it).mediaId })
                    .containsExactly("first", "second")
                assertThat(localPlayer.currentMediaItemIndex).isEqualTo(1)
                assertThat(localPlayer.playWhenReady).isFalse()
            }
        } finally {
            onMain {
                session.release()
                callback.release()
                localPlayer.release()
            }
        }
    }

    private fun openPlatformBrowser(): PlatformBrowser {
        val connected = SettableFuture.create<Unit>()
        val browser = onMain {
            PlatformBrowser(context, component, object : PlatformBrowser.ConnectionCallback() {
                override fun onConnected() { connected.set(Unit) }
                override fun onConnectionFailed() { connected.setException(AssertionError("Platform browser connection failed")) }
            }, null).apply { connect() }
        }
        platformBrowser = browser
        connected.get(10, TimeUnit.SECONDS)
        return browser
    }

    private fun platformTransport(): PlatformController.TransportControls {
        val browser = openPlatformBrowser()
        return onMain { PlatformController(context, browser.sessionToken).transportControls }
    }

    private fun playFromSearch(
        transport: PlatformController.TransportControls,
        observer: MediaController,
        query: String,
        vararg titles: String,
    ) {
        onMain { transport.playFromSearch(query, null) }
        expectPlayingQueue(observer, query, *titles)
    }

    private fun expectPlayingQueue(observer: MediaController, query: String, vararg titles: String) {
        observer.waitUntil("the queue for '$query' is ${titles.toList()} and starts playing its first track") {
            isPlaying && currentMediaItemIndex == 0 &&
                (0 until mediaItemCount).map { getMediaItemAt(it).mediaMetadata.title.toString() } == titles.toList()
        }
    }

    private fun stopPlaybackService() {
        context.stopService(Intent(context, PlaybackService::class.java))
        eventually("the playback service has stopped") { !PlaybackService.isRunningForTests }
    }

    private fun prepareLibrary(withAudio: Boolean = false): List<Long> {
        val ids = if (withAudio) List(4) { insertAudio(repeats = 4 + it) } else listOf(1L, 2L, 3L, 4L)
        synchronized(index) {
            index.volume().rows = listOf(
                row(ids[0], "Amber Echo", path = FOLDER, artist = "Nora Coast", album = "Quiet Hours", trackNumber = 2, genre = "Rock"),
                row(ids[1], "Blue Frame", path = FOLDER, artist = "Atlas Vale", album = "Transit", genre = "Rock"),
                row(ids[2], "Coast Line", path = FOLDER, artist = "Nora Coast", album = "Quiet Hours", genre = "Jazz"),
                row(ids[3], "Dawn Run", path = FOLDER, artist = "Nora Coast", album = "Dusk", year = 2005, genre = "Jazz"),
            )
        }
        runBlocking {
            Library.sync(context).sync()
            Library.sync(context).awaitIdle()
        }
        return ids
    }

    private fun insertAudio(repeats: Int): Long {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "${UUID.randomUUID()}.mp3")
            put(MediaStore.MediaColumns.MIME_TYPE, "audio/mpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, FOLDER)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = checkNotNull(resolver.insert(MediaStore.Audio.Media.getContentUri(FakeMediaIndex.PRIMARY), values))
        inserted += uri
        val audio = TestFiles.assets.open(PlaybackTesting.LONG_FIXTURE).use { it.readBytes() }
        checkNotNull(resolver.openOutputStream(uri)).use { output -> repeat(repeats) { output.write(audio) } }
        values.clear()
        values.put(MediaStore.MediaColumns.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        return ContentUris.parseId(uri)
    }

    private companion object {
        const val MISS = "unmatchedxyz"
        const val FOLDER = "Music/PiPlayerAndroidAutoTest/"
    }
}

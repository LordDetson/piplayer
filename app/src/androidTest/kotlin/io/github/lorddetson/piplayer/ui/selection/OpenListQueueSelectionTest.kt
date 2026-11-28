package io.github.lorddetson.piplayer.ui.selection

import android.content.ContentUris
import android.content.ContentValues
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lorddetson.piplayer.MainActivity
import io.github.lorddetson.piplayer.R
import io.github.lorddetson.piplayer.TestFiles
import io.github.lorddetson.piplayer.library.FakeMediaIndex
import io.github.lorddetson.piplayer.library.FakeMediaIndex.Companion.row
import io.github.lorddetson.piplayer.library.Library
import io.github.lorddetson.piplayer.library.LibraryRule
import io.github.lorddetson.piplayer.library.customtabs.CustomTabSourceDraft
import io.github.lorddetson.piplayer.library.tagpass.DurationSource
import io.github.lorddetson.piplayer.playback.PlaybackStateStore
import io.github.lorddetson.piplayer.playback.PlaybackTesting.connectController
import io.github.lorddetson.piplayer.playback.PlaybackTesting.onMain
import io.github.lorddetson.piplayer.playback.PlaybackTesting.stopAndRelease
import io.github.lorddetson.piplayer.playback.PlaybackTesting.waitUntil
import io.github.lorddetson.piplayer.playback.QueueIds
import io.github.lorddetson.piplayer.settings.librarytabs.CustomTabWrite
import io.github.lorddetson.piplayer.settings.librarytabs.CustomTabsSettings
import io.github.lorddetson.piplayer.ui.GrantAudioPermission
import io.github.lorddetson.piplayer.ui.FavoriteChoices
import io.github.lorddetson.piplayer.ui.library.LibraryTags
import io.github.lorddetson.piplayer.ui.player.withStockPlayerTheme
import io.github.lorddetson.piplayer.userdata.UserData
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class OpenListQueueSelectionTest {
    private val context = TestFiles.targetContext
    private val index = FakeMediaIndex()
    private val inserted = mutableListOf<Uri>()
    private lateinit var fileIds: List<Long>

    private val files = object : ExternalResource() {
        override fun before() {
            index.volume().rows = listOf(
                row(insert("Alpha"), "Alpha", path = PARENT, name = "Alpha.mp3"),
                row(insert("Bravo"), "Bravo", path = PARENT, name = "Bravo.mp3"),
                row(insert("Charlie"), "Charlie", path = "${PARENT}Child/", name = "Charlie.mp3"),
            )
        }

        override fun after() {
            inserted.forEach { context.contentResolver.delete(it, null, null) }
        }
    }

    private val setUp = object : ExternalResource() {
        override fun before() {
            runBlocking {
                Library.sync(context).awaitIdle()
                val dao = Library.database(context).library()
                val filesByMediaId = dao.files().associateBy { it.mediaStoreId }
                fileIds = inserted.map { filesByMediaId.getValue(ContentUris.parseId(it)).id }
                for (id in fileIds) dao.setContent(id, "%064x".format(id), 60_000, DurationSource.HEADER)
                Library.identities(context).attach()
            }
            val controller = connectController()
            onMain {
                controller.stop()
                controller.clearMediaItems()
                controller.shuffleModeEnabled = false
                controller.repeatMode = Player.REPEAT_MODE_OFF
            }
            controller.waitUntil("the player starts empty") { mediaItemCount == 0 }
            runBlocking { PlaybackStateStore.get(context).clear() }
            onMain { controller.release() }
        }
    }

    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(GrantAudioPermission).around(files)
        .around(LibraryRule { index }).around(setUp).around(compose)

    @Test
    fun addingFromARepeatedPlaylistTabKeepsPlaybackAndUsesSelectedOccurrencesInListOrder() = withTheme {
        withController { controller ->
            makePlaylistTab()
            compose.onAllNodes(customRow("Alpha"))[0].performClick()
            controller.waitUntil("the first Alpha is playing the full list") {
                isPlaying && currentMediaItemIndex == 0 && queueTitles() == listOf("Alpha", "Bravo", "Alpha")
            }
            onMain { controller.seekTo(10_000L) }
            controller.waitUntil("Alpha is ten seconds in") { currentPosition >= 10_000L }
            val before = onMain { controller.currentPosition }
            val originalQueue = onMain { controller.queueIds() }

            selectSecondAlphaThenBravo()
            choose(R.string.add_to_queue)

            controller.waitUntil("Bravo and the second Alpha are inserted before the old up-next songs") {
                val queue = queueIds()
                queue.size == 5 && listOf(queue.first()) + queue.drop(3) == originalQueue &&
                    queue.subList(1, 3).map(QueueIds::fileId) == listOf(fileIds[1], fileIds[0]) &&
                    currentMediaItemIndex == 0 && isPlaying && currentPosition >= before
            }
        }
    }

    @Test
    fun replacingFromARepeatedPlaylistTabStartsTheFirstSelectedOccurrence() = withTheme {
        withController { controller ->
            makePlaylistTab()
            selectSecondAlphaThenBravo()
            choose(R.string.selection_replace_queue)

            controller.waitUntil("only Bravo and the second Alpha remain, starting at Bravo") {
                queueTitles() == listOf("Bravo", "Alpha") && currentMediaItemIndex == 0 &&
                    isPlaying && currentPosition < 10_000L
            }
        }
    }

    @Test
    fun selectingAllReplacesWithOnlyTheDisplayedFilesOnce() = withTheme {
        withController { controller ->
            makePlaylistTab()
            compose.onAllNodes(customRow("Alpha"))[1].performTouchInput { longClick() }
            waitFor(bar)
            tap(hasText(text(R.string.selection_select_all)) and hasAnyAncestor(bar))
            val count = compose.activity.resources.getQuantityString(R.plurals.selection_count, 3, 3)
            waitFor(hasText(count) and hasAnyAncestor(bar))
            choose(R.string.selection_replace_queue)

            controller.waitUntil("the custom playlist queue is Alpha and Bravo, without any library-only song") {
                queueTitles() == listOf("Alpha", "Bravo") && currentMediaItemIndex == 0 && isPlaying
            }
        }
    }

    @Test
    fun leavingAPlaylistTabClearsSelectionAndLosingTheSourceLeavesTheQueueAlone() = withTheme {
        withController { controller ->
            val playlist = makePlaylistTab()
            tap(customRow("Bravo"))
            controller.waitUntil("Bravo is playing in the original queue") { isPlaying && currentMediaItemIndex == 1 }
            onMain { controller.seekTo(10_000L) }
            controller.waitUntil("Bravo is ten seconds in") { currentPosition >= 10_000L }
            val originalQueue = onMain { controller.queueIds() }
            val originalItem = onMain { controller.currentMediaItem?.mediaId }
            val originalPosition = onMain { controller.currentPosition }
            selectSecondAlphaThenBravo()
            tab(text(R.string.tab_songs))
            compose.waitUntilDoesNotExist(bar, timeoutMillis = 10_000)
            tab("Repeats")
            waitForRepeatedRows()
            compose.onNode(bar).assertDoesNotExist()

            selectSecondAlphaThenBravo()
            tap(hasTestTag(SelectionTags.MENU))
            waitFor(hasText(text(R.string.selection_replace_queue)))
            runBlocking { UserData.playlists(context).delete(playlist) }

            waitFor(hasTestTag("custom_tab_missing"))
            compose.waitUntilDoesNotExist(bar, timeoutMillis = 10_000)
            compose.onNode(hasText(text(R.string.selection_replace_queue))).assertDoesNotExist()
            assertThat(onMain { controller.queueIds() }).containsExactlyElementsOf(originalQueue)
            assertThat(onMain { controller.currentMediaItem?.mediaId }).isEqualTo(originalItem)
            assertThat(onMain { controller.currentPosition }).isGreaterThanOrEqualTo(originalPosition)
            assertThat(onMain { controller.isPlaying }).isTrue()
        }
    }

    @Test
    fun recreatingRestoresOnlyTheSelectedOccurrenceOnTheSameTab() = withTheme {
        withController { controller ->
            makePlaylistTab()
            compose.onAllNodes(customRow("Alpha"))[1].performTouchInput { longClick() }
            waitFor(bar)

            compose.activityRule.scenario.recreate()

            waitForRepeatedRows()
            waitFor(bar)
            val alpha = compose.onAllNodes(customRow("Alpha"))
            alpha[0].assertIsOff()
            alpha[1].assertIsOn()
            compose.onNode(customRow("Bravo")).assertIsOff()
            choose(R.string.selection_replace_queue)
            controller.waitUntil("the restored selection plays only Alpha") {
                queueTitles() == listOf("Alpha") && isPlaying
            }
        }
    }

    @Test
    fun aNowRedundantFavoriteActionKeepsItsIntentAndEndsSelection() = withTheme {
        val alpha = hasText("Alpha") and hasAnyAncestor(hasTestTag("songs_list")) and hasClickAction()
        waitFor(alpha)
        compose.onNode(alpha).performTouchInput { longClick() }
        tap(hasTestTag(SelectionTags.MENU))
        val add = hasText(text(R.string.favorite_add))
        waitFor(add)
        val favorites = FavoriteChoices(context)
        runBlocking { assertThat(favorites.setSong(fileIds[0], true)).isEqualTo(FavoriteChoices.Result.DONE) }

        tap(add)

        compose.waitUntilDoesNotExist(bar, timeoutMillis = 10_000)
        assertThat(runBlocking { favorites.isFavorite(fileIds[0]) }).isTrue()
    }

    @Test
    fun openingAnotherFolderClearsTheParentSongSelection() = withTheme {
        tab(text(R.string.tab_folders))
        tap(folderRow("Music"))
        tap(folderRow("Pim95Parent"))
        val alpha = folderRow("Alpha")
        waitFor(alpha)
        compose.onNode(alpha).performTouchInput { longClick() }
        waitFor(bar)

        tap(folderRow("Child"))
        waitFor(hasText("Charlie") and hasClickAction())
        compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }

        waitFor(alpha)
        compose.onNode(bar).assertDoesNotExist()
    }

    @Test
    fun changingFromOneVolumeToTwoAndBackClearsRootSongSelection() = withTheme {
        index.volume().rows += row(10_000_000L, "Root song", path = "")
        syncIndex()
        tab(text(R.string.tab_folders))
        val rootSong = folderRow("Root song")
        waitFor(rootSong)
        compose.onNode(rootSong).performTouchInput { longClick() }
        waitFor(bar)

        val secondary = "1234-5678"
        index.volume(secondary).rows = listOf(row(10_000_001L, "Card song", volume = secondary))
        syncIndex()
        waitFor(folderRow(secondary))
        compose.onNode(rootSong).assertDoesNotExist()
        compose.onNode(bar).assertDoesNotExist()

        index.volumes.remove(secondary)
        syncIndex()
        waitFor(rootSong)
        compose.onNode(bar).assertDoesNotExist()
    }

    private fun syncIndex() = runBlocking {
        val sync = Library.sync(context)
        sync.request()
        sync.awaitIdle()
    }

    private fun makePlaylistTab(): Long {
        val playlist = runBlocking {
            val playlists = UserData.playlists(context)
            val id = playlists.create("Queue selection fixture")
            Library.playlists(context).addFiles(id, listOf(fileIds[0], fileIds[1], fileIds[0]))
            val source = checkNotNull(playlists.playlist(id))
            check(CustomTabsSettings(context).create(
                "Repeats", CustomTabSourceDraft.Playlist(id, source.createdAt, source.name), select = true,
            ) == CustomTabWrite.STORED)
            id
        }
        tab("Repeats")
        waitForRepeatedRows()
        return playlist
    }

    private fun selectSecondAlphaThenBravo() {
        val alpha = compose.onAllNodes(customRow("Alpha"))
        alpha[1].performTouchInput { longClick() }
        waitFor(bar)
        alpha[0].assertIsOff()
        alpha[1].assertIsOn()
        tap(customRow("Bravo"))
        val count = compose.activity.resources.getQuantityString(R.plurals.selection_count, 2, 2)
        waitFor(hasText(count) and hasAnyAncestor(bar))
    }

    private fun waitForRepeatedRows() = compose.waitUntil(10_000) {
        compose.onAllNodes(customRow("Alpha")).fetchSemanticsNodes().size == 2
    }

    private fun choose(label: Int) {
        tap(hasTestTag(SelectionTags.MENU))
        tap(hasText(text(label)))
        compose.waitUntilDoesNotExist(bar, timeoutMillis = 10_000)
    }

    private fun customRow(name: String) = hasText(name) and hasClickAction() and hasAnyAncestor(hasTestTag("custom_tab_songs"))

    private fun folderRow(name: String) = hasText(name) and hasClickAction() and hasAnyAncestor(hasTestTag(LibraryTags.LIST))

    private fun tab(name: String) {
        val matcher = hasText(name) and hasAnyAncestor(hasTestTag(LibraryTags.TABS))
        waitFor(matcher)
        compose.onNode(matcher).performScrollTo().performClick()
    }

    private fun text(id: Int) = compose.activity.getString(id)

    private fun waitFor(matcher: SemanticsMatcher) = compose.waitUntilExactlyOneExists(matcher, timeoutMillis = 10_000)

    private fun tap(matcher: SemanticsMatcher) {
        waitFor(matcher)
        compose.onNode(matcher).performClick()
    }

    private fun withTheme(test: () -> Unit) =
        withStockPlayerTheme(context, "library_", "custom_library_tab_", "ui_canvas_", test = test)

    private fun withController(test: (MediaController) -> Unit) {
        val controller = connectController()
        try {
            test(controller)
        } finally {
            onMain { controller.clearMediaItems() }
            controller.stopAndRelease()
            runBlocking { PlaybackStateStore.get(context).clear() }
        }
    }

    private fun Player.queueTitles() = List(mediaItemCount) { getMediaItemAt(it).mediaMetadata.title.toString() }

    private fun Player.queueIds() = List(mediaItemCount) { getMediaItemAt(it).mediaId }

    private val bar = hasTestTag(SelectionTags.BAR)

    private fun insert(title: String): Long {
        val resolver = context.contentResolver
        val uri = checkNotNull(resolver.insert(MediaStore.Audio.Media.getContentUri(FakeMediaIndex.PRIMARY), ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "pim95-$title.mp3")
            put(MediaStore.MediaColumns.MIME_TYPE, "audio/mpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Music/Pim95TestMedia/")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        inserted += uri
        checkNotNull(resolver.openOutputStream(uri)).use { output ->
            TestFiles.copy("playback/snippet-60s.mp3").inputStream().use { it.copyTo(output) }
        }
        resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        return ContentUris.parseId(uri)
    }

    private companion object {
        const val PARENT = "Music/Pim95Parent/"
    }
}

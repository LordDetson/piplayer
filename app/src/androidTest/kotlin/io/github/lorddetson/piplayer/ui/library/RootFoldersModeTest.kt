package io.github.lorddetson.piplayer.ui.library

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lorddetson.piplayer.MainActivity
import io.github.lorddetson.piplayer.R
import io.github.lorddetson.piplayer.TestFiles
import io.github.lorddetson.piplayer.library.FakeMediaIndex
import io.github.lorddetson.piplayer.library.FakeMediaIndex.Companion.row
import io.github.lorddetson.piplayer.library.LibraryRule
import io.github.lorddetson.piplayer.playback.PlaybackTesting.connectController
import io.github.lorddetson.piplayer.playback.PlaybackTesting.stopAndRelease
import io.github.lorddetson.piplayer.playback.PlaybackTesting.waitUntil
import io.github.lorddetson.piplayer.ui.GrantAudioPermission
import io.github.lorddetson.piplayer.ui.player.withStockPlayerTheme
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class RootFoldersModeTest {
    private val index = FakeMediaIndex().apply {
        volume().rows = listOf(
            row(1, "Root first", path = "", name = "01.mp3"),
            row(2, "Root second", path = "", name = "02.mp3"),
        )
    }
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules = RuleChain.outerRule(GrantAudioPermission).around(LibraryRule { index }).around(compose)

    @Test
    fun rootOnlySongsKeepTheirQueueAndLevelsRestoresItsGrid() = withStockPlayerTheme(TestFiles.targetContext, "library_") {
        val folders = hasText(text(R.string.tab_folders)) and hasAnyAncestor(hasTestTag(LibraryTags.TABS))
        waitFor(folders)
        compose.onNode(folders).performScrollTo().performClick()
        val sort = hasContentDescription(text(R.string.library_sort))
        val grid = hasText(text(R.string.sort_show_as_grid))
        val playAll = hasText(text(R.string.folder_play_all))
        val second = hasText("Root second") and hasAnyAncestor(hasTestTag(LibraryTags.LIST))
        val controller = connectController()
        try {
            tap(sort)
            tap(grid)
            tap(playAll)
            controller.waitUntil("Levels plays both root files") {
                mediaItemCount == 2 && currentMediaItemIndex == 0 &&
                    getMediaItemAt(0).mediaMetadata.title.toString() == "Root first" &&
                    getMediaItemAt(1).mediaMetadata.title.toString() == "Root second"
            }

            tap(sort)
            tap(hasTestTag("folders_mode_tree"))
            tap(second)
            controller.waitUntil("Tree plays the tapped root file in the folder queue") {
                mediaItemCount == 2 && currentMediaItemIndex == 1 &&
                    getMediaItemAt(0).mediaMetadata.title.toString() == "Root first" &&
                    getMediaItemAt(1).mediaMetadata.title.toString() == "Root second"
            }

            tap(sort)
            compose.onNode(grid).assertDoesNotExist()
            tap(hasTestTag("folders_mode_levels"))
            tap(sort)
            waitFor(grid and SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
        } finally {
            controller.stopAndRelease()
        }
    }

    private fun text(id: Int) = compose.activity.getString(id)

    private fun waitFor(matcher: SemanticsMatcher) = compose.waitUntilAtLeastOneExists(matcher, timeoutMillis = 10_000)

    private fun tap(matcher: SemanticsMatcher) {
        waitFor(matcher)
        compose.onNode(matcher).performClick()
    }
}

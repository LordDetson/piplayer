package io.github.lorddetson.piplayer.ui.player

import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lorddetson.piplayer.R
import io.github.lorddetson.piplayer.TestFiles
import io.github.lorddetson.piplayer.ui.theme.PiPlayerTheme
import org.assertj.core.api.Assertions.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NowPlayingLandscapeTest {
    @get:Rule
    val compose = createComposeRule()

    private val context = TestFiles.targetContext
    private val first = TestPlayer.TestSong("Landscape fixture", "Artist", "Album", durationMs = 180_000)
    private val second = TestPlayer.TestSong("Second track", "Artist", durationMs = 190_000)
    private val cover get() = compose.onNodeWithTag(PlayerTags.COVER, useUnmergedTree = true)

    @Test
    fun wideLandscapeKeepsArtworkBesideItsOnlyControlsAndFixedWhenTheyScroll() =
        withStockPlayerTheme(context, "now_playing_panel_", "ui_canvas_") {
            val player = show()

            val artwork = cover.assertIsDisplayed().getUnclippedBoundsInRoot()
            val title = compose.onNodeWithText(first.title).getUnclippedBoundsInRoot()
            assertThat(artwork.right).describedAs("the artwork ends before the controls column").isLessThan(title.left)
            assertThat(artwork.top).isLessThan(title.bottom)
            assertThat(artwork.bottom).isGreaterThan(title.top)

            val timer = context.getString(R.string.player_sleep_timer)
            compose.onAllNodes(hasContentDescription(timer)).assertCountEquals(1)
            val timerBounds = compose.onNodeWithContentDescription(timer).performScrollTo().assertIsDisplayed()
                .getUnclippedBoundsInRoot()
            assertThat(timerBounds.left).isGreaterThan(artwork.right)
            assertThat(cover.getUnclippedBoundsInRoot()).isEqualTo(artwork)

            cover.performTouchInput { swipe(Offset(width * 0.85f, center.y), Offset(width * 0.15f, center.y)) }
            compose.onNodeWithText(second.title).performScrollTo().assertIsDisplayed()
            assertThat(compose.runOnUiThread { player.calls.toList() }).containsExactly(
                TestPlayer.Call.Seek(1, C.TIME_UNSET, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM),
            )
        }

    @Test
    fun compactLandscapeStillAllowsScrollingToTheControls() =
        withStockPlayerTheme(context, "now_playing_panel_", "ui_canvas_") {
            show(width = 300)

            val artwork = cover.fetchSemanticsNode().boundsInRoot
            val title = compose.onNodeWithText(first.title).performScrollTo().assertIsDisplayed()
                .fetchSemanticsNode().boundsInRoot
            assertThat(title.center.x).isBetween(artwork.left, artwork.right)
            compose.onNodeWithContentDescription(context.getString(R.string.player_sleep_timer))
                .performScrollTo().assertIsDisplayed()
        }

    @Test
    fun rotatingToPortraitRestoresTheStackAndKeepsTheTrackAndPosition() =
        withStockPlayerTheme(context, "now_playing_panel_", "ui_canvas_") {
            val landscape = mutableStateOf(true)
            val player = show(landscape)

            compose.runOnIdle { landscape.value = false }
            val artwork = cover.performScrollTo().assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val title = compose.onNodeWithText(first.title).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertThat(title.top).isGreaterThan(artwork.bottom)
            assertThat(title.center.x).isBetween(artwork.left, artwork.right)

            compose.runOnIdle { landscape.value = true }
            compose.onNodeWithText(first.title).assertIsDisplayed()
            compose.runOnUiThread {
                assertThat(player.currentMediaItemIndex).isZero()
                assertThat(player.currentPosition).isEqualTo(62_000L)
                assertThat(player.calls).isEmpty()
            }
        }

    private fun show(landscape: State<Boolean> = mutableStateOf(true), width: Int = 640): TestPlayer {
        val player = compose.runOnUiThread {
            TestPlayer(listOf(first, second)).also { it.positionMs = 62_000 }
        }
        val image = TestImages.cover()
        compose.setContent {
            val configuration = Configuration(LocalConfiguration.current).apply {
                orientation = if (landscape.value) Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT
            }
            CompositionLocalProvider(
                LocalConfiguration provides configuration,
                LocalDensity provides Density(LocalDensity.current.density / 2f, fontScale = 1f),
            ) {
                val panelWidth = if (landscape.value) width else 360
                val panelHeight = if (landscape.value) 252 else 680
                // This height is the content height inside the host window's system bars.
                val hostInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical)
                Box(Modifier.size(panelWidth.dp, panelHeight.dp).consumeWindowInsets(hostInsets)) {
                    PiPlayerTheme { NowPlaying(player, image, onClose = {}, moodBackground = false) }
                }
            }
        }
        return player
    }
}

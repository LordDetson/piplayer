package io.github.lorddetson.piplayer.ui

import android.app.Activity
import android.app.Instrumentation
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.media.audiofx.AudioEffect
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.BackEventCompat
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionResult
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.lorddetson.piplayer.MainActivity
import io.github.lorddetson.piplayer.R
import io.github.lorddetson.piplayer.TestFiles
import io.github.lorddetson.piplayer.library.FakeMediaIndex
import io.github.lorddetson.piplayer.library.FakeMediaIndex.Companion.row
import io.github.lorddetson.piplayer.library.Library
import io.github.lorddetson.piplayer.library.LibraryRule
import io.github.lorddetson.piplayer.library.songs.Song
import io.github.lorddetson.piplayer.library.songs.SongList
import io.github.lorddetson.piplayer.playback.PlaybackSessionCallback
import io.github.lorddetson.piplayer.playback.PlaybackService
import io.github.lorddetson.piplayer.playback.PlaybackTesting
import io.github.lorddetson.piplayer.playback.PlaybackTesting.connectController
import io.github.lorddetson.piplayer.playback.PlaybackTesting.eventually
import io.github.lorddetson.piplayer.playback.PlaybackTesting.fileItem
import io.github.lorddetson.piplayer.playback.PlaybackTesting.onMain
import io.github.lorddetson.piplayer.playback.PlaybackTesting.stopAndRelease
import io.github.lorddetson.piplayer.playback.PlaybackTesting.waitUntil
import io.github.lorddetson.piplayer.playback.QueueIds
import io.github.lorddetson.piplayer.playback.lyrics.EmbeddedLyricsSource
import io.github.lorddetson.piplayer.settings.AppearanceSettings
import io.github.lorddetson.piplayer.settings.LyricsTimingSettings
import io.github.lorddetson.piplayer.settings.PlaybackOptions
import io.github.lorddetson.piplayer.settings.PlaybackOptionsStore
import io.github.lorddetson.piplayer.settings.ReplayGainMode
import io.github.lorddetson.piplayer.settings.SettingsFiles
import io.github.lorddetson.piplayer.settings.ThemeLayoutOrientation
import io.github.lorddetson.piplayer.settings.ThemeMode
import io.github.lorddetson.piplayer.settings.UiBuiltInGesture
import io.github.lorddetson.piplayer.settings.UiCanvasBounds
import io.github.lorddetson.piplayer.settings.UiCanvasItem
import io.github.lorddetson.piplayer.settings.UiCanvasLayout
import io.github.lorddetson.piplayer.settings.UiCanvasSettings
import io.github.lorddetson.piplayer.settings.UiGestureAction
import io.github.lorddetson.piplayer.settings.UiGestureActionId
import io.github.lorddetson.piplayer.settings.UiGestureProfile
import io.github.lorddetson.piplayer.settings.UiSurface
import io.github.lorddetson.piplayer.settings.UiSurfaceGestures
import io.github.lorddetson.piplayer.settings.UiTabDirection
import io.github.lorddetson.piplayer.settings.UiThemeCanvases
import io.github.lorddetson.piplayer.settings.equalizer.EqualizerStore
import io.github.lorddetson.piplayer.tagging.TaggerTesting
import io.github.lorddetson.piplayer.playback.SongSourceRule
import io.github.lorddetson.piplayer.ui.player.EqualizerPanel
import io.github.lorddetson.piplayer.ui.player.PlayerTags
import io.github.lorddetson.piplayer.ui.player.QueueTags
import io.github.lorddetson.piplayer.ui.player.TimerChoice
import io.github.lorddetson.piplayer.ui.player.TimerChoiceStore
import io.github.lorddetson.piplayer.ui.player.withStockPlayerTheme
import io.github.lorddetson.piplayer.ui.search.SearchTags
import io.github.lorddetson.piplayer.ui.fix.FixTags
import io.github.lorddetson.piplayer.userdata.TrackLyricsOffsets
import io.github.lorddetson.piplayer.userdata.UserData
import java.io.File
import io.github.lorddetson.piplayer.ui.customization.stockGesture
import io.github.lorddetson.piplayer.ui.library.LibraryTags
import io.github.lorddetson.piplayer.ui.songs.SongsTags
import java.util.concurrent.TimeUnit
import kotlin.math.pow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.junit.runners.model.Statement

/**
 * The app with the playback service: the mini player, Now Playing, back and predictive back, edge-to-edge, and the
 * picture embedded in a file there (docs/playback.md §3.1 to §3.4, §3.9; docs/library.md §13.5).
 *
 * In a test marked [WithLibraryFile], Bravo is a file of the library, over a test index whose row is a real file of the
 * media index, so that it plays and the cover loader reads its picture: since M3 step 21 the session gives a library song
 * no picture of the stream, so its cover comes only through the cover order (docs/library.md §13.1, §13.6). That order
 * tries the embedded picture and then the system thumbnail of the same file, so the test shows "embedded or thumbnail"
 * and does not tell the two steps apart. In the other tests Bravo, like Alpha, is a song of the test's own list only,
 * without a picture, so that only that one test puts a file into the device's media index.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class PiPlayerAppTest {

    private val context = TestFiles.targetContext
    private val index = FakeMediaIndex()

    /** Bravo as the library gives it in a test marked [WithLibraryFile], else a song of the test's own list. */
    private lateinit var bravo: Song
    private var inserted: Uri? = null

    /**
     * In a test marked [WithLibraryFile], puts Bravo's file into the media index and the library before the list is read
     * and the activity starts.
     */
    private val libraryFile = object : ExternalResource() {
        private var wanted = false

        override fun apply(base: Statement, description: Description): Statement {
            wanted = description.getAnnotation(WithLibraryFile::class.java) != null
            return super.apply(base, description)
        }

        override fun before() {
            deleteLeftovers()
            if (!wanted) {
                bravo = SongSourceRule.song(2, "Bravo").copy(id = ALPHA_ID + 1)
                return
            }
            try {
                val store = insert(NAME, TestFiles.assets.open(COVER_FIXTURE).use { it.readBytes() })
                // The index row names the file as the media index holds it.
                val (path, name) = placeOf(checkNotNull(inserted))
                index.volume().rows = listOf(
                    row(store, "Bravo", path = path, name = name, artist = "Artist 2", album = "Album 2", durationMs = 2_000),
                )
                val id = runBlocking {
                    Library.sync(context).sync()
                    Library.sync(context).awaitIdle()
                    Library.database(context).library().files().single { it.mediaStoreId == store }.id
                }
                bravo = checkNotNull(SongList.songsById(context, listOf(id))[id]) { "No song $id" }
            } catch (e: Throwable) {
                // JUnit does not call after() when before() fails.
                after()
                throw e
            }
        }

        override fun after() {
            inserted?.let { uri -> runCatching { context.contentResolver.delete(uri, null, null) } }
            inserted = null
        }
    }

    private val songs = SongSourceRule {
        listOf(
            // IDs the test's library does not hold, so that Bravo's file does not stand behind Alpha too.
            SongSourceRule.song(1, "Alpha", PlaybackTesting.LONG_FIXTURE).copy(id = ALPHA_ID),
            bravo,
        )
    }

    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain =
        RuleChain.outerRule(GrantAudioPermission).around(LibraryRule { index }).around(libraryFile).around(songs).around(compose)

    private lateinit var controller: MediaController

    @Before
    fun connect() {
        controller = connectController()
    }

    @After
    fun disconnect() {
        controller.stopAndRelease()
    }

    private fun text(id: Int) = compose.activity.getString(id)

    private val inMiniPlayer = hasAnyAncestor(hasTestTag(PlayerTags.MINI_PLAYER))
    private val inNowPlaying = hasAnyAncestor(hasTestTag(PlayerTags.NOW_PLAYING))
    private val cover = hasTestTag(PlayerTags.COVER)
    private val inSongList = hasAnyAncestor(hasTestTag(SongsTags.LIST))

    private fun hasClickLabel(label: String) =
        SemanticsMatcher("click label \"$label\"") { it.config.getOrNull(SemanticsActions.OnClick)?.label == label }

    /** Taps [title] in the list and pauses once it plays, so that nothing moves on screen. */
    private fun playAndPause(title: String) {
        /*
         * A restored mini player can show the same title as the list (docs/playback.md §4.4); only the list row is
         * the tap target here.
         */
        compose.waitUntilExactlyOneExists(hasText(title) and inSongList, timeoutMillis = 10_000)
        compose.onNode(hasText(title) and inSongList).performClick()
        controller.waitUntil("$title plays") { isPlaying && mediaMetadata.title == title }
        onMain { controller.pause() }
        compose.waitUntilExactlyOneExists(hasTestTag(PlayerTags.MINI_PLAYER), timeoutMillis = 10_000)
    }

    private fun openNowPlaying() {
        compose.onNode(hasClickLabel(text(R.string.player_open_now_playing))).performClick()
        compose.waitUntilExactlyOneExists(hasTestTag(PlayerTags.NOW_PLAYING), timeoutMillis = 10_000)
    }

    private fun nowPlayingBounds(): Rect =
        compose.onNodeWithTag(PlayerTags.NOW_PLAYING).getBoundsInRoot().let { Rect(it.left.value, it.top.value, it.right.value, it.bottom.value) }

    private fun back(event: (dispatcher: androidx.activity.OnBackPressedDispatcher) -> Unit) =
        compose.runOnUiThread { event(compose.activity.onBackPressedDispatcher) }

    private fun gesture(progress: Float) = BackEventCompat(10f, 800f, progress, BackEventCompat.EDGE_LEFT)

    @Test
    fun nowPlayingOpensLyricsAndExplainsWhenNoLocalTextIsAvailable() =
        withStockPlayerTheme(context, "now_playing_panel_", "ui_canvas_") {
            playAndPause("Alpha")
            openNowPlaying()
            compose.onNodeWithTag(PlayerTags.MORE).performScrollTo().performClick()
            compose.onNodeWithTag("lyrics-menu").assertIsDisplayed().performClick()
            compose.waitUntilExactlyOneExists(hasTestTag("lyrics-empty"), timeoutMillis = 10_000)
            compose.onNodeWithTag("lyrics-sheet").assertIsDisplayed()
            compose.onNodeWithTag("lyrics-folder-access").assertIsDisplayed()
            assertThat(onMain { controller.playWhenReady }).isFalse()
        }

    @Test
    fun synchronizedLyricsSeekWithTheOffsetAndClearOnTrackChange() =
        withStockPlayerTheme(context, "now_playing_panel_", "ui_canvas_") {
            withLyricsTimingFixture("pim27-now-playing.mp3") { tagged ->
                onMain {
                    controller.pause()
                    controller.setMediaItem(MediaItem.fromUri(Uri.fromFile(tagged)))
                    controller.prepare()
                }
                controller.waitUntil("the tagged track is ready") { playbackState == Player.STATE_READY }
                openNowPlaying()
                compose.onNodeWithTag(PlayerTags.MORE).performScrollTo().performClick()
                compose.onNodeWithTag("lyrics-menu").performClick()
                compose.waitUntilExactlyOneExists(hasText("Second line"), timeoutMillis = 15_000)
                compose.onNodeWithText("First line").assertIsSelected()
                compose.onNodeWithTag("lyrics-offset-later").performClick()
                waitForLyricsOffset(100)
                compose.onNodeWithText("Second line").performClick()
                controller.waitUntil("the player is paused exactly at the cue plus the 100 ms delay") {
                    !playWhenReady && currentPosition == 1_123L
                }
                compose.onNodeWithText("Second line").assertIsSelected()

                Espresso.pressBack()
                compose.waitUntilDoesNotExist(hasTestTag("lyrics-sheet"))
                compose.onNodeWithTag(PlayerTags.MORE).performScrollTo().performClick()
                compose.onNodeWithTag("lyrics-menu").performClick()
                compose.waitUntilExactlyOneExists(hasText("Second line"), timeoutMillis = 15_000)
                onMain { controller.seekTo(0L) }
                controller.waitUntil("the player returns to the start") { currentPosition == 0L }
                compose.onNodeWithText("Second line").performClick()
                controller.waitUntil("the reopened sheet seeks using the saved 100 ms delay") {
                    !playWhenReady && currentPosition == 1_123L
                }
                compose.onNodeWithText("Second line").assertIsSelected()

                onMain { controller.setMediaItem(fileItem(PlaybackTesting.LONG_FIXTURE)); controller.prepare() }
                compose.waitUntilExactlyOneExists(hasTestTag("lyrics-empty"), timeoutMillis = 15_000)
                compose.onNodeWithText("Second line").assertDoesNotExist()
            }
        }

    @Test
    fun lyricsOffsetsAddAcrossScopesAndEachScopeResetsIndependently() =
        withStockPlayerTheme(context, "now_playing_panel_", "ui_canvas_") {
            withLyricsTimingFixture("pim27-timing-scopes.mp3", PlaybackTesting.LONG_FIXTURE) { tagged ->
                onMain {
                    controller.pause()
                    controller.setMediaItem(MediaItem.fromUri(Uri.fromFile(tagged)))
                    controller.prepare()
                }
                controller.waitUntil("the timed track is ready while paused") { playbackState == Player.STATE_READY && !playWhenReady }
                openNowPlaying()
                compose.onNodeWithTag(PlayerTags.MORE).performScrollTo().performClick()
                compose.onNodeWithTag("lyrics-menu").performClick()
                compose.waitUntilExactlyOneExists(hasText("Second line"), timeoutMillis = 15_000)
                compose.onNodeWithTag("lyrics-offset-output").assertIsNotEnabled()

                onMain { controller.play() }
                controller.waitUntil("audio plays before checking its route") { isPlaying && currentPosition >= 100L }
                eventually("the playback service publishes its actual audio output") { PlaybackService.lyricsAudioOutput.value != null }
                onMain { controller.pause() }
                controller.waitUntil("playback pauses with a known route") { playbackState == Player.STATE_READY && !playWhenReady }
                compose.waitUntilExactlyOneExists(hasTestTag("lyrics-offset-output") and isEnabled(), timeoutMillis = 10_000)

                compose.onNodeWithTag("lyrics-offset-later").performClick()
                waitForLyricsOffset(100)
                compose.onNodeWithTag("lyrics-offset-track").performClick()
                compose.onNodeWithTag("lyrics-offset-later").performClick()
                waitForLyricsOffset(200)
                compose.onNodeWithTag("lyrics-offset-output").performClick()
                compose.onNodeWithTag("lyrics-offset-earlier").performClick()
                waitForLyricsOffset(100)
                compose.onNodeWithText("Second line").performClick()
                controller.waitUntil("the timestamp uses the combined 100 ms offset") { currentPosition == 1_123L && !playWhenReady }
                compose.onNodeWithText("Second line").assertIsSelected()

                compose.onNodeWithTag("lyrics-offset-reset").performClick()
                waitForLyricsOffset(200)
                compose.onNodeWithTag("lyrics-offset-track").performClick()
                compose.onNodeWithTag("lyrics-offset-reset").performClick()
                waitForLyricsOffset(100)
                compose.onNodeWithTag("lyrics-offset-global").performClick()
                compose.onNodeWithTag("lyrics-offset-reset").performClick()
                waitForLyricsOffset(0)
                onMain { controller.stop() }
                compose.waitUntilExactlyOneExists(hasTestTag("lyrics-offset-output") and isNotEnabled(), timeoutMillis = 10_000)
            }
        }

    private fun waitForLyricsOffset(offset: Int) = compose.waitUntilExactlyOneExists(
        hasTestTag("lyrics-offset-effective") and hasText(compose.activity.getString(R.string.lyrics_timing_effective, offset)),
        timeoutMillis = 10_000,
    )

    private fun withLyricsTimingFixture(name: String, audioAsset: String = PlaybackTesting.SHORT_FIXTURE, test: (File) -> Unit) {
        val tagged = TaggerTesting.withUserText(
            name, mapOf("LYRICS" to "[00:00.00]First line\n[00:01.023]Second line"), audioAsset,
        )
        try {
            val settingsFile = SettingsFiles.settings(context)
            val timing = LyricsTimingSettings(context)
            val offsets = TrackLyricsOffsets(UserData.database(context))
            val contentKey = runBlocking {
                checkNotNull(EmbeddedLyricsSource(context).read(Uri.fromFile(tagged), tagged.name)?.contentKey)
            }
            val (savedGlobal, savedTrack, savedOutputs) = runBlocking {
                Triple(settingsFile.data.first()[LyricsTimingSettings.GLOBAL], offsets.observe(contentKey).first(), timing.perOutput.first())
            }
            try {
                runBlocking {
                    timing.adjustGlobal(null)
                    offsets.adjust(contentKey, null)
                    savedOutputs.keys.forEach { timing.adjustOutput(it, null) }
                }
                test(tagged)
            } finally {
                runBlocking {
                    SettingsFiles.edit(settingsFile) {
                        if (savedGlobal == null) it.remove(LyricsTimingSettings.GLOBAL)
                        else it[LyricsTimingSettings.GLOBAL] = savedGlobal
                    }
                    offsets.adjust(contentKey, null)
                    if (savedTrack != 0) offsets.adjust(contentKey, savedTrack)
                    savedOutputs.forEach { (output, offset) ->
                        timing.adjustOutput(output, null)
                        if (offset != 0) timing.adjustOutput(output, offset)
                    }
                }
            }
        } finally {
            tagged.delete()
        }
    }

    @Test
    fun localNowPlayingMoreMenuOpensPlaybackOptions() = withPlaybackOptionsFixture {
        withStockPlayerTheme(context, "now_playing_panel_", "ui_canvas_") {
            playAndPause("Alpha")
            openNowPlaying()
            openPlaybackOptions()

            val speed = compose.onNodeWithTag("playback-options-speed")
            val pitch = compose.onNodeWithTag("playback-options-pitch")
            val silence = compose.onNodeWithTag("playback-options-skip-silence")
            val third = 2.0.pow(3.0 / 12.0).toFloat()
            onMain { controller.playbackParameters = PlaybackParameters(1.61f, third) }
            compose.waitUntil(5_000) {
                speed.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current == 161f
            }
            speed.performSemanticsAction(SemanticsActions.SetProgress) { it(140f) }
            controller.waitUntil("the sheet updates speed and preserves pitch") {
                playbackParameters == PlaybackParameters(1.4f, third)
            }
            pitch.performSemanticsAction(SemanticsActions.SetProgress) { it(-12f) }
            controller.waitUntil("the sheet updates pitch and preserves speed") {
                playbackParameters == PlaybackParameters(1.4f, 0.5f)
            }

            silence.assertIsOff().performClick()
            compose.waitUntil(5_000) { playbackOptions().skipSilence }
            silence.assertIsOn()
            compose.onNodeWithTag("playback-options-reset").performScrollTo().performClick()
            controller.waitUntil("the sheet resets speed and pitch") { playbackParameters == PlaybackParameters.DEFAULT }
            compose.waitUntil(5_000) { playbackOptions() == PlaybackOptions.DEFAULT }
            silence.assertIsOff()
        }
    }

    @Test
    fun keyboardChangesPitchByOneSemitone() = withPlaybackOptionsFixture {
        withStockPlayerTheme(context, "now_playing_panel_", "ui_canvas_") {
            playAndPause("Alpha")
            openNowPlaying()
            openPlaybackOptions()
            val pitch = compose.onNodeWithTag("playback-options-pitch")
            pitch.performSemanticsAction(SemanticsActions.RequestFocus)
            pitch.performKeyInput { pressKey(Key.DirectionRight) }
            val oneSemitoneUp = 2.0.pow(1.0 / 12.0).toFloat()
            controller.waitUntil("right arrow raises pitch by one semitone") {
                playbackParameters == PlaybackParameters(1f, oneSemitoneUp)
            }
            assertThat(playbackOptions()).isEqualTo(PlaybackOptions(pitchSemitones = 1))
        }
    }

    @Test
    fun bothGestureSurfacesChangeSavedSpeedFromActualPlaybackAndKeepPitch() = withPlaybackOptionsFixture {
        withStockPlayerTheme(context, "now_playing_panel_", "bottom_navigation_", "ui_canvas_") {
            val profile = UiGestureProfile()
                .editSurface(UiSurface.BOTTOM_NAVIGATION, UiSurfaceGestures().assign(
                    stockGesture("nav:library", UiBuiltInGesture.SWIPE_UP, UiGestureAction(UiGestureActionId.SPEED_UP)),
                ))
                .editSurface(UiSurface.NOW_PLAYING, UiSurfaceGestures().assign(
                    stockGesture("now:cover", UiBuiltInGesture.SWIPE_UP, UiGestureAction(UiGestureActionId.SPEED_DOWN)),
                ))
            runBlocking {
                SettingsFiles.edit(SettingsFiles.settings(context)) {
                    UiCanvasSettings.store(it, ThemeMode.SYSTEM.stored, UiThemeCanvases(emptyMap(), profile))
                }
            }
            playAndPause("Alpha")
            onMain { controller.playbackParameters = PlaybackParameters(1.33f, 1.2f) }
            compose.onNodeWithTag(BottomBarTags.LIBRARY).performTouchInput {
                swipe(center, center - Offset(0f, 64.dp.toPx()))
            }
            controller.waitUntil("the bottom bar gesture changes speed") { playbackParameters == PlaybackParameters(1.43f, 1.2f) }
            assertThat(playbackOptions()).isEqualTo(PlaybackOptions(speedPercent = 143))

            openNowPlaying()
            compose.onNode((cover or hasTestTag(PlayerTags.COVER_PLACEHOLDER)) and inNowPlaying, useUnmergedTree = true)
                .performTouchInput { swipe(Offset(center.x, height * 0.9f), Offset(center.x, height * 0.1f)) }
            controller.waitUntil("the Now Playing gesture changes speed") { playbackParameters == PlaybackParameters(1.33f, 1.2f) }
            assertThat(playbackOptions()).isEqualTo(PlaybackOptions(speedPercent = 133))
            openPlaybackOptions()
            val speed = compose.onNodeWithTag("playback-options-speed")
            assertThat(speed.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current).isEqualTo(133f)
        }
    }

    @Test
    fun playbackOptionsExposeReplayGainAndTransportFades() = withPlaybackOptionsFixture {
        playAndPause("Alpha")
        openNowPlaying()
        openPlaybackOptions()

        val mode = compose.onNodeWithTag("playback-options-gain-mode")
        mode.performScrollTo().performClick()
        compose.onNodeWithTag("playback-options-gain-album").performClick()
        compose.waitUntil(timeoutMillis = 5_000) { playbackOptions().replayGain.mode == ReplayGainMode.ALBUM }
        compose.onNodeWithTag("playback-options-gain-preamp", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        val clipping = compose.onNodeWithTag("playback-options-gain-protection")
        clipping.performScrollTo().assertIsOn().performClick()
        compose.waitUntil(timeoutMillis = 5_000) {
            clipping.fetchSemanticsNode().config[SemanticsProperties.ToggleableState] == ToggleableState.Off
        }
        val fades = compose.onNodeWithTag("playback-options-transport-fades")
        fades.performScrollTo().assertIsOff().performClick()
        compose.waitUntil(timeoutMillis = 5_000) {
            fades.fetchSemanticsNode().config[SemanticsProperties.ToggleableState] == ToggleableState.On
        }
        compose.onNodeWithTag("playback-options-reset").performScrollTo().performClick()
        compose.waitUntil(timeoutMillis = 5_000) { playbackOptions() == PlaybackOptions.DEFAULT }
    }

    @Test
    fun theNowPlayingEqualizerOpensSimpleModeAndSharesSettingsWithAdvancedMode() = withPlaybackOptionsFixture {
        withStockPlayerTheme(context, "now_playing_panel_", "ui_canvas_", "equalizer_") {
            playAndPause("Alpha")
            openNowPlaying()
            compose.onNode(hasContentDescription(text(R.string.player_equalizer)) and inNowPlaying)
                .performScrollTo().performClick()
            compose.onNodeWithTag("equalizer-sheet").assertIsDisplayed()
            val modeTag = "equalizer-advanced"
            val enabledTag = "equalizer-enabled"
            compose.waitUntilExactlyOneExists(hasTestTag(modeTag), timeoutMillis = 5_000)
            compose.waitUntilExactlyOneExists(hasTestTag(enabledTag), timeoutMillis = 5_000)
            val mode = compose.onNodeWithTag(modeTag)
            val enabled = compose.onNodeWithTag(enabledTag)
            mode.assertIsOff()
            enabled.assertIsOff().performClick()
            waitForEqualizerSwitch(enabledTag, ToggleableState.On)
            mode.performClick()
            waitForEqualizerSwitch(modeTag, ToggleableState.On)
            enabled.assertIsOn()
            mode.performClick()
            waitForEqualizerSwitch(modeTag, ToggleableState.Off)
            enabled.assertIsOn()
        }
    }

    private fun waitForEqualizerSwitch(tag: String, state: ToggleableState) = compose.waitUntilExactlyOneExists(
        hasTestTag(tag) and SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, state),
        timeoutMillis = 5_000,
    )

    @Test
    fun rotatingKeepsTheEqualizerPresetNameDraft() =
        withStockPlayerTheme(context, "now_playing_panel_", "ui_canvas_", "equalizer_") {
            val scenario = compose.activityRule.scenario
            var originalOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            scenario.onActivity { originalOrientation = it.requestedOrientation }
            try {
                rotate(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, Configuration.ORIENTATION_PORTRAIT)
                playAndPause("Alpha")
                openNowPlaying()
                compose.onNode(hasContentDescription(text(R.string.player_equalizer)) and inNowPlaying)
                    .performScrollTo().performClick()
                compose.onNodeWithTag("equalizer-preset").performScrollTo().performClick()
                compose.onNodeWithTag("equalizer-save-new").performClick()
                compose.onNodeWithTag("equalizer-preset-name").performTextReplacement("Landscape draft")

                rotate(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, Configuration.ORIENTATION_LANDSCAPE)

                compose.waitUntilExactlyOneExists(hasTestTag("equalizer-preset-name") and hasText("Landscape draft"), 5_000)
                compose.onNodeWithTag("equalizer-preset-save").performClick()
                val store = EqualizerStore(context)
                compose.waitUntil(5_000) { runBlocking { store.states.first().presets.any { it.name == "Landscape draft" } } }
            } finally {
                scenario.onActivity { it.requestedOrientation = originalOrientation }
            }
        }

    private fun openPlaybackOptions() {
        compose.onNodeWithTag(PlayerTags.MORE).performScrollTo().performClick()
        compose.onNodeWithTag("playback-options-menu").assertIsDisplayed().performClick()
        compose.onNodeWithTag("playback-options-sheet").assertIsDisplayed()
    }

    private fun playbackOptions(): PlaybackOptions = runBlocking { PlaybackOptionsStore(context).current() }

    private fun withPlaybackOptionsFixture(test: () -> Unit) {
        val previous = playbackOptions()
        val file = SettingsFiles.settings(context)
        try {
            runBlocking { SettingsFiles.edit(file) { PlaybackOptionsStore.store(it, PlaybackOptions.DEFAULT) } }
            onMain { controller.playbackParameters = PlaybackParameters.DEFAULT }
            test()
        } finally {
            runBlocking { SettingsFiles.edit(file) { PlaybackOptionsStore.store(it, previous) } }
            onMain { controller.playbackParameters = PlaybackParameters.DEFAULT }
        }
    }

    @Test
    fun swipingNowPlayingUsesTheRealQueueInBothDirections() {
        playAndPause("Alpha")
        openNowPlaying()
        val art = compose.onNode((cover or hasTestTag(PlayerTags.COVER_PLACEHOLDER)) and inNowPlaying)
        art.performTouchInput {
            swipe(Offset(width * 0.82f, centerY), Offset(width * 0.18f, centerY), durationMillis = 340)
        }
        controller.waitUntil("A left swipe advances to Bravo") { mediaMetadata.title == "Bravo" }
        compose.waitUntilExactlyOneExists(hasText("Bravo") and inNowPlaying, timeoutMillis = 5_000)
        art.performTouchInput {
            swipe(Offset(width * 0.18f, centerY), Offset(width * 0.82f, centerY), durationMillis = 340)
        }
        controller.waitUntil("A right swipe returns to Alpha") { mediaMetadata.title == "Alpha" }
        compose.waitUntilExactlyOneExists(hasText("Alpha") and inNowPlaying, timeoutMillis = 5_000)
    }

    @Test
    fun releasingTheQueuePreviewKeepsNowPlayingUnderTheQueue() {
        playAndPause("Alpha")
        openNowPlaying()
        val art = compose.onNode((cover or hasTestTag(PlayerTags.COVER_PLACEHOLDER)) and inNowPlaying)
        art.performTouchInput {
            down(center)
            moveTo(center + Offset(0f, height * 0.45f))
        }
        compose.onNodeWithTag(QueueTags.LIST).assertDoesNotExist()
        art.performTouchInput { up() }
        compose.waitUntilExactlyOneExists(hasTestTag(QueueTags.LIST), timeoutMillis = 5_000)
        compose.onNodeWithTag(QueueTags.LIST).assertIsDisplayed()
        assertThat(onMain { controller.mediaMetadata.title.toString() }).isEqualTo("Alpha")
        back { it.onBackPressed() }
        compose.onNodeWithTag(PlayerTags.NOW_PLAYING).assertIsDisplayed()
        compose.onNodeWithTag(QueueTags.LIST).assertDoesNotExist()
    }

    @Test
    fun libraryWorkspaceEditsTheListAndBarsOnTheSameCanvas() =
        withStockPlayerTheme(context, "ui_canvas_") {
            playAndPause("Alpha")
            compose.onNodeWithTag(BottomBarTags.FIX).performTouchInput { longClick() }
            compose.onNodeWithTag("ui_edit_library_workspace").performClick()

            listOf("toolbar", "tabs", "content", "mini_player", "navigation").forEach { component ->
                compose.onNodeWithTag("ui_component_workspace:" + component).assertExists()
            }
            compose.onNodeWithTag("ui_component_workspace:tabs").performClick()
            compose.onNodeWithTag("ui_edit_inspect").performClick()
            compose.onNodeWithTag("ui_edit_tabs_vertical").performScrollTo().performClick()
            compose.onNodeWithTag("ui_edit_apply_properties").performClick()

            val content = compose.onNodeWithTag("ui_component_workspace:content")
            val oldHeight = content.fetchSemanticsNode().boundsInRoot.height
            content.performClick()
            compose.onNodeWithTag("ui_resize_workspace:content:top").performTouchInput {
                swipe(center, center + Offset(0f, 32.dp.toPx()), durationMillis = 420)
            }
            assertThat(content.fetchSemanticsNode().boundsInRoot.height).isLessThan(oldHeight)
            compose.onNodeWithTag("ui_edit_done").performClick()
            compose.waitUntilDoesNotExist(hasTestTag("ui_edit_done"), timeoutMillis = 5_000)
            val saved = runBlocking { UiCanvasSettings(context).state.first().layouts.panels.getValue(UiSurface.LIBRARY_WORKSPACE) }
            assertThat(saved.items.first { it.id == "workspace:tabs" }.style.tabDirection).isEqualTo(UiTabDirection.VERTICAL)
            assertThat(saved.items.any { it.id == "workspace:content" }).isTrue()
            compose.onNode(hasText("Alpha") and inSongList).assertIsDisplayed()
        }

    @Test
    fun theBottomBarCanEnterFreeEditAndItsButtonsStillNavigateAfterSaving() =
        withStockPlayerTheme(context, "bottom_navigation_", "ui_canvas_") {
            compose.onNodeWithTag(BottomBarTags.FIX).performTouchInput { longClick() }
            compose.onNodeWithTag("ui_edit_mode").performClick()
            compose.waitUntilExactlyOneExists(hasTestTag("ui_canvas"), timeoutMillis = 5_000)
            compose.onNodeWithTag("ui_component_nav:fix").performTouchInput { click() }
            compose.onNodeWithTag("ui_edit_hide").performClick()
            compose.onNodeWithTag("ui_edit_done").performClick()
            compose.waitUntilDoesNotExist(hasTestTag("ui_edit_done"), timeoutMillis = 5_000)

            compose.onNodeWithTag("ui_component_nav:fix").assertDoesNotExist()
            compose.onNodeWithTag(BottomBarTags.LIBRARY).assertIsSelected()
            compose.onNodeWithTag(BottomBarTags.SEARCH).performClick()
            compose.waitUntilExactlyOneExists(hasTestTag(SearchTags.FIELD), timeoutMillis = 5_000)
        }

    @Test
    fun rotatingSuspendsThePortraitDraftAndSavesTheLandscapeDraftSeparately() =
        withStockPlayerTheme(context, "bottom_navigation_", "ui_canvas_") {
            val scenario = compose.activityRule.scenario
            var originalOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            scenario.onActivity { originalOrientation = it.requestedOrientation }
            fun editNavigation() {
                compose.onNodeWithTag(BottomBarTags.FIX).performTouchInput { longClick() }
                compose.onNodeWithTag("ui_edit_mode").performClick()
                compose.waitUntilExactlyOneExists(hasTestTag("ui_edit_done"), timeoutMillis = 5_000)
            }
            try {
                rotate(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, Configuration.ORIENTATION_PORTRAIT)
                editNavigation()
                compose.onNodeWithTag("ui_component_nav:fix").performClick()
                compose.onNodeWithTag("ui_edit_hide").performClick()

                rotate(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, Configuration.ORIENTATION_LANDSCAPE)
                compose.onNodeWithTag("ui_edit_done").assertDoesNotExist()
                editNavigation()
                compose.onNodeWithTag("ui_component_nav:search").performClick()
                compose.onNodeWithTag("ui_edit_hide").performClick()
                compose.onNodeWithTag("ui_edit_done").performClick()
                compose.waitUntilDoesNotExist(hasTestTag("ui_edit_done"), timeoutMillis = 5_000)
                compose.onNodeWithTag(BottomBarTags.SEARCH).assertDoesNotExist()
                compose.onNodeWithTag(BottomBarTags.FIX).assertIsDisplayed()

                rotate(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, Configuration.ORIENTATION_PORTRAIT)
                compose.waitUntilExactlyOneExists(hasTestTag("ui_edit_done"), timeoutMillis = 5_000)
                compose.onNodeWithTag("ui_component_nav:fix").assertDoesNotExist()
                compose.onNodeWithTag("ui_component_nav:search").assertIsDisplayed()
                compose.onNodeWithTag("ui_edit_done").performClick()
                compose.waitUntilDoesNotExist(hasTestTag("ui_edit_done"), timeoutMillis = 5_000)
                compose.onNodeWithTag(BottomBarTags.FIX).assertDoesNotExist()
                compose.onNodeWithTag(BottomBarTags.SEARCH).assertIsDisplayed()
            } finally {
                scenario.onActivity { it.requestedOrientation = originalOrientation }
            }
        }

    @Test
    fun aWideLandscapeLibraryKeepsTheTabsBesideTheSongList() =
        withStockPlayerTheme(context, "library_panel_", "ui_canvas_", "bottom_navigation_") {
            val scenario = compose.activityRule.scenario
            var originalOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            scenario.onActivity { originalOrientation = it.requestedOrientation }
            try {
                rotate(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, Configuration.ORIENTATION_LANDSCAPE)
                compose.waitUntilExactlyOneExists(hasTestTag(SongsTags.LIST), timeoutMillis = 10_000)
                val tabs = compose.onNodeWithTag(LibraryTags.TABS).getBoundsInRoot()
                val songs = compose.onNodeWithTag(SongsTags.LIST).getBoundsInRoot()
                assertThat(tabs.right).describedAs("the library tabs end before the song list").isLessThanOrEqualTo(songs.left)
                assertThat(tabs.bottom).describedAs("the library tabs share a row with the song list").isGreaterThan(songs.top)
            } finally {
                scenario.onActivity { it.requestedOrientation = originalOrientation }
            }
        }

    @Test
    fun rotatingNowPlayingKeepsTheTrackAndMovesTheCoverBesideItsTitle() =
        withStockPlayerTheme(context, "now_playing_panel_", "ui_canvas_") {
            val scenario = compose.activityRule.scenario
            var originalOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            scenario.onActivity { originalOrientation = it.requestedOrientation }
            try {
                rotate(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, Configuration.ORIENTATION_PORTRAIT)
                playAndPause("Alpha")
                openNowPlaying()

                rotate(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, Configuration.ORIENTATION_LANDSCAPE)

                val artwork = compose.onNode(
                    (cover or hasTestTag(PlayerTags.COVER_PLACEHOLDER)) and inNowPlaying,
                    useUnmergedTree = true,
                )
                    .assertIsDisplayed().getBoundsInRoot()
                val title = compose.onNode(hasText("Alpha") and inNowPlaying).assertIsDisplayed().getBoundsInRoot()
                assertThat(artwork.right).describedAs("the cover ends before the playing track's title")
                    .isLessThan(title.left)
                assertThat(artwork.bottom).isGreaterThan(title.top)
                onMain { assertThat(controller.mediaMetadata.title).isEqualTo("Alpha") }
            } finally {
                scenario.onActivity { it.requestedOrientation = originalOrientation }
            }
        }

    @Test
    fun anAbsoluteLandscapeWorkspaceStartsInsideTheSystemInsets() =
        withStockPlayerTheme(context, "library_panel_", "ui_canvas_") {
            val scenario = compose.activityRule.scenario
            var originalOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            scenario.onActivity { originalOrientation = it.requestedOrientation }
            val orientation = ThemeLayoutOrientation.LANDSCAPE
            try {
                val theme = AppearanceSettings(context).read(orientation).themeId
                val layout = UiCanvasLayout(listOf(UiCanvasItem("workspace:toolbar", UiCanvasBounds(0, 0, 800, 200))))
                assertThat(runBlocking { UiCanvasSettings(context).save(theme, UiSurface.LIBRARY_WORKSPACE, layout, orientation) }).isTrue()
                rotate(ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE, Configuration.ORIENTATION_LANDSCAPE)
                compose.waitUntilExactlyOneExists(hasTestTag("ui_component_workspace:toolbar"), timeoutMillis = 5_000)
                var safeTop = 0
                var safeLeft = 0
                scenario.onActivity {
                    val root = ViewCompat.getRootWindowInsets(it.window.decorView)
                    val safe = root?.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                    safeTop = checkNotNull(safe).top
                    safeLeft = safe.left
                }
                val toolbar = compose.onNodeWithTag("ui_component_workspace:toolbar").fetchSemanticsNode().boundsInRoot
                assertThat(toolbar.top).describedAs("the canvas starts below the system bars").isGreaterThanOrEqualTo(safeTop.toFloat())
                assertThat(toolbar.left).describedAs("the canvas starts past the inset on the left").isGreaterThanOrEqualTo(safeLeft.toFloat())
            } finally {
                scenario.onActivity { it.requestedOrientation = originalOrientation }
            }
        }

    @Test
    fun aLandscapeLibraryKeepsTabsReachableWithTheMiniPlayerVisible() =
        withStockPlayerTheme(context, "library_panel_", "ui_canvas_", "bottom_navigation_") {
            val scenario = compose.activityRule.scenario
            var originalOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            scenario.onActivity { originalOrientation = it.requestedOrientation }
            try {
                playAndPause("Alpha")
                rotate(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, Configuration.ORIENTATION_LANDSCAPE)
                compose.onNodeWithTag(PlayerTags.MINI_PLAYER).assertIsDisplayed()
                val folders = compose.onNode(hasText(text(R.string.tab_folders)) and hasAnyAncestor(hasTestTag(LibraryTags.TABS)))
                folders.performScrollTo().assertIsDisplayed().performClick()
                folders.assertIsSelected()
            } finally {
                scenario.onActivity { it.requestedOrientation = originalOrientation }
            }
        }

    @Test
    fun rotatingKeepsTheQueueOpenAndReturnsToNowPlaying() =
        withStockPlayerTheme(context, "now_playing_panel_", "ui_canvas_", "bottom_navigation_") {
            val scenario = compose.activityRule.scenario
            var originalOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            scenario.onActivity { originalOrientation = it.requestedOrientation }
            try {
                rotate(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, Configuration.ORIENTATION_PORTRAIT)
                playAndPause("Alpha")
                onMain { controller.seekTo(500) }
                openNowPlaying()
                compose.onNode(hasContentDescription(text(R.string.queue_open)) and inNowPlaying).performClick()
                compose.waitUntilExactlyOneExists(hasTestTag(QueueTags.LIST), timeoutMillis = 5_000)
                val trackCount = onMain { controller.mediaItemCount }

                rotate(ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE, Configuration.ORIENTATION_LANDSCAPE)
                compose.onNodeWithTag(QueueTags.LIST).assertIsDisplayed()
                assertThat(onMain { controller.mediaMetadata.title.toString() }).isEqualTo("Alpha")
                assertThat(onMain { controller.mediaItemCount }).isEqualTo(trackCount)
                assertThat(onMain { controller.currentPosition }).isEqualTo(500L)

                back { it.onBackPressed() }
                compose.waitUntilExactlyOneExists(hasTestTag(PlayerTags.NOW_PLAYING), timeoutMillis = 5_000)
                compose.onNodeWithTag(PlayerTags.NOW_PLAYING).assertIsDisplayed()
            } finally {
                scenario.onActivity { it.requestedOrientation = originalOrientation }
            }
        }

    @Test
    fun fixSummaryAndQueueAreOnTheSameScrollableSurfaceInLandscape() =
        withStockPlayerTheme(context, "ui_canvas_", "bottom_navigation_") {
            val scenario = compose.activityRule.scenario
            var originalOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            scenario.onActivity { originalOrientation = it.requestedOrientation }
            try {
                playAndPause("Alpha")
                rotate(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, Configuration.ORIENTATION_LANDSCAPE)
                compose.onNodeWithTag(BottomBarTags.FIX).performClick()
                compose.waitUntilExactlyOneExists(hasTestTag(FixTags.LIST), timeoutMillis = 5_000)
                val list = compose.onNodeWithTag(FixTags.LIST)
                list.performScrollToNode(hasTestTag(FixTags.NEEDS_ATTENTION))
                compose.onNodeWithTag(FixTags.NEEDS_ATTENTION).assertIsDisplayed()
                list.performScrollToNode(hasTestTag(FixTags.COUNTERS))
                compose.onNodeWithTag(FixTags.COUNTERS).assertIsDisplayed()
            } finally {
                scenario.onActivity { it.requestedOrientation = originalOrientation }
            }
        }

    private fun rotate(request: Int, expected: Int) {
        val scenario = compose.activityRule.scenario
        scenario.onActivity { it.requestedOrientation = request }
        compose.waitUntil(timeoutMillis = 10_000) {
            var actual = Configuration.ORIENTATION_UNDEFINED
            scenario.onActivity { actual = it.resources.configuration.orientation }
            actual == expected
        }
        compose.waitForIdle()
    }

    @Test
    fun aBorrowedQueueButtonCanRunItsOriginalActionFromAReboundGesture() =
        withStockPlayerTheme(context, "bottom_navigation_", "ui_canvas_") {
            val surface = UiSurface.BOTTOM_NAVIGATION
            val borrowedQueue = "now:queue"
            val binding = stockGesture(
                borrowedQueue, UiBuiltInGesture.SWIPE_UP,
                UiGestureAction(UiGestureActionId.STOCK_CLICK, targetId = borrowedQueue),
            )
            val profile = UiGestureProfile().editSurface(surface, UiSurfaceGestures().assign(binding))
            val layout = UiCanvasLayout(
                listOf(UiCanvasItem(borrowedQueue, UiCanvasBounds(800, 0, 190, 180))),
                hiddenStock = emptySet(),
            )
            runBlocking {
                SettingsFiles.edit(SettingsFiles.settings(context)) {
                    UiCanvasSettings.store(it, ThemeMode.SYSTEM.stored, UiThemeCanvases(mapOf(surface to layout), profile))
                }
            }
            val button = "ui_component_$borrowedQueue"
            compose.waitUntilExactlyOneExists(hasTestTag(button), timeoutMillis = 5_000)
            compose.onNodeWithTag(button).performTouchInput {
                // The anchored item's height scales with the stock bar and its window insets.
                swipe(center, center - Offset(0f, 64.dp.toPx()))
            }
            compose.waitUntilExactlyOneExists(hasTestTag(QueueTags.LIST), timeoutMillis = 5_000)
        }

    @Test
    fun bottomBarActionsMoveHideAndRestoreWithoutLeavingTheCurrentPage() = withStockPlayerTheme(context, "bottom_navigation_") {
        fun hold(tag: String) = compose.onNodeWithTag(tag).performTouchInput { longClick() }
        val library = compose.onNodeWithTag(BottomBarTags.LIBRARY)
        val search = compose.onNodeWithTag(BottomBarTags.SEARCH)
        library.assertIsSelected()
        hold(BottomBarTags.SEARCH)
        compose.onNodeWithTag("bottom_nav_move").performClick()
        compose.onNodeWithTag("bottom_nav_move_to_library").performClick()
        compose.waitUntil(5_000) { search.getBoundsInRoot().left < library.getBoundsInRoot().left }
        library.assertIsSelected()

        hold(BottomBarTags.LIBRARY)
        compose.onNodeWithTag("bottom_nav_hide").performClick()
        compose.waitUntilDoesNotExist(hasTestTag(BottomBarTags.LIBRARY), timeoutMillis = 5_000)
        compose.onNodeWithTag(LibraryTags.TABS).assertExists()

        hold(BottomBarTags.FIX)
        compose.onNodeWithTag("bottom_nav_hide").performClick()
        compose.waitUntilDoesNotExist(hasTestTag(BottomBarTags.FIX), timeoutMillis = 5_000)
        hold(BottomBarTags.SEARCH)
        compose.onNodeWithTag("bottom_nav_hide").assertDoesNotExist()
        compose.onNodeWithTag("bottom_nav_add").performClick()
        compose.onNodeWithTag("bottom_nav_restore_library").performClick()
        compose.waitUntilExactlyOneExists(hasTestTag(BottomBarTags.LIBRARY), timeoutMillis = 5_000)
        library.assertIsSelected()
        search.performClick()
        compose.waitUntilExactlyOneExists(hasTestTag(SearchTags.FIELD), timeoutMillis = 5_000)
    }

    @Test
    fun eachThemeRecallsItsBottomNavigationAfterRecreation() = withStockPlayerTheme(context, "bottom_navigation_") {
        compose.onNodeWithTag(BottomBarTags.FIX).performTouchInput { longClick() }
        compose.onNodeWithTag("bottom_nav_hide").performClick()
        compose.waitUntilDoesNotExist(hasTestTag(BottomBarTags.FIX), timeoutMillis = 5_000)
        compose.activityRule.scenario.recreate()
        compose.waitUntilExactlyOneExists(hasTestTag("bottom_nav_recovery"), timeoutMillis = 5_000)
        compose.onNodeWithTag(BottomBarTags.FIX).assertDoesNotExist()
        Places.request(Places.FIX)
        compose.waitUntilExactlyOneExists(hasTestTag(FixTags.NEEDS_ATTENTION), timeoutMillis = 5_000)
        compose.onNodeWithTag(BottomBarTags.FIX).assertDoesNotExist()

        val appearance = AppearanceSettings(context)
        runBlocking { appearance.setTheme(ThemeMode.DARK) }
        compose.waitUntilExactlyOneExists(hasTestTag(BottomBarTags.FIX), timeoutMillis = 5_000)
        runBlocking { appearance.setTheme(ThemeMode.SYSTEM) }
        compose.waitUntilDoesNotExist(hasTestTag(BottomBarTags.FIX), timeoutMillis = 5_000)
        compose.onNodeWithTag("bottom_nav_recovery").performClick()
        compose.onNodeWithTag("bottom_nav_restore_fix").performClick()
        compose.waitUntilExactlyOneExists(hasTestTag(BottomBarTags.FIX), timeoutMillis = 5_000)
        compose.onNodeWithTag(BottomBarTags.FIX).assertIsSelected()
    }

    @Test
    fun aTappedSongBringsUpTheMiniPlayerWhichOpensNowPlaying() {
        playAndPause("Alpha")

        compose.onNode(hasClickLabel(text(R.string.player_open_now_playing))).assert(hasText("Alpha"))
        openNowPlaying()

        compose.onNodeWithText("Album 1").assertIsDisplayed()
        listOf("MP3", "128 kbit/s", "44.1 kHz").forEach { field ->
            compose.waitUntilExactlyOneExists(hasText(field) and inNowPlaying, timeoutMillis = 10_000)
        }
        back { it.onBackPressed() }
        compose.waitUntilDoesNotExist(hasTestTag(PlayerTags.NOW_PLAYING), timeoutMillis = 5_000)
        compose.onNodeWithTag(PlayerTags.MINI_PLAYER).assertIsDisplayed()
    }

    @Test
    fun thePredictiveBackGestureMovesNowPlayingAndCancellingKeepsIt() {
        playAndPause("Alpha")
        openNowPlaying()
        compose.waitForIdle()
        val full = nowPlayingBounds()

        back {
            it.dispatchOnBackStarted(gesture(0f))
            it.dispatchOnBackProgressed(gesture(0.5f))
        }
        compose.waitForIdle()
        assertThat(nowPlayingBounds()).isNotEqualTo(full)

        back { it.dispatchOnBackCancelled() }
        compose.waitUntil(timeoutMillis = 5_000) { nowPlayingBounds() == full }

        back {
            it.dispatchOnBackStarted(gesture(0f))
            it.dispatchOnBackProgressed(gesture(0.5f))
            it.onBackPressed()
        }
        compose.waitUntilDoesNotExist(hasTestTag(PlayerTags.NOW_PLAYING), timeoutMillis = 5_000)
        compose.onNodeWithTag(PlayerTags.MINI_PLAYER).assertIsDisplayed()
    }

    @Test
    fun backOnTheListIsLeftToTheSystem() {
        playAndPause("Alpha")
        openNowPlaying()
        assertThat(compose.runOnUiThread { compose.activity.onBackPressedDispatcher.hasEnabledCallbacks() }).isTrue()

        compose.onNode(hasContentDescription(text(R.string.player_close_now_playing))).performClick()
        compose.waitUntilDoesNotExist(hasTestTag(PlayerTags.NOW_PLAYING), timeoutMillis = 5_000)

        assertThat(compose.runOnUiThread { compose.activity.onBackPressedDispatcher.hasEnabledCallbacks() }).isFalse()
    }

    @Test
    fun theBottomBarReachesTheBottomEdgeAndTheMiniPlayerSitsAboveIt() {
        playAndPause("Alpha")
        val insets = compose.runOnUiThread { ViewCompat.getRootWindowInsets(compose.activity.window.decorView) }!!
        val navigationBarPx = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
        assumeTrue("this device has a navigation bar at the bottom", navigationBarPx > 0)
        val navigationBar: Dp = with(compose.density) { navigationBarPx.toDp() }

        val window = compose.onRoot().getBoundsInRoot()
        val bottomBar = compose.onNodeWithTag(BottomBarTags.BAR).getBoundsInRoot()
        val bar = compose.onNodeWithTag(PlayerTags.MINI_PLAYER).getBoundsInRoot()
        val play = compose.onNode(hasContentDescription(text(R.string.player_play)) and inMiniPlayer).getBoundsInRoot()

        assertThat(bottomBar.bottom.value).isCloseTo(window.bottom.value, org.assertj.core.data.Offset.offset(1f))
        assertThat(bar.bottom.value).isCloseTo(bottomBar.top.value, org.assertj.core.data.Offset.offset(1f))
        assertThat(play.bottom.value).isLessThanOrEqualTo((window.bottom - navigationBar + 0.5.dp).value)
    }

    /**
     * The color at the middle of the one picture [matcher] finds; null without exactly one, or while it goes away or has
     * no size yet.
     */
    private fun centerColor(matcher: SemanticsMatcher): Int? = try {
        val nodes = compose.onAllNodes(matcher, useUnmergedTree = true)
        if (nodes.fetchSemanticsNodes().size != 1) {
            null
        } else {
            nodes[0].captureToImage().toPixelMap().let { it[it.width / 2, it.height / 2] }.toArgb()
        }
    } catch (_: AssertionError) {
        null
    } catch (_: IllegalStateException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    /** JPEG and scaling move each channel a little. */
    private fun near(color: Int, expected: Int) =
        listOf(16, 8, 0).all { shift -> kotlin.math.abs((color shr shift and 0xFF) - (expected shr shift and 0xFF)) <= 12 }

    /**
     * Waits until [matcher] finds one cover whose middle has the color of the fixture's front cover, failing at once when
     * [current] is given and the session's current item is no longer that one.
     */
    private fun awaitFrontCover(where: String, matcher: SemanticsMatcher, current: String? = null) {
        var shown: Int? = null
        try {
            compose.waitUntil(timeoutMillis = 10_000) {
                current?.let(::assertCurrent)
                shown = centerColor(matcher)
                shown?.let { near(it, FRONT_COLOR) } == true
            }
        } catch (e: ComposeTimeoutException) {
            val seen = shown?.let { "a cover of %08x".format(it) } ?: "no single cover"
            throw AssertionError("The front cover does not show in $where: $seen", e)
        }
    }

    @Test
    @WithLibraryFile
    fun aLibrarySongsEmbeddedPictureShowsInTheMiniPlayerAndOnNowPlaying() {
        playAndPause("Bravo")
        assertThat(onMain { controller.currentMediaItem?.mediaId }?.let(QueueIds::fileId)).describedAs("a song of the library")
            .isEqualTo(bravo.id)

        awaitFrontCover("the mini player", cover and inMiniPlayer)
        openNowPlaying()
        awaitFrontCover("Now Playing", cover and inNowPlaying)
    }

    /** Fails unless the session's current item is [mediaId]. */
    private fun assertCurrent(mediaId: String) {
        assertThat(onMain { controller.currentMediaItem?.mediaId }).describedAs("the session's current item").isEqualTo(mediaId)
    }

    @Test
    fun aFileOpenedFromAnotherAppShowsThePictureThePlayerReadFromIt() {
        val file = Uri.fromFile(TestFiles.copy(COVER_FIXTURE)).toString()
        // What the activity sends for an open-with intent (docs/playback.md §5.1).
        val arguments = Bundle().apply { putStringArrayList(PlaybackSessionCallback.EXTRA_URIS, arrayListOf(file)) }

        val result = onMain { controller.sendCustomCommand(PlaybackSessionCallback.OPEN_COMMAND, arguments) }.get(10, TimeUnit.SECONDS)

        assertThat(result.resultCode).isEqualTo(SessionResult.RESULT_SUCCESS)
        controller.waitUntil("the opened file plays") { isPlaying && currentMediaItem?.mediaId == file }
        /*
         * The file lasts 2 s and goes in after the current item of a queue an earlier test left (docs/playback.md §5.1),
         * so it is paused to stay the subject: the next item must not answer for it.
         */
        onMain { controller.pause() }
        assertCurrent(file)
        awaitFrontCover("the mini player", cover and inMiniPlayer, current = file)
        openNowPlaying()
        awaitFrontCover("Now Playing", cover and inNowPlaying, current = file)
        // The screens take it from the session's metadata: no cover loader knows an opened file (docs/playback.md §5.2).
        val (current, artwork) = onMain { controller.currentMediaItem?.mediaId to controller.mediaMetadata.artworkData }
        assertThat(current).describedAs("the session's current item").isEqualTo(file)
        assertThat(artwork).describedAs("the stream's picture in the session").isNotNull()
    }

    @Test
    fun theEqualizerSheetCanOpenTheDevicesPanelForPiPlayersSession() {
        assumeTrue("this device has an effect panel", EqualizerPanel.isAvailable(compose.activity))
        playAndPause("Alpha")
        openNowPlaying()
        val sessionId = onMain { controller.audioSessionId }
        var started: Intent? = null
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? =
                if (intent.action == AudioEffect.ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL) {
                    started = intent
                    Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
                } else {
                    null
                }
        }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.addMonitor(monitor)
        try {
            compose.onNode(hasContentDescription(text(R.string.player_equalizer)) and inNowPlaying).performClick()
            compose.onNodeWithTag("equalizer-system-panel").assertIsDisplayed().performClick()

            compose.waitUntil(timeoutMillis = 5_000) { started != null }
            assertThat(started!!.getIntExtra(AudioEffect.EXTRA_AUDIO_SESSION, 0)).isEqualTo(sessionId).isNotZero()
            assertThat(started!!.getStringExtra(AudioEffect.EXTRA_PACKAGE_NAME)).isEqualTo(compose.activity.packageName)
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }

    @Test
    fun theTimerSheetKeepsItsChoiceInTheSettings() {
        TimerChoiceStore.clearForTests(compose.activity)
        playAndPause("Alpha")
        openNowPlaying()
        val timer = hasContentDescription(text(R.string.player_sleep_timer))
        compose.onNode(timer).performClick()

        compose.onNodeWithText("1:00").performClick()
        compose.onNodeWithText(text(R.string.timer_finish_track)).performClick()
        compose.onNodeWithText(text(R.string.timer_finish_track)).assertIsOn()
        compose.onNodeWithText("1:00").assertIsSelected()
        // Closed without starting a timer, by the back key, which the sheet's own window takes.
        Espresso.pressBack()
        compose.waitUntilDoesNotExist(hasText(text(R.string.timer_start)), timeoutMillis = 5_000)

        assertThat(TimerChoiceStore(compose.activity).read()).isEqualTo(TimerChoice(hours = 1, minutes = 0, finishTrack = true))
        compose.onNode(timer).performClick()
        compose.onNodeWithText("1:00").assertIsSelected()
        compose.onNodeWithText(text(R.string.timer_finish_track)).assertIsOn()
        TimerChoiceStore.clearForTests(compose.activity)
    }

    /** Puts [bytes] into the media index as the app's own file [name] (no permission needed), and gives its ID there. */
    private fun insert(name: String, bytes: ByteArray): Long {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "audio/mpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, FOLDER)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = checkNotNull(resolver.insert(MediaStore.Audio.Media.getContentUri(FakeMediaIndex.PRIMARY), values)) { "Could not insert $name" }
        inserted = uri
        resolver.openOutputStream(uri)!!.use { it.write(bytes) }
        resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        return ContentUris.parseId(uri)
    }

    /** The relative path and display name the media index gives the file [uri]. */
    private fun placeOf(uri: Uri): Pair<String, String> =
        context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) to cursor.getString(1) else null }
            ?: error("No row for $uri in the media index")

    /** Files of an earlier run that died before its clean-up; the app may delete its own files. */
    private fun deleteLeftovers() {
        val resolver = context.contentResolver
        val collection = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        resolver.query(
            collection,
            arrayOf(MediaStore.Audio.Media._ID),
            "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.OWNER_PACKAGE_NAME} = ?",
            arrayOf(FOLDER, context.packageName),
            null,
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                runCatching { resolver.delete(ContentUris.withAppendedId(collection, cursor.getLong(0)), null, null) }
            }
        }
    }

    private companion object {
        const val FOLDER = "Music/PiPlayer app test/"
        const val NAME = "bravo.mp3"

        /** An MP3 whose only picture is a front cover (scripts/generate_playback_fixtures.py). */
        const val COVER_FIXTURE = "playback/cover-front.mp3"

        /** The color of the fixtures' front cover. */
        const val FRONT_COLOR = 0xFF3D5AFE.toInt()

        const val ALPHA_ID = 1_000_000L
    }
}

/** A test of [PiPlayerAppTest] whose Bravo is a file of the library, put into the device's media index for it alone. */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
private annotation class WithLibraryFile

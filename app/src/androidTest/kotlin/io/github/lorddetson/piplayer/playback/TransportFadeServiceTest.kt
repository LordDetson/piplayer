package io.github.lorddetson.piplayer.playback

import android.content.Intent
import android.os.Handler
import androidx.annotation.OptIn
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.session.MediaController
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lorddetson.piplayer.TestFiles
import io.github.lorddetson.piplayer.playback.PlaybackTesting.LONG_FIXTURE
import io.github.lorddetson.piplayer.playback.PlaybackTesting.connectController
import io.github.lorddetson.piplayer.playback.PlaybackTesting.eventually
import io.github.lorddetson.piplayer.playback.PlaybackTesting.expect
import io.github.lorddetson.piplayer.playback.PlaybackTesting.onMain
import io.github.lorddetson.piplayer.playback.PlaybackTesting.play
import io.github.lorddetson.piplayer.playback.PlaybackTesting.stopAndRelease
import io.github.lorddetson.piplayer.playback.PlaybackTesting.waitUntil
import io.github.lorddetson.piplayer.settings.SettingsFiles
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit.SECONDS
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TransportFadeServiceTest {
    private val context = TestFiles.targetContext
    private val settings = SettingsFiles.settings(context)
    private var controller: MediaController? = null
    private var observer: MediaController? = null
    private lateinit var original: Preferences

    @Before
    fun startWithFadesEnabled() {
        stopService()
        runBlocking {
            original = settings.data.first()
            checkNotNull(SettingsFiles.edit(settings) { it[FADES] = true })
        }
    }

    @After
    fun restoreSettings() {
        onMain { observer?.release() }
        controller?.stopAndRelease()
        stopService()
        if (::original.isInitialized) {
            runBlocking {
                SettingsFiles.edit(settings) { prefs ->
                    original[FADES]?.let { prefs[FADES] = it } ?: prefs.remove(FADES)
                }
            }
        }
    }

    @Test
    fun explicitPauseLetsPlaybackAdvanceDuringTheFadeWithoutChangingSessionVolume() {
        val (player, remote) = startPlayback()
        onMain { player.volume = 0.6f }
        remote.waitUntil("the requested session volume is visible") { volume == 0.6f }

        // The sending controller masks its own pause immediately. The observer sees the session's actual position.
        val paused = remote.expect("the playback service finishes pausing", { currentPosition }) { !playWhenReady }
        val before = onMain {
            val position = remote.currentPosition
            player.pause()
            position
        }

        assertThat(paused.await() - before)
            .describedAs("playback advanced during the requested pause's fade-out")
            .isGreaterThanOrEqualTo(80L)
        assertThat(onMain { remote.volume }).isEqualTo(0.6f)
    }

    @Test
    @OptIn(UnstableApi::class)
    fun playPauseButtonReversesAPendingPauseAndAnOlderCompletionCannotPauseItLater() {
        val (player, remote) = startPlayback()
        val before = onMain {
            val position = remote.currentPosition
            // Mini Player and Now Playing both invoke this Media3 action on their own controller.
            assertThat(Util.handlePlayPauseButtonAction(player)).isTrue()
            assertThat(player.playWhenReady).isFalse()
            assertThat(Util.handlePlayPauseButtonAction(player)).isTrue()
            assertThat(player.playWhenReady).isTrue()
            position
        }
        remote.waitUntil("playback keeps advancing after the previous pause would have completed") {
            isPlaying && currentPosition >= before + 350L
        }
    }

    @Test
    fun seekingAfterRepeatedPauseRequestsLeavesTheTargetPaused() {
        val (player, remote) = startPlayback()
        onMain {
            player.pause()
            player.pause()
            player.seekTo(1_500L)
        }
        remote.waitUntil("the explicit seek reached the target while paused") {
            !playWhenReady && playbackState == Player.STATE_READY && currentPosition == 1_500L
        }
    }

    @Test
    fun stoppingAfterPauseKeepsPlayWhenReadyFalseForFileWrites() {
        val (player, remote) = startPlayback()
        onMain {
            player.pause()
            player.stop()
        }
        remote.waitUntil("the stopped player is safe to reopen without resuming") {
            playbackState == Player.STATE_IDLE && !playWhenReady
        }
    }

    @Test
    fun swipingDuringAPendingPauseHonorsTheIntentToStopTheService() {
        val (player, remote) = startPlayback()
        val holdOutput = CountDownLatch(1)
        val outputHeld = CountDownLatch(1)
        val playbackLooper = checkNotNull(PlaybackService.playbackLooperForTests)
        // Hold the audio looper so a loaded runner cannot miss the interval before the fade completes.
        Handler(playbackLooper).post {
            outputHeld.countDown()
            holdOutput.await(10, SECONDS)
        }
        try {
            assertThat(outputHeld.await(10, SECONDS)).isTrue()
            onMain { player.pause() }
            eventually("the session receives the pause while the output is still held") {
                onMain { checkNotNull(PlaybackService.pendingTransportPauseForTests)() }
            }

            val before = PlaybackService.swipeStopsForTests
            onMain {
                assertThat(remote.playWhenReady).isTrue()
                checkNotNull(PlaybackService.removeTaskForTests)()
                assertThat(PlaybackService.swipeStopsForTests).isEqualTo(before + 1)
                holdOutput.countDown()
            }
        } finally {
            holdOutput.countDown()
        }
    }

    private fun startPlayback(): Pair<MediaController, MediaController> {
        val player = connectController().also { controller = it }
        val remote = connectController().also { observer = it }
        player.play(LONG_FIXTURE)
        onMain { player.playbackParameters = PlaybackParameters.DEFAULT }
        remote.waitUntil("the second controller sees active playback at normal speed") {
            isPlaying && playbackParameters == PlaybackParameters.DEFAULT && currentPosition >= 250L
        }
        return player to remote
    }

    private fun stopService() {
        context.stopService(Intent(context, PlaybackService::class.java))
        eventually("the playback service is not running") { !PlaybackService.isRunningForTests }
    }

    private companion object {
        val FADES = booleanPreferencesKey("playback_transport_fades")
    }
}

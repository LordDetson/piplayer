package io.github.lorddetson.piplayer.playback

import androidx.annotation.OptIn
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.SessionResult
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lorddetson.piplayer.TestFiles
import io.github.lorddetson.piplayer.playback.PlaybackTesting.LONG_FIXTURE
import io.github.lorddetson.piplayer.playback.PlaybackTesting.fileItem
import io.github.lorddetson.piplayer.playback.PlaybackTesting.onMain
import io.github.lorddetson.piplayer.playback.PlaybackTesting.waitUntil
import io.github.lorddetson.piplayer.settings.PlaybackOptionsStore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class ServicePlaybackOptionsTest {
    @Test
    fun aRepeatedEffectiveEmissionReconcilesTheActualSettingsAfterAnIntermediateSnapshot() {
        val context = TestFiles.targetContext
        val scope = MainScope()
        val player = onMain { PlaybackPlayer.builder(context).build() }
        val settings = ControlledSettings()
        try {
            onMain { ServicePlaybackOptions(player, PlaybackOptionsStore(settings), scope).start() }
            // While the first emission arrives, the settings file's latest snapshot holds a newer value.
            settings.emitAndSetLatest(emission = 100, latest = 125)
            assertThat(onMain { player.playbackParameters.speed }).isEqualTo(1.25f)

            // The watch flow conflates the intermediate update and again emits the first effective value.
            settings.emitAndSetLatest(emission = 100, latest = 100)
            assertThat(onMain { player.playbackParameters }).isEqualTo(PlaybackParameters.DEFAULT)
        } finally {
            scope.cancel()
            onMain { player.release() }
        }
    }

    @Test
    fun enteringRadioDuringAWriteKeepsItsOptionsNeutralAndRestoresTheCommittedLocalChoices() {
        val context = TestFiles.targetContext
        val local = fileItem(LONG_FIXTURE)
        val radio = local.buildUpon().setMediaId(RadioPlayback.MEDIA_ID_PREFIX + "test").build()
        val settings = PausedSettings()
        val scope = MainScope()
        val player = onMain { PlaybackPlayer.builder(context).build() }
        try {
            val options = onMain {
                ServicePlaybackOptions(player, PlaybackOptionsStore(settings), scope).also { it.start() }
            }
            assertThat(onMain { player.skipSilenceEnabled }).isTrue()
            val change = onMain {
                player.setMediaItem(local)
                options.change(PlaybackOptionChange(speedPercent = 140, toggleSkipSilence = true).args())
            }
            runBlocking { withTimeout(5_000) { settings.writing.await() } }
            onMain { player.setMediaItem(radio) }
            assertThat(onMain { player.skipSilenceEnabled }).isFalse()
            settings.data.value = mutablePreferencesOf(
                PlaybackOptionsStore.SPEED_PERCENT to 175,
                PlaybackOptionsStore.PITCH_SEMITONES to -12,
                PlaybackOptionsStore.SKIP_SILENCE to true,
            )
            settings.resume.complete(Unit)
            assertThat(change.get(5, TimeUnit.SECONDS).resultCode).isEqualTo(SessionResult.RESULT_SUCCESS)
            assertThat(onMain { player.playbackParameters }).isEqualTo(PlaybackParameters.DEFAULT)
            assertThat(onMain { player.skipSilenceEnabled }).isFalse()

            onMain { player.setMediaItem(local) }
            player.waitUntil("local playback has the latest committed options") {
                playbackParameters == PlaybackParameters(1.4f, 0.5f) && !skipSilenceEnabled
            }

            val toggles = onMain {
                List(2) { options.change(PlaybackOptionChange(toggleSkipSilence = true).args()) }
            }
            toggles.forEach { assertThat(it.get(5, TimeUnit.SECONDS).resultCode).isEqualTo(SessionResult.RESULT_SUCCESS) }
            assertThat(onMain { player.skipSilenceEnabled }).isFalse()
            assertThat(PlaybackOptionsStore.read(settings.data.value).skipSilence).isFalse()
        } finally {
            scope.cancel()
            onMain { player.release() }
        }
    }

    private class PausedSettings : DataStore<Preferences> {
        override val data = MutableStateFlow<Preferences>(mutablePreferencesOf(PlaybackOptionsStore.SKIP_SILENCE to true))
        val writing = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()

        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
            writing.complete(Unit)
            resume.await()
            return transform(data.value).also { data.value = it }
        }
    }

    private class ControlledSettings : DataStore<Preferences> {
        private class Emission(val speed: Int, val consumed: CompletableDeferred<Unit> = CompletableDeferred())

        private val subscriptions = AtomicInteger()
        private val watched = Channel<Emission>(Channel.UNLIMITED)

        @Volatile
        private var latest = 100

        override val data = flow {
            // The initial read is first, the service watcher second, and subsequent reads are one-shot snapshots.
            if (subscriptions.getAndIncrement() == 1) {
                for (emission in watched) {
                    emit(snapshot(emission.speed))
                    emission.consumed.complete(Unit)
                }
            } else {
                emit(snapshot(latest))
            }
        }

        fun emitAndSetLatest(emission: Int, latest: Int) = runBlocking {
            this@ControlledSettings.latest = latest
            val update = Emission(emission)
            watched.send(update)
            withTimeout(5_000) { update.consumed.await() }
        }

        override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
            error("This fixture does not write settings")

        private fun snapshot(speed: Int): Preferences = mutablePreferencesOf(PlaybackOptionsStore.SPEED_PERCENT to speed)
    }
}

package io.github.lorddetson.piplayer.playback

import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lorddetson.piplayer.TestFiles
import io.github.lorddetson.piplayer.playback.PlaybackTesting.eventually
import java.nio.ByteBuffer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit.SECONDS
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class TransportFadeOutputTest {
    private val thread = HandlerThread("TransportFadeOutputTest").apply { start() }
    private val handler = Handler(thread.looper)
    private val transport = TransportFadeOutput().apply { bind(thread.looper) }
    private val downstream = TestSink()
    private val sink = transport.wrap(downstream)

    @After
    fun release() {
        try {
            transport.release()
            onPlayback { sink.release() }
        } finally {
            thread.quitSafely()
        }
    }

    @Test
    fun seekStaysSilentUntilFreshOutputCanPlayAndUsesTheLatestMedia3Volume() {
        onPlayback {
            sink.setVolume(0.6f)
            sink.handleBuffer(BUFFER, 0, 1)
            sink.play()
        }
        assertThat(onPlayback { downstream.level }).isEqualTo(0.6f)

        transport.beforeSeek()
        // The older audio remains queued until ExoPlayer processes its seek. It must not start the ramp.
        assertThat(onPlayback(delayMs = 150) { downstream.level }).isZero()
        onPlayback {
            sink.pause()
            sink.flush()
        }
        transport.afterSeek()
        assertThat(onPlayback(delayMs = 150) { downstream.level }).isZero()

        // Media3 can write the target data before playback starts and change its focus or user volume at any time.
        onPlayback {
            sink.handleBuffer(BUFFER, 10_000, 1)
            sink.setVolume(0.24f)
        }
        assertThat(onPlayback { downstream.level }).isZero()
        assertThat(onPlayback {
            sink.play()
            downstream.levelAtPlay
        }).isZero()
        eventually("the seek-in reaches the newer Media3 volume") { onPlayback { downstream.level == 0.24f } }
    }

    @Test
    fun pauseCompletionFollowsANonIncreasingRampToSilence() {
        val completed = CompletableFuture<Pair<Long, Float>>()
        val sentAt = onPlayback {
            sink.setVolume(0.6f)
            sink.handleBuffer(BUFFER, 0, 1)
            sink.play()
            val now = SystemClock.uptimeMillis()
            transport.fadeOut { completed.complete(SystemClock.uptimeMillis() to downstream.level) }
            now
        }

        val (completedAt, finalLevel) = completed.get(10, SECONDS)
        val levels = onPlayback { downstream.volumes.toList() }
        assertThat(finalLevel).isZero()
        assertThat(completedAt - sentAt).isGreaterThanOrEqualTo(130L)
        assertThat(levels.first()).isEqualTo(0.6f)
        assertThat(levels.last()).isZero()
        assertThat(levels.zipWithNext().all { (before, after) -> after in 0f..before }).isTrue()
    }

    private fun <T> onPlayback(delayMs: Long = 0, block: () -> T): T {
        val done = FutureTask(block)
        handler.postDelayed(done, delayMs)
        return done.get(10, SECONDS)
    }

    private class TestSink : ForwardingAudioSink(DefaultAudioSink.Builder(TestFiles.targetContext).build()) {
        var level = 1f
        var levelAtPlay = 1f
        val volumes = mutableListOf<Float>()
        private var queued = false

        override fun setVolume(volume: Float) {
            level = volume
            volumes += volume
        }

        override fun play() {
            levelAtPlay = level
        }

        override fun pause() = Unit

        override fun flush() {
            queued = false
        }

        override fun hasPendingData(): Boolean = queued

        override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
            queued = true
            return true
        }
    }

    private companion object {
        val BUFFER: ByteBuffer = ByteBuffer.allocate(1)
    }
}

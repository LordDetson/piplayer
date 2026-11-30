package io.github.lorddetson.piplayer.playback

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.nio.ByteBuffer

/** A service's independent transport gain. Media3 still owns the volume used by session commands, focus and timers. */
@OptIn(UnstableApi::class)
class TransportFadeOutput {
    private lateinit var handler: Handler
    private var sink: FadeAudioSink? = null

    fun wrap(downstream: AudioSink): AudioSink = FadeAudioSink(downstream).also { sink = it }

    internal fun bind(looper: Looper) {
        handler = Handler(looper)
    }

    internal fun fadeIn(reversingPause: Boolean) = post { fadeIn(reversingPause) }

    internal fun fadeOut(completed: () -> Unit) = post { fadeOut(completed) }

    internal fun beforeSeek() = post { beforeSeek() }

    internal fun afterSeek() = post { afterSeek() }

    internal fun reset() = post { clearFade() }

    internal fun release() {
        handler.removeCallbacksAndMessages(null)
        post { dispose() }
    }

    private fun post(action: FadeAudioSink.() -> Unit) {
        val output = sink ?: return
        handler.post { output.action() }
    }

    private inner class FadeAudioSink(private val downstream: AudioSink) : ForwardingAudioSink(downstream) {
        private var media3Volume = 1f
        private var started = false
        private var dispatchingSeek = false
        private var fadeInDurationMs: Long? = null
        private val envelope = TransportFadeEnvelope(
            nowMs = SystemClock::uptimeMillis,
            applyLevel = { downstream.setVolume(media3Volume * it) },
            schedule = { tick, delay -> handler.postDelayed(tick, delay) },
            remove = { handler.removeCallbacks(it) },
        )

        override fun setVolume(volume: Float) {
            media3Volume = volume
            downstream.setVolume(volume * envelope.level)
        }

        override fun play() {
            super.play()
            started = true
            startFadeInIfReady()
        }

        override fun pause() {
            super.pause()
            started = false
            // An underrun during a running fade must not spend the rest of it on silence.
            if (envelope.rising) clearFade()
        }

        override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
            val consumed = super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
            startFadeInIfReady()
            return consumed
        }

        override fun reset() {
            super.reset()
            started = false
        }

        override fun release() {
            dispose()
            super.release()
        }

        fun fadeIn(reversingPause: Boolean) {
            dispatchingSeek = false
            fadeInDurationMs = PLAY_MS
            if (!reversingPause) envelope.snapTo(0f)
            startFadeInIfReady()
            if (reversingPause && fadeInDurationMs != null) envelope.cancel()
        }

        fun fadeOut(completed: () -> Unit) {
            dispatchingSeek = false
            fadeInDurationMs = null
            envelope.animate(0f, PAUSE_MS, completed)
        }

        fun beforeSeek() {
            dispatchingSeek = true
            fadeInDurationMs = SEEK_MS
            envelope.snapTo(0f)
        }

        fun afterSeek() {
            // Exo's seek is between these messages on the same looper. Until then any pending data may be pre-seek.
            // Exo can also skip a no-op seek, in which case the existing playback will start the ramp.
            dispatchingSeek = false
            startFadeInIfReady()
        }

        fun clearFade() {
            dispatchingSeek = false
            fadeInDurationMs = null
            envelope.snapTo(1f)
        }

        fun dispose() {
            dispatchingSeek = false
            fadeInDurationMs = null
            // AudioSink can also be released before the session has finished binding it.
            if (this@TransportFadeOutput::handler.isInitialized) envelope.cancel()
        }

        private fun startFadeInIfReady() {
            val duration = fadeInDurationMs ?: return
            if (!started || dispatchingSeek || !downstream.hasPendingData()) return
            fadeInDurationMs = null
            envelope.animate(1f, duration)
        }
    }

    private companion object {
        const val PLAY_MS = 180L
        const val PAUSE_MS = 150L
        const val SEEK_MS = 100L
    }
}

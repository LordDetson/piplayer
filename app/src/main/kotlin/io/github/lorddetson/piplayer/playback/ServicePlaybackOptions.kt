package io.github.lorddetson.piplayer.playback

import android.os.Bundle
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import io.github.lorddetson.piplayer.settings.PlaybackOptions
import io.github.lorddetson.piplayer.settings.PlaybackOptionsStore
import java.io.IOException
import kotlin.math.pow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Applies backed-up playback options on the service player's application looper. */
@OptIn(UnstableApi::class)
internal class ServicePlaybackOptions(
    private val player: ExoPlayer,
    private val store: PlaybackOptionsStore,
    private val scope: CoroutineScope,
    private val applyAudioEffects: suspend (PlaybackOptions) -> Unit = {},
) : Player.Listener {
    private val updates = Mutex()
    private var saved = PlaybackOptions.DEFAULT
    private var radio = false

    fun start() {
        // Connections and restored queues must see the saved parameters on their first observation.
        saved = runBlocking(Dispatchers.IO) { current() } ?: PlaybackOptions.DEFAULT
        apply(saved)
        runBlocking { applyAudioEffects(saved) }
        player.addListener(this)
        scope.launch {
            store.changes.catch { error ->
                if (error !is IOException) throw error
                Log.w(TAG, "Could not observe playback options", error)
            }.collect {
                // Read the latest value under the lock. Even a repeated emission may follow an intermediate snapshot.
                updates.withLock { current()?.let { accept(it) } }
            }
        }
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        // An empty queue between station playback and a file does not end radio mode yet.
        val mediaId = mediaItem?.mediaId ?: return
        val nextRadio = RadioPlayback.isStation(mediaId)
        if (radio == nextRadio) return
        radio = nextRadio
        apply(if (radio) PlaybackOptions.DEFAULT else saved)
    }

    fun change(args: Bundle): ListenableFuture<SessionResult> {
        val request = PlaybackOptionChange.from(args)
            ?: return Futures.immediateFuture(SessionResult(SessionError.ERROR_BAD_VALUE))
        if (!hasLocalItem()) return Futures.immediateFuture(SessionResult(SessionError.ERROR_INVALID_STATE))
        val result = SettableFuture.create<SessionResult>()
        scope.launch {
            val code = updates.withLock { update(request) }
            result.set(SessionResult(code))
        }.invokeOnCompletion { cause ->
            if (cause != null) result.set(SessionResult(SessionError.ERROR_INVALID_STATE))
        }
        return result
    }

    private suspend fun update(request: PlaybackOptionChange): Int {
        val latest = current() ?: return SessionError.ERROR_IO
        accept(latest)
        if (!hasLocalItem()) return SessionError.ERROR_INVALID_STATE

        val speed = request.speedFrom(player.playbackParameters.speed)
        val pitch = request.pitchSemitones
        val skip = request.skipSilence ?: if (request.toggleSkipSilence) !player.skipSilenceEnabled else null
        val committed = store.update { before ->
            before.copy(
                speedPercent = speed ?: before.speedPercent,
                pitchSemitones = pitch ?: before.pitchSemitones,
                skipSilence = skip ?: before.skipSilence,
                replayGain = before.replayGain.copy(
                    mode = request.replayGainMode ?: before.replayGain.mode,
                    preampDb = request.replayGainPreampDb ?: before.replayGain.preampDb,
                    preventClipping = request.replayGainPreventClipping ?: before.replayGain.preventClipping,
                ),
                transportFades = request.transportFades ?: before.transportFades,
            )
        } ?: return SessionError.ERROR_IO
        // A user selection reclaims that field even if the stored value is already the chosen value.
        accept(committed, speed != null, pitch != null, skip != null)
        return SessionResult.RESULT_SUCCESS
    }

    private fun hasLocalItem(): Boolean = player.currentMediaItem?.let { !RadioPlayback.isStation(it.mediaId) } == true

    private suspend fun current(): PlaybackOptions? = try {
        store.current()
    } catch (error: IOException) {
        Log.w(TAG, "Could not read playback options", error)
        null
    }

    private suspend fun accept(options: PlaybackOptions, speed: Boolean = false, pitch: Boolean = false, skip: Boolean = false) {
        val previous = saved
        saved = options
        if (options.replayGain != previous.replayGain || options.equalizer != previous.equalizer ||
            options.transportFades != previous.transportFades
        ) {
            // The render path distinguishes local and radio streams even when both have pending audio.
            applyAudioEffects(options)
        }
        if (radio || RadioPlayback.isStation(player.currentMediaItem?.mediaId)) return
        apply(
            options,
            speed || options.speedPercent != previous.speedPercent,
            pitch || options.pitchSemitones != previous.pitchSemitones,
            skip || options.skipSilence != previous.skipSilence,
        )
    }

    private fun apply(options: PlaybackOptions, speed: Boolean = true, pitch: Boolean = true, skip: Boolean = true) {
        if (speed || pitch) {
            val current = player.playbackParameters
            val speedRatio = if (speed) options.speedPercent / 100f else current.speed
            val pitchRatio = if (pitch) 2.0.pow(options.pitchSemitones / 12.0).toFloat() else current.pitch
            if (speedRatio != current.speed || pitchRatio != current.pitch) {
                player.playbackParameters = PlaybackParameters(speedRatio, pitchRatio)
            }
        }
        if (skip && player.skipSilenceEnabled != options.skipSilence) player.skipSilenceEnabled = options.skipSilence
    }

    private companion object {
        const val TAG = "PlaybackOptions"
    }
}

package io.github.lorddetson.piplayer.playback

import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer

/** Defers only explicit audible pauses. The player still owns playback state and handles interruptions immediately. */
@OptIn(UnstableApi::class)
internal class TransportFadeController(private val player: ExoPlayer, private val output: TransportFadeOutput) :
    Player.Listener {
    private val handler = Handler(player.applicationLooper)
    private var enabled = false
    private var pendingPause: Any? = null
    val hasPendingPause: Boolean get() = pendingPause != null

    init {
        output.bind(player.playbackLooper)
        player.addListener(this)
    }

    fun setEnabled(enabled: Boolean) {
        if (this.enabled == enabled) return
        this.enabled = enabled
        if (!enabled) resetForEdit()
    }

    fun play() {
        val wasPausing = pendingPause != null
        pendingPause = null
        if (appliesToCurrentItem() && (wasPausing || !player.playWhenReady || player.playbackState == Player.STATE_ENDED)) {
            output.fadeIn(reversingPause = wasPausing)
        }
        player.play()
    }

    fun pause() {
        if (pendingPause != null) return
        if (!appliesToCurrentItem() || !player.isPlaying) {
            pauseImmediately()
            return
        }
        val request = Any()
        pendingPause = request
        output.fadeOut {
            handler.post {
                if (pendingPause === request) pauseImmediately()
            }
        }
    }

    fun pauseImmediately() {
        pendingPause = null
        // Leave the output silent until the player has processed the pause on its own looper.
        player.pause()
        output.reset()
    }

    fun seek(command: Int, action: () -> Unit) {
        if (pendingPause != null) pauseImmediately()
        if (!appliesToCurrentItem() || !player.playWhenReady || !player.isCommandAvailable(command) ||
            player.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE
        ) {
            action()
            return
        }
        output.beforeSeek()
        try {
            action()
        } finally {
            output.afterSeek()
        }
    }

    /** Edits and stop keep the pause the user requested even if it has not reached the player yet. */
    fun resetForEdit() {
        if (pendingPause != null) pauseImmediately() else output.reset()
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        when (playbackState) {
            Player.STATE_IDLE, Player.STATE_ENDED -> resetForEdit()
            Player.STATE_BUFFERING -> if (pendingPause != null) pauseImmediately()
        }
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        if (!playWhenReady) {
            pendingPause = null
            output.reset()
        }
    }

    override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
        if (playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE) resetForEdit()
    }

    override fun onPlayerError(error: PlaybackException) = resetForEdit()

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        if (mediaItem == null || RadioPlayback.isStation(mediaItem.mediaId)) resetForEdit()
    }

    fun release() {
        pendingPause = null
        handler.removeCallbacksAndMessages(null)
        player.removeListener(this)
        output.release()
    }

    private fun appliesToCurrentItem(): Boolean =
        enabled && player.currentMediaItem?.let { !RadioPlayback.isStation(it.mediaId) } == true
}

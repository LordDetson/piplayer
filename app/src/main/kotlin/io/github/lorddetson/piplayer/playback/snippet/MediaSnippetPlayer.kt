package io.github.lorddetson.piplayer.playback.snippet

import android.content.ContentResolver
import android.content.Context
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ClippingMediaSource
import androidx.media3.session.MediaController
import androidx.sqlite.SQLiteException
import io.github.lorddetson.piplayer.library.Library
import io.github.lorddetson.piplayer.library.db.IndexedReplayGainRow
import io.github.lorddetson.piplayer.library.values.IndexedReplayGain
import io.github.lorddetson.piplayer.playback.PlaybackPlayer
import io.github.lorddetson.piplayer.playback.PlaybackService
import io.github.lorddetson.piplayer.playback.PlaybackSessionCallback
import io.github.lorddetson.piplayer.playback.ReplayGainItem
import io.github.lorddetson.piplayer.playback.ReplayGainPlayback
import io.github.lorddetson.piplayer.playback.ReplayGainSnippetQueue
import io.github.lorddetson.piplayer.playback.replayGainSnippetQueue
import io.github.lorddetson.piplayer.settings.PlaybackOptions
import io.github.lorddetson.piplayer.settings.PlaybackOptionsStore
import io.github.lorddetson.piplayer.settings.ReplayGainMode
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/** The snippet player on Media3 and the platform's audio focus (TI §6). */
internal class MediaSnippetPlayer(context: Context, main: Player) : SnippetPlayer {

    private val controller = SnippetController(
        PlayerMainPlayback(main, (main as? MediaController)?.let(::SessionMainHold)),
        AudioManagerSnippetFocus(context),
        ExoSnippetOutput(context.applicationContext, queue = {
            PlaybackService.replayGainSnippetQueue() ?: main.replayGainSnippetQueue()
        }),
    )

    override val state: StateFlow<SnippetState> get() = controller.state

    override val positionMs: Long get() = controller.positionMs

    override fun play(uri: Uri, durationMs: Long?) = controller.play(uri, durationMs)

    override fun stop() = controller.stop()
}

/**
 * The main player behind its controller. It counts as playing when it would go on if nothing paused it, also while it
 * buffers, as the playback service counts it when it is swiped away. Held back by another app's short interruption (a
 * prompt, a call) it does not count: Media3 resumes it when the interruption ends, and a pause and play from here would
 * lose that resume (TI §6). The pause is the playback service's [hold] when its session takes one, else a plain pause.
 */
internal class PlayerMainPlayback(private val player: Player, private val hold: MainHold? = null) : MainPlayback {

    /** Whether the last pause went through the hold, which its end then goes through too. */
    private var held = false

    override val isPlaying: Boolean
        get() = player.playWhenReady &&
            (player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_BUFFERING) &&
            player.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS

    override fun pause() {
        val hold = hold?.takeIf { it.available }
        held = hold != null
        if (hold != null) hold.hold() else player.pause()
    }

    override fun endPause(resume: Boolean) {
        val hold = hold?.takeIf { held }
        held = false
        when {
            hold != null -> hold.end(resume)
            resume -> player.play()
        }
    }
}

/**
 * The playback service's hold of its player for a snippet (TI §6): the service pauses the player for it and, at the
 * end, resumes it only when asked and nothing stopped it meanwhile.
 */
internal interface MainHold {
    /** Whether the main player's session takes the hold; a bare session without the playback service does not. */
    val available: Boolean

    fun hold()

    fun end(resume: Boolean)
}

/** The hold through PiPlayer's session command, which only PiPlayer's own screen may send. */
internal class SessionMainHold(private val controller: MediaController) : MainHold {

    override val available: Boolean
        get() = controller.isSessionCommandAvailable(PlaybackSessionCallback.SNIPPET_HOLD_COMMAND)

    override fun hold() {
        controller.sendCustomCommand(PlaybackSessionCallback.SNIPPET_HOLD_COMMAND, PlaybackSessionCallback.snippetHoldArgs(held = true))
    }

    override fun end(resume: Boolean) {
        controller.sendCustomCommand(
            PlaybackSessionCallback.SNIPPET_HOLD_COMMAND,
            PlaybackSessionCallback.snippetHoldArgs(held = false, resume = resume),
        )
    }
}

/** An `AUDIOFOCUS_GAIN_TRANSIENT` request for music, whose changes come on the main thread. */
internal class AudioManagerSnippetFocus(context: Context) : SnippetFocus {

    private val audioManager = context.getSystemService(AudioManager::class.java)
    private var request: AudioFocusRequest? = null

    override fun request(onChange: (FocusChange) -> Unit): Boolean {
        abandon()
        val attributes = android.media.AudioAttributes.Builder()
            .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener(
                { change -> changeOf(change)?.let(onChange) },
                Handler(Looper.getMainLooper()),
            )
            .build()
        if (audioManager.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false
        this.request = request
        return true
    }

    override fun abandon() {
        request?.let(audioManager::abandonAudioFocusRequest)
        request = null
    }

    private fun changeOf(change: Int): FocusChange? = when (change) {
        AudioManager.AUDIOFOCUS_LOSS -> FocusChange.LOSS
        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> FocusChange.LOSS_TRANSIENT
        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> FocusChange.DUCK
        AudioManager.AUDIOFOCUS_GAIN -> FocusChange.GAIN
        else -> null
    }
}

/**
 * A short-lived ExoPlayer for each snippet, built as the playback service's player so that it plays what the main
 * player plays, but with no media session and without Media3's focus handling: that would request a full
 * `AUDIOFOCUS_GAIN`, and the main player would lose its focus for good (TI §6). The window is the item's clipping, so
 * the snippet lasts exactly its 15 s and the player itself reports its end; a file that cannot seek to the window's
 * start fails.
 */
@OptIn(UnstableApi::class)
internal class ExoSnippetOutput(
    private val context: Context,
    private val queue: () -> ReplayGainSnippetQueue? = { null },
    private val buildPlayer: (ReplayGainPlayback) -> ExoPlayer = {
        PlaybackPlayer.builder(context, handleAudioFocus = false, replayGain = it).build()
    },
) : SnippetOutput<Uri> {

    private val handler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(Dispatchers.Main.immediate)
    private var preparation: Job? = null
    private var player: ExoPlayer? = null
    private var window: SnippetWindow? = null
    private var volume = 1f

    /** The clipped item's position counts from the window's start. */
    override val positionMs: Long get() = player?.let { it.currentPosition + (window?.startMs ?: 0) } ?: 0

    override fun start(source: Uri, window: SnippetWindow, events: SnippetOutput.Events) {
        stop()
        val queue = queue()
        preparation = scope.launch {
            val settings = PlaybackOptionsStore(context)
            val options = try {
                settings.current()
            } catch (_: IOException) {
                PlaybackOptions.DEFAULT
            }
            val track = if (options.replayGain.mode == ReplayGainMode.OFF) null else withContext(Dispatchers.IO) {
                snippetTrack(source, queue)
            }
            val effects = ReplayGainPlayback().apply {
                updateOptions(options.replayGain, options.equalizer)
                snippetUsesAlbum = track?.usesAlbum == true
            }
            startPlayer(source, window, events, effects, track?.indexedGain)
            settings.changes.catch { if (it !is IOException) throw it }.collect { persisted ->
                effects.updateOptions(options.replayGain, PlaybackOptionsStore.read(persisted).equalizer)
            }
        }
    }

    private fun snippetTrack(source: Uri, queue: ReplayGainSnippetQueue?): ReplayGainSnippetQueue.Track? {
        val exact = queue?.track(source)
        if (exact?.indexedGain != null) return exact
        val indexed = indexedReplayGain(source)
        // Review can use the file's volume URI while library queue items use the merged external URI.
        val queued = exact ?: indexed?.let { queue?.track(source, it.fileId) }
        return queued?.copy(indexedGain = queued.indexedGain ?: indexed?.indexedGain)
            ?: indexed?.indexedGain?.let { ReplayGainSnippetQueue.Track(false, it) }
    }

    private fun indexedReplayGain(source: Uri): IndexedReplayGainRow? {
        if (source.scheme != ContentResolver.SCHEME_CONTENT || source.authority != MediaStore.AUTHORITY) return null
        val path = source.pathSegments
        if (path.size != 4 || path[1] != "audio" || path[2] != "media" || !Library.mayRead(context)) return null
        val id = path[3].toLongOrNull() ?: return null
        return try {
            Library.read(context) { database ->
                runBlocking { database.library().indexedReplayGain(path[0], id).singleOrNull() }
            }
        } catch (_: SQLiteException) {
            null
        } catch (_: IllegalStateException) {
            null
        }
    }

    private fun startPlayer(
        source: Uri,
        window: SnippetWindow,
        events: SnippetOutput.Events,
        replayGain: ReplayGainPlayback,
        indexedGain: IndexedReplayGain?,
    ) {
        val player = buildPlayer(replayGain)
        this.player = player
        this.window = window
        player.volume = volume
        player.addListener(SnippetPlayerListener(events) { handler.post(it) })
        // Clipped here: the service's progressive sources do not apply an item's clipping configuration themselves.
        val item = MediaItem.Builder().setUri(source).setTag(indexedGain?.let { ReplayGainItem(null, it) }).build()
        val file = PlaybackPlayer.mediaSources(context).createMediaSource(item)
        val clipped = ClippingMediaSource.Builder(file)
            .setStartPositionMs(window.startMs)
            .setEndPositionMs(window.endMs)
            .build()
        player.setMediaSource(clipped)
        player.prepare()
        player.play()
    }

    override fun setVolume(volume: Float) {
        this.volume = volume
        player?.volume = volume
    }

    override fun stop() {
        preparation?.cancel()
        preparation = null
        player?.release()
        player = null
        window = null
        volume = 1f
    }
}

/**
 * What the snippet's player reports, each a moment later through [post], so that the controller never releases the
 * player inside the player's own callback.
 */
internal class SnippetPlayerListener(
    private val events: SnippetOutput.Events,
    private val post: (() -> Unit) -> Unit,
) : Player.Listener {

    override fun onPlaybackStateChanged(playbackState: Int) {
        if (playbackState == Player.STATE_ENDED) post(events::ended)
    }

    override fun onPlayerError(error: PlaybackException) {
        post(events::failed)
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY) post(events::becameNoisy)
    }
}

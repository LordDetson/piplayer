package io.github.lorddetson.piplayer.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import android.widget.RemoteViews
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import io.github.lorddetson.piplayer.playback.PlaybackStateStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** All state belongs to the main thread, shared by the same-process receiver and playback service. */
internal object PlaybackWidgetUpdates {
    private const val TAG = "PlaybackWidget"
    private const val SAVED_STATE_TIMEOUT_MS = 4_000L

    private val scope = MainScope()
    private var player: Player? = null
    private var listener: Player.Listener? = null
    private var hadItem = false
    private var pending: Job? = null
    private var version = 0L
    private val forcedIds = mutableSetOf<Int>()
    private val rendered = mutableMapOf<Int, Rendered>()
    private var lastCover: DecodedCover? = null

    fun attach(context: Context, player: Player) {
        val app = context.applicationContext
        this.player = player
        hadItem = false
        val listener = object : Player.Listener {
            override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
                // SessionPlayer publishes an artwork-only change here without an onEvents callback.
                refresh(app)
            }

            override fun onEvents(player: Player, events: Player.Events) {
                if (events.containsAny(
                        Player.EVENT_AVAILABLE_COMMANDS_CHANGED,
                        Player.EVENT_MEDIA_ITEM_TRANSITION,
                        Player.EVENT_PLAYBACK_STATE_CHANGED,
                        Player.EVENT_PLAY_WHEN_READY_CHANGED,
                    )
                ) {
                    if (player.currentMediaItem != null) hadItem = true
                    refresh(app)
                }
            }
        }
        this.listener = listener
        player.addListener(listener)
        refresh(app)
    }

    fun detach(context: Context) {
        listener?.let { player?.removeListener(it) }
        listener = null
        player = null
        hadItem = false
        refresh(context.applicationContext)
    }

    fun forget(ids: IntArray) {
        version++
        ids.forEach {
            forcedIds.remove(it)
            rendered.remove(it)
        }
        if (rendered.isEmpty()) lastCover = null
    }

    fun invalidate() = rendered.clear()

    /** These controls belong to an existing queue, including when playback is paused. */
    fun control(command: Int): Boolean {
        val active = player ?: return false
        if (active.currentMediaItem == null || !active.isCommandAvailable(command)) return false
        when (command) {
            Player.COMMAND_PLAY_PAUSE -> active.pause()
            Player.COMMAND_SEEK_TO_PREVIOUS -> active.seekToPrevious()
            Player.COMMAND_SEEK_TO_NEXT -> active.seekToNext()
            else -> return false
        }
        return true
    }

    fun refresh(context: Context, force: IntArray = intArrayOf()): Job {
        forcedIds.addAll(force.asIterable())
        version++
        pending?.takeIf { it.isActive }?.let { return it }
        return scope.launch {
            do {
                val request = version
                render(context, request)
            } while (request != version)
        }.also { pending = it }
    }

    private suspend fun render(context: Context, request: Long) {
        val manager = AppWidgetManager.getInstance(context)
        val ids = manager.getAppWidgetIds(ComponentName(context, PlaybackWidgetProvider::class.java))
        rendered.keys.retainAll(ids.toSet())
        if (ids.isEmpty()) {
            forcedIds.clear()
            lastCover = null
            return
        }

        val content = currentContent(context)
        val changed = ids.asIterable().mapNotNull { id ->
            val layout = WidgetLayout.forId(context, manager, id)
            val next = Rendered(content, layout)
            (id to next).takeIf { id in forcedIds || next != rendered[id] }
        }
        if (changed.isEmpty() || request != version) return

        val cover = content.artwork?.let { artwork ->
            lastCover?.takeIf { it.source == artwork } ?: withContext(Dispatchers.IO) {
                DecodedCover(artwork, artwork.decode())
            }
        }
        if (request != version) return
        lastCover = cover

        val views = mutableMapOf<WidgetLayout, RemoteViews>()
        for ((id, next) in changed) {
            val rendering = views.getOrPut(next.layout) { next.layout.views(context, content, cover?.bitmap) }
            try {
                manager.updateAppWidget(id, rendering)
                rendered[id] = next
            } catch (e: RuntimeException) {
                Log.w(TAG, "Could not update home screen widget $id", e)
            }
            forcedIds.remove(id)
        }
    }

    private suspend fun currentContent(context: Context): WidgetContent {
        val active = player
        if (active?.currentMediaItem != null) {
            hadItem = true
            val metadata = active.mediaMetadata
            return WidgetContent(
                title = metadata.title.widgetText(),
                artist = metadata.artist.widgetText(),
                hasItem = true,
                canPlay = active.isCommandAvailable(Player.COMMAND_PLAY_PAUSE),
                pause = active.playWhenReady &&
                    (active.playbackState == Player.STATE_READY || active.playbackState == Player.STATE_BUFFERING),
                previous = active.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS),
                next = active.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT),
                artwork = metadata.artworkData?.let(::WidgetArtwork),
            )
        }
        if (hadItem) return WidgetContent()

        val saved = withTimeoutOrNull(SAVED_STATE_TIMEOUT_MS) { PlaybackStateStore.get(context).read() }
        return if (saved == null) WidgetContent() else WidgetContent(
            title = saved.title.widgetText(),
            artist = saved.artist.widgetText(),
            hasItem = true,
            canPlay = true,
        )
    }

    private data class Rendered(val content: WidgetContent, val layout: WidgetLayout)

    private data class DecodedCover(val source: WidgetArtwork, val bitmap: Bitmap?)
}

private fun CharSequence?.widgetText(): String? = this?.take(256)?.toString()?.takeUnless(String::isBlank)

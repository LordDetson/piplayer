package io.github.lorddetson.piplayer.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.util.SizeF
import android.view.KeyEvent
import android.widget.RemoteViews
import androidx.annotation.OptIn
import androidx.annotation.RequiresApi
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.PlaybackPendingIntentBuilder
import io.github.lorddetson.piplayer.MainActivity
import io.github.lorddetson.piplayer.R
import io.github.lorddetson.piplayer.playback.PlaybackService
import io.github.lorddetson.piplayer.ui.Places

internal data class WidgetContent(
    val title: String? = null,
    val artist: String? = null,
    val hasItem: Boolean = false,
    val canPlay: Boolean = false,
    val pause: Boolean = false,
    val previous: Boolean = false,
    val next: Boolean = false,
    val artwork: WidgetArtwork? = null,
)

internal enum class WidgetLayout {
    COMPACT, WIDE, ORIENTATIONS, RESPONSIVE;

    fun views(context: Context, content: WidgetContent, cover: Bitmap?): RemoteViews {
        fun compact() = widgetViews(context, R.layout.playback_widget, content, cover)
        fun wide() = widgetViews(context, R.layout.playback_widget_wide, content, cover)
        return when (this) {
            COMPACT -> compact()
            WIDE -> wide()
            ORIENTATIONS -> RemoteViews(wide(), compact())
            RESPONSIVE -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                responsiveViews(context, compact(), wide())
            } else {
                compact()
            }
        }
    }

    companion object {
        fun forId(context: Context, manager: AppWidgetManager, id: Int): WidgetLayout {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) return RESPONSIVE
            val options = manager.getAppWidgetOptions(id)
            val wideWidth = context.widgetDp(R.dimen.widget_wide_width)
            return when {
                options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH) >= wideWidth -> WIDE
                options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH) >= wideWidth -> ORIENTATIONS
                else -> COMPACT
            }
        }
    }
}

@RequiresApi(Build.VERSION_CODES.S)
private fun responsiveViews(context: Context, compact: RemoteViews, wide: RemoteViews): RemoteViews {
    val height = context.widgetDp(R.dimen.widget_compact_height)
    return RemoteViews(mapOf(
        SizeF(context.widgetDp(R.dimen.widget_compact_width), height) to compact,
        SizeF(context.widgetDp(R.dimen.widget_wide_width), height) to wide,
    ))
}

private fun Context.widgetDp(dimension: Int): Float = resources.getDimension(dimension) / resources.displayMetrics.density

private fun widgetViews(context: Context, layout: Int, content: WidgetContent, cover: Bitmap?) =
    RemoteViews(context.packageName, layout).apply {
        val untitled = if (content.hasItem) R.string.playlist_unknown_title else R.string.widget_empty
        setTextViewText(R.id.widget_title, content.title ?: context.getString(untitled))
        setTextViewText(R.id.widget_artist, content.artist.orEmpty())
        if (cover == null) setImageViewResource(R.id.widget_artwork, R.drawable.ic_player_cover)
        else setImageViewBitmap(R.id.widget_artwork, cover)
        setContentDescription(
            R.id.widget_play_pause,
            context.getString(if (content.pause) R.string.player_pause else R.string.player_play),
        )
        setImageViewResource(R.id.widget_play_pause, if (content.pause) R.drawable.ic_player_pause else R.drawable.ic_player_play)
        setOnClickPendingIntent(android.R.id.background, PlaybackWidgetActions.openApp(context))
        transport(R.id.widget_previous, content.previous) {
            PlaybackWidgetActions.skip(context, Player.COMMAND_SEEK_TO_PREVIOUS)
        }
        transport(R.id.widget_play_pause, content.canPlay) { PlaybackWidgetActions.playPause(context, content.pause) }
        transport(R.id.widget_next, content.next) { PlaybackWidgetActions.skip(context, Player.COMMAND_SEEK_TO_NEXT) }
    }

private inline fun RemoteViews.transport(id: Int, enabled: Boolean, action: () -> PendingIntent) {
    setBoolean(id, "setEnabled", enabled)
    setOnClickPendingIntent(id, if (enabled) action() else null)
}

@OptIn(UnstableApi::class)
internal object PlaybackWidgetActions {
    const val ACTION_PAUSE = "io.github.lorddetson.piplayer.widget.action.PAUSE"
    const val ACTION_PREVIOUS = "io.github.lorddetson.piplayer.widget.action.PREVIOUS"
    const val ACTION_NEXT = "io.github.lorddetson.piplayer.widget.action.NEXT"
    private const val FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

    fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
        context,
        0,
        Intent(context, MainActivity::class.java)
            .setAction(Intent.ACTION_MAIN)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(Places.EXTRA_PLACE, Places.NOW_PLAYING),
        FLAGS,
    )

    fun skip(context: Context, command: Int): PendingIntent = activeControl(context, when (command) {
        Player.COMMAND_SEEK_TO_PREVIOUS -> ACTION_PREVIOUS
        Player.COMMAND_SEEK_TO_NEXT -> ACTION_NEXT
        else -> error("Unsupported widget skip command: $command")
    })

    fun playPause(context: Context, pause: Boolean): PendingIntent {
        if (pause) return activeControl(context, ACTION_PAUSE)
        // The Play button uses Media3's explicit service envelope with a discrete Play key, so another tap while the
        // launcher still shows Play never pauses. This is the action that can restore a queue in a stopped service.
        val key = KeyEvent.KEYCODE_MEDIA_PLAY
        val intent = PlaybackPendingIntentBuilder.createMediaButtonIntent(
            context, Player.COMMAND_PLAY_PAUSE, Bundle.EMPTY, null, PlaybackService::class.java,
        ).putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, key))
        return PendingIntent.getForegroundService(context, key, intent, FLAGS)
    }

    private fun activeControl(context: Context, action: String): PendingIntent = PendingIntent.getBroadcast(
        context, 0, Intent(context, PlaybackWidgetProvider::class.java).setAction(action), FLAGS,
    )
}

/** Only the current session's supplied picture is decoded. The launcher gets a small bitmap even for large covers. */
internal class WidgetArtwork(private val bytes: ByteArray) {
    override fun equals(other: Any?): Boolean = other is WidgetArtwork && bytes.contentEquals(other.bytes)

    override fun hashCode(): Int = bytes.contentHashCode()

    fun decode(): Bitmap? {
        if (bytes.size > MAX_ENCODED_BYTES) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        val largest = maxOf(bounds.outWidth, bounds.outHeight)
        while (largest / sample > MAX_EDGE_PX) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }

    private companion object {
        const val MAX_EDGE_PX = 192
        const val MAX_ENCODED_BYTES = 16 * 1024 * 1024
    }
}

package io.github.lorddetson.piplayer.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.media3.common.Player
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** The launcher can place or resize a widget without connecting to the playback service. */
class PlaybackWidgetProvider : AppWidgetProvider() {
    override fun onReceive(context: Context, intent: Intent) {
        val command = when (intent.action) {
            PlaybackWidgetActions.ACTION_PAUSE -> Player.COMMAND_PLAY_PAUSE
            PlaybackWidgetActions.ACTION_PREVIOUS -> Player.COMMAND_SEEK_TO_PREVIOUS
            PlaybackWidgetActions.ACTION_NEXT -> Player.COMMAND_SEEK_TO_NEXT
            else -> return super.onReceive(context, intent)
        }
        if (!PlaybackWidgetUpdates.control(command)) {
            PlaybackWidgetUpdates.invalidate()
            refresh(context)
        }
    }

    override fun onUpdate(context: Context, manager: AppWidgetManager, appWidgetIds: IntArray) {
        refresh(context, force = appWidgetIds)
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, appWidgetId: Int, options: Bundle) {
        refresh(context)
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        PlaybackWidgetUpdates.forget(appWidgetIds)
    }

    private fun refresh(context: Context, force: IntArray = intArrayOf()) {
        val result = goAsync()
        val update = PlaybackWidgetUpdates.refresh(context.applicationContext, force)
        if (result == null) return
        receiverScope.launch {
            try {
                // The shared render can be superseded repeatedly while this broadcast has its own deadline.
                withTimeoutOrNull(BROADCAST_TIMEOUT_MS) { update.join() }
            } finally {
                result.finish()
            }
        }
    }

    private companion object {
        const val BROADCAST_TIMEOUT_MS = 8_000L
        val receiverScope = MainScope()
    }
}

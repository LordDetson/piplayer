package io.github.lorddetson.piplayer.ui

import android.content.Intent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The batch notification, launcher shortcut, and playback widget ask the activity to open a place. A request
 * reaches the screens through [requested], including when the single-top activity is already running.
 */
object Places {

    /** The extra of the activity's intent that names a place to open. */
    const val EXTRA_PLACE = "io.github.lorddetson.piplayer.EXTRA_PLACE"

    /** The Fix tab, where a batch waits for review (TI §8). */
    const val FIX = "fix"

    /** The full player, opened by the launcher shortcut or playback widget. */
    const val NOW_PLAYING = "now_playing"

    private val mutableRequested = MutableStateFlow<String?>(null)

    /** The place asked for and not opened yet, if any. */
    val requested: StateFlow<String?> = mutableRequested.asStateFlow()

    /** Asks for [place] to open; a place asked for twice stays one request. */
    fun request(place: String) {
        mutableRequested.value = place
    }

    /** Clears [place] if it is the one asked for, and says whether it was: the app opens a request once. */
    fun take(place: String): Boolean = mutableRequested.compareAndSet(place, null)

    /** The place [intent] asks for, if it names one the app knows. */
    fun of(intent: Intent?): String? =
        intent?.getStringExtra(EXTRA_PLACE)?.takeIf { it == FIX || it == NOW_PLAYING }
}

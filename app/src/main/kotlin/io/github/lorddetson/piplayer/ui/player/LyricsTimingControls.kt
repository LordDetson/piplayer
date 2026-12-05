package io.github.lorddetson.piplayer.ui.player

import android.util.Log
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.lorddetson.piplayer.R
import io.github.lorddetson.piplayer.playback.PlaybackService
import io.github.lorddetson.piplayer.settings.LyricsOffset
import io.github.lorddetson.piplayer.settings.LyricsOutputClass
import io.github.lorddetson.piplayer.settings.LyricsTimingSettings
import io.github.lorddetson.piplayer.userdata.TrackLyricsOffsets
import io.github.lorddetson.piplayer.userdata.UserData
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private enum class TimingScope(val tag: String) {
    GLOBAL("lyrics-offset-global"),
    TRACK("lyrics-offset-track"),
    OUTPUT("lyrics-offset-output"),
}

private data class TrackOffset(val value: Int?)

/** Dismissing the sheet or rotating must not cancel an adjustment already requested by the user. */
private val timingWrites = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
private val timingMutation = Mutex()
private const val TAG = "LyricsTimingControls"

@Composable
internal fun LyricsTimingControls(
    contentKey: String?,
    isCurrent: () -> Boolean,
    content: @Composable (delayMs: Long) -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val settings = remember(context) { LyricsTimingSettings(context) }
    val trackOffsets = remember(context) { TrackLyricsOffsets(UserData.database(context)) }
    val amountByTrack = if (contentKey == null) null else key(contentKey) {
        val flow = remember(contentKey, trackOffsets) {
            trackOffsets.observe(contentKey).map { TrackOffset(it) }.catch {
                Log.w(TAG, "The track offset could not be read", it)
                emit(TrackOffset(null))
            }
        }
        val amount by flow.collectAsStateWithLifecycle(initialValue = null)
        amount
    }

    val global by settings.global.collectAsStateWithLifecycle(initialValue = null)
    val outputs by settings.perOutput.collectAsStateWithLifecycle(initialValue = null)
    val output by PlaybackService.lyricsAudioOutput.collectAsStateWithLifecycle()
    val globalAmount = global ?: return
    if (outputs == null || (contentKey != null && amountByTrack == null)) return

    val trackAmount = amountByTrack?.value
    val outputAmount = output?.let { outputs?.get(it) }
    var selected by remember { mutableStateOf(TimingScope.GLOBAL) }
    val available = when (selected) {
        TimingScope.GLOBAL -> true
        TimingScope.TRACK -> trackAmount != null
        TimingScope.OUTPUT -> outputAmount != null
    }
    val scope = if (available) selected else TimingScope.GLOBAL
    val amount = when (scope) {
        TimingScope.GLOBAL -> globalAmount
        TimingScope.TRACK -> checkNotNull(trackAmount)
        TimingScope.OUTPUT -> checkNotNull(outputAmount)
    }
    val effective = globalAmount + (trackAmount ?: 0) + (outputAmount ?: 0)
    val adjust: (Int?) -> Unit = { delta ->
        if (isCurrent() && (scope != TimingScope.OUTPUT || output == PlaybackService.lyricsAudioOutput.value)) {
            timingWrites.launch {
                timingMutation.withLock {
                    try {
                        when (scope) {
                            TimingScope.GLOBAL -> settings.adjustGlobal(delta)
                            TimingScope.TRACK -> contentKey?.let { trackOffsets.adjust(it, delta) }
                            TimingScope.OUTPUT -> output?.let { settings.adjustOutput(it, delta) }
                        }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        Log.w(TAG, "The lyrics offset could not be saved", error)
                    }
                }
            }
        }
    }

    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TimingChip(TimingScope.GLOBAL, scope, R.string.lyrics_timing_global) { selected = it }
        TimingChip(TimingScope.TRACK, scope, R.string.lyrics_timing_track, trackAmount != null) { selected = it }
        TimingChip(TimingScope.OUTPUT, scope, output.label(), outputAmount != null) { selected = it }
    }
    Text(stringResource(R.string.lyrics_delay_ms, amount))
    Text(stringResource(R.string.lyrics_timing_effective, effective), Modifier.testTag("lyrics-offset-effective"))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(
            onClick = { adjust(-LyricsOffset.STEP_MS) },
            enabled = amount > -LyricsOffset.LIMIT_MS,
            modifier = Modifier.testTag("lyrics-offset-earlier"),
        ) { Text(stringResource(R.string.lyrics_earlier)) }
        TextButton(
            onClick = { adjust(LyricsOffset.STEP_MS) },
            enabled = amount < LyricsOffset.LIMIT_MS,
            modifier = Modifier.testTag("lyrics-offset-later"),
        ) { Text(stringResource(R.string.lyrics_later)) }
        TextButton(
            onClick = { adjust(null) },
            enabled = amount != 0,
            modifier = Modifier.testTag("lyrics-offset-reset"),
        ) { Text(stringResource(R.string.lyrics_reset_offset)) }
    }
    content(effective.toLong())
}

@Composable
private fun TimingChip(
    chip: TimingScope,
    selected: TimingScope,
    label: Int,
    enabled: Boolean = true,
    choose: (TimingScope) -> Unit,
) {
    FilterChip(
        selected = selected == chip,
        enabled = enabled,
        onClick = { choose(chip) },
        label = { Text(stringResource(label)) },
        modifier = Modifier.testTag(chip.tag),
    )
}

private fun LyricsOutputClass?.label() = when (this) {
    null -> R.string.lyrics_timing_output_unknown
    LyricsOutputClass.BUILT_IN -> R.string.lyrics_timing_output_built_in
    LyricsOutputClass.WIRED -> R.string.lyrics_timing_output_wired
    LyricsOutputClass.BLUETOOTH -> R.string.lyrics_timing_output_bluetooth
    LyricsOutputClass.USB -> R.string.lyrics_timing_output_usb
    LyricsOutputClass.HDMI -> R.string.lyrics_timing_output_hdmi
}

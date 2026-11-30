package io.github.lorddetson.piplayer.ui.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import io.github.lorddetson.piplayer.R
import io.github.lorddetson.piplayer.playback.PlaybackOptionChange
import io.github.lorddetson.piplayer.settings.PlaybackOptions
import io.github.lorddetson.piplayer.settings.PlaybackOptionsStore
import java.io.IOException
import java.text.NumberFormat
import kotlin.math.log2
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map

/** Playback parameters follow the controller, including changes made while the sheet is open. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlaybackOptionsSheet(player: MediaController, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val percentFormat = remember(locale) { NumberFormat.getPercentInstance(locale).apply { maximumFractionDigits = 2 } }
    val pitchFormat = remember(locale) { NumberFormat.getNumberInstance(locale).apply { maximumFractionDigits = 2 } }
    val silenceChanges = remember(context) {
        PlaybackOptionsStore(context).changes.map { PlaybackOptionsStore.read(it).skipSilence }
            .catch { if (it !is IOException) throw it }
    }
    val skipSilence by silenceChanges.collectAsStateWithLifecycle(initialValue = false)
    var parameters by remember(player) { mutableStateOf(player.playbackParameters) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
                parameters = playbackParameters
            }
        }
        player.addListener(listener)
        parameters = player.playbackParameters
        onDispose { player.removeListener(listener) }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.testTag("playback-options-sheet").fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                stringResource(R.string.playback_options_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() },
            )
            PlaybackParameterSlider(
                label = stringResource(R.string.playback_options_speed),
                tag = "playback-options-speed",
                effectiveValue = parameters.speed * 100f,
                range = PlaybackOptions.speedRange,
                format = { percentFormat.format(it / 100.0) },
                onSelect = { player.changePlaybackOptions(PlaybackOptionChange(speedPercent = it)) },
            )
            PlaybackParameterSlider(
                label = stringResource(R.string.playback_options_pitch),
                tag = "playback-options-pitch",
                effectiveValue = 12 * log2(parameters.pitch),
                range = PlaybackOptions.pitchRange,
                steps = PlaybackOptions.MAX_PITCH_SEMITONES - PlaybackOptions.MIN_PITCH_SEMITONES - 1,
                format = { pitchFormat.format(it + 0.0) },
                onSelect = { player.changePlaybackOptions(PlaybackOptionChange(pitchSemitones = it)) },
            )
            Row(
                Modifier.testTag("playback-options-skip-silence").fillMaxWidth()
                    .toggleable(value = skipSilence, role = Role.Switch) {
                        player.changePlaybackOptions(PlaybackOptionChange(toggleSkipSilence = true))
                    }.padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.playback_options_skip_silence), Modifier.weight(1f))
                Switch(checked = skipSilence, onCheckedChange = null)
            }
            OutlinedButton(
                onClick = { player.changePlaybackOptions(PlaybackOptionChange.RESET) },
                modifier = Modifier.testTag("playback-options-reset").fillMaxWidth(),
            ) {
                Text(stringResource(R.string.playback_options_reset))
            }
        }
    }
}

@Composable
private fun PlaybackParameterSlider(
    label: String,
    tag: String,
    effectiveValue: Float,
    range: IntRange,
    steps: Int = 0,
    format: (Float) -> String,
    onSelect: (Int) -> Unit,
) {
    var selection by remember { mutableStateOf<Int?>(null) }
    val value = selection?.toFloat() ?: effectiveValue
    val formatted = format(value)
    Column {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(label, Modifier.weight(1f))
            Text(formatted)
        }
        Slider(
            value = value.coerceIn(range.first.toFloat(), range.last.toFloat()),
            onValueChange = { selection = it.roundToInt().coerceIn(range) },
            onValueChangeFinished = {
                selection?.let(onSelect)
                selection = null
            },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            steps = steps,
            modifier = Modifier.testTag(tag).semantics {
                contentDescription = label
                stateDescription = formatted
            },
        )
    }
}

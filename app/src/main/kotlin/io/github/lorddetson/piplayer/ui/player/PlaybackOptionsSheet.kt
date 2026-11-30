package io.github.lorddetson.piplayer.ui.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.platform.LocalResources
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
import io.github.lorddetson.piplayer.settings.ReplayGainMode
import io.github.lorddetson.piplayer.settings.ReplayGainOptions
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
    val optionsChanges = remember(context) {
        PlaybackOptionsStore(context).changes.map { PlaybackOptionsStore.read(it) }
            .catch { if (it !is IOException) throw it }
    }
    val options by optionsChanges.collectAsStateWithLifecycle(initialValue = PlaybackOptions.DEFAULT)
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
            PlaybackOptionSwitch(
                stringResource(R.string.playback_options_skip_silence),
                "playback-options-skip-silence",
                options.skipSilence,
            ) {
                player.changePlaybackOptions(PlaybackOptionChange(toggleSkipSilence = true))
            }
            ReplayGainControls(options.replayGain, pitchFormat) { player.changePlaybackOptions(it) }
            PlaybackOptionSwitch(
                stringResource(R.string.playback_options_transport_fades),
                "playback-options-transport-fades",
                options.transportFades,
            ) { enabled ->
                player.changePlaybackOptions(PlaybackOptionChange(transportFades = enabled))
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
private fun ReplayGainControls(options: ReplayGainOptions, numbers: NumberFormat, onChange: (PlaybackOptionChange) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val title = stringResource(R.string.playback_options_gain)
    val selected = stringResource(options.mode.label)
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, Modifier.weight(1f))
        Box {
            OutlinedButton(
                onClick = { expanded = true },
                modifier = Modifier.testTag("playback-options-gain-mode").semantics {
                    contentDescription = title
                    stateDescription = selected
                },
            ) { Text(selected) }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                for (mode in ReplayGainMode.entries) {
                    DropdownMenuItem(
                        text = { Text(stringResource(mode.label)) },
                        onClick = {
                            expanded = false
                            onChange(PlaybackOptionChange(replayGainMode = mode))
                        },
                        modifier = Modifier.testTag("playback-options-gain-${mode.id}"),
                    )
                }
            }
        }
    }
    if (options.mode != ReplayGainMode.OFF) {
        val resources = LocalResources.current
        val range = ReplayGainOptions.preampRange
        PlaybackParameterSlider(
            label = stringResource(R.string.playback_options_gain_preamp),
            tag = "playback-options-gain-preamp",
            effectiveValue = options.preampDb.toFloat(),
            range = range,
            steps = range.last - range.first - 1,
            format = { resources.getString(R.string.playback_options_gain_decibels, numbers.format(it)) },
            onSelect = { onChange(PlaybackOptionChange(replayGainPreampDb = it)) },
        )
        PlaybackOptionSwitch(
            stringResource(R.string.playback_options_gain_protection),
            "playback-options-gain-protection",
            options.preventClipping,
        ) { enabled -> onChange(PlaybackOptionChange(replayGainPreventClipping = enabled)) }
    }
}

internal val ReplayGainMode.label: Int
    get() = when (this) {
        ReplayGainMode.OFF -> R.string.playback_options_gain_off
        ReplayGainMode.TRACK -> R.string.playback_options_gain_track
        ReplayGainMode.ALBUM -> R.string.playback_options_gain_album
        ReplayGainMode.AUTOMATIC -> R.string.playback_options_gain_auto
    }

@Composable
private fun PlaybackOptionSwitch(label: String, tag: String, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.testTag(tag).fillMaxWidth().toggleable(value = enabled, role = Role.Switch, onValueChange = onChange)
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f))
        Switch(checked = enabled, onCheckedChange = null)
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

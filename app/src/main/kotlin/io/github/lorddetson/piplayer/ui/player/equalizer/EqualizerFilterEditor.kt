package io.github.lorddetson.piplayer.ui.player.equalizer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.lorddetson.piplayer.R
import io.github.lorddetson.piplayer.settings.equalizer.EqualizerFilter
import io.github.lorddetson.piplayer.settings.equalizer.EqualizerFilterType
import io.github.lorddetson.piplayer.settings.equalizer.EqualizerOptions
import io.github.lorddetson.piplayer.settings.equalizer.EqualizerPoint

internal val EqualizerFilterType.label: Int
    get() = when (this) {
        EqualizerFilterType.PK -> R.string.equalizer_filter_peak
        EqualizerFilterType.LSC -> R.string.equalizer_filter_low_shelf
        EqualizerFilterType.HSC -> R.string.equalizer_filter_high_shelf
        EqualizerFilterType.LS -> R.string.equalizer_filter_low_corner_shelf
        EqualizerFilterType.HS -> R.string.equalizer_filter_high_corner_shelf
        EqualizerFilterType.LP -> R.string.equalizer_filter_low_pass
        EqualizerFilterType.HP -> R.string.equalizer_filter_high_pass
        EqualizerFilterType.BP -> R.string.equalizer_filter_band_pass
        EqualizerFilterType.NO -> R.string.equalizer_filter_notch
        EqualizerFilterType.AP -> R.string.equalizer_filter_all_pass
    }

@Composable
internal fun EqualizerFilterDialog(
    filter: EqualizerFilter,
    save: (EqualizerFilter) -> Unit,
    remove: (() -> Unit)?,
    dismiss: () -> Unit,
) {
    var type by rememberSaveable { mutableStateOf(filter.type) }
    var frequency by rememberSaveable { mutableStateOf(filter.frequencyHz.toString()) }
    var gain by rememberSaveable { mutableStateOf(filter.gainDb.toString()) }
    var quality by rememberSaveable { mutableStateOf((filter.q ?: 1f).toString()) }
    var bandwidth by rememberSaveable { mutableStateOf(filter.bandwidthOctaves?.toString().orEmpty()) }
    var enabled by rememberSaveable { mutableStateOf(filter.enabled) }
    val usesBandwidth = filter.bandwidthOctaves != null && !type.isShelf
    val next = EqualizerFilter(
        type,
        frequency.eqNumber(),
        if (type.usesGain) gain.eqNumber() else 0f,
        q = if (usesBandwidth) null else quality.eqNumber(),
        enabled = enabled,
        bandwidthOctaves = if (usesBandwidth) bandwidth.eqNumber() else null,
    )
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(if (remove == null) R.string.equalizer_add_filter else R.string.equalizer_edit_filter)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterTypePicker(type) { type = it }
                EqualizerSwitch(R.string.equalizer_filter_enabled, "equalizer-filter-enabled", enabled) { enabled = it }
                EqualizerNumberField(
                    if (type.isCornerShelf) R.string.equalizer_corner_frequency else R.string.equalizer_frequency,
                    "equalizer-frequency", frequency, EqualizerOptions.FREQUENCY_RANGE,
                ) { frequency = it }
                if (type.usesGain) {
                    EqualizerNumberField(R.string.equalizer_gain, "equalizer-gain", gain, EqualizerOptions.GAIN_RANGE) { gain = it }
                }
                if (usesBandwidth) {
                    EqualizerNumberField(
                        R.string.equalizer_bandwidth, "equalizer-bandwidth", bandwidth, EqualizerOptions.BANDWIDTH_RANGE,
                    ) { bandwidth = it }
                } else {
                    EqualizerNumberField(R.string.equalizer_quality, "equalizer-quality", quality, type.qRange) { quality = it }
                }
                if (remove != null) {
                    TextButton(onClick = remove) { Text(stringResource(R.string.equalizer_remove_filter)) }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { save(next) }, enabled = next.isValid, modifier = Modifier.testTag("equalizer-filter-save")) {
                Text(stringResource(R.string.equalizer_save))
            }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.equalizer_cancel)) } },
    )
}

@Composable
internal fun EqualizerPointDialog(
    point: EqualizerPoint,
    frequencies: Set<Float>,
    save: (EqualizerPoint) -> Unit,
    dismiss: () -> Unit,
) {
    var frequency by rememberSaveable { mutableStateOf(point.frequencyHz.toString()) }
    var gain by rememberSaveable { mutableStateOf(point.gainDb.toString()) }
    val next = EqualizerPoint(frequency.eqNumber(), gain.eqNumber())
    val duplicate = next.frequencyHz in frequencies
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.equalizer_edit_point)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                EqualizerNumberField(
                    R.string.equalizer_frequency, "equalizer-frequency", frequency, EqualizerOptions.FREQUENCY_RANGE,
                    error = if (duplicate) R.string.equalizer_duplicate_frequency else null,
                ) { frequency = it }
                EqualizerNumberField(R.string.equalizer_gain, "equalizer-gain", gain, EqualizerOptions.GAIN_RANGE) { gain = it }
            }
        },
        confirmButton = {
            TextButton(onClick = { save(next) }, enabled = next.isValid && !duplicate, modifier = Modifier.testTag("equalizer-point-save")) {
                Text(stringResource(R.string.equalizer_save))
            }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.equalizer_cancel)) } },
    )
}

@Composable
private fun FilterTypePicker(type: EqualizerFilterType, change: (EqualizerFilterType) -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Box {
        OutlinedButton(
            onClick = { expanded = true },
            modifier = Modifier.fillMaxWidth().testTag("equalizer-filter-type"),
        ) { Text(stringResource(type.label)) }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            for (option in EqualizerFilterType.entries) {
                DropdownMenuItem(
                    text = { Text(stringResource(option.label)) },
                    onClick = { expanded = false; change(option) },
                )
            }
        }
    }
}

@Composable
private fun EqualizerNumberField(
    label: Int,
    tag: String,
    value: String,
    range: ClosedFloatingPointRange<Float>,
    error: Int? = null,
    change: (String) -> Unit,
) {
    val badValue = value.eqNumber() !in range
    OutlinedTextField(
        value = value,
        onValueChange = change,
        modifier = Modifier.fillMaxWidth().testTag(tag),
        label = { Text(stringResource(label)) },
        supportingText = {
            if (error != null) Text(stringResource(error))
            else Text(stringResource(
                R.string.equalizer_range, formatEqualizerNumber(range.start), formatEqualizerNumber(range.endInclusive),
            ))
        },
        singleLine = true,
        isError = badValue || error != null,
    )
}

private val DECIMAL = Regex("""[+-]?(?:[0-9]+(?:[.,][0-9]*)?|[.,][0-9]+)(?:[eE][+-]?[0-9]+)?""")
private fun String.eqNumber(): Float = trim().let { value ->
    if (DECIMAL.matches(value)) value.replace(',', '.').toFloatOrNull() ?: Float.NaN else Float.NaN
}

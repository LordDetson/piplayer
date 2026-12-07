package io.github.lorddetson.piplayer.ui.player.equalizer

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.lorddetson.piplayer.R
import io.github.lorddetson.piplayer.settings.equalizer.EqualizerCurve
import io.github.lorddetson.piplayer.settings.equalizer.EqualizerFilter
import io.github.lorddetson.piplayer.settings.equalizer.EqualizerFilterType
import io.github.lorddetson.piplayer.settings.equalizer.EqualizerOptions
import io.github.lorddetson.piplayer.settings.equalizer.EqualizerPoint
import java.text.NumberFormat
import kotlin.math.log10

internal fun LazyListScope.equalizerCurveItems(
    options: EqualizerOptions,
    update: ((EqualizerOptions) -> EqualizerOptions) -> Unit,
) {
    val curve = options.curve
    fun replace(next: EqualizerCurve) {
        update { current -> if (current.curve == curve) current.copy(curve = next) else current }
    }

    item("curve") { EqualizerCurvePicker(curve, ::replace) }
    when (curve) {
        is EqualizerCurve.GraphicBands -> {
            itemsIndexed(EqualizerOptions.BAND_FREQUENCIES_HZ, key = { index, _ -> "band-$index" }) { index, hz ->
                EqualizerGainSlider(formatEqualizerFrequency(hz), "equalizer-band-$index", curve.gainsDb[index], EqualizerOptions.GAIN_RANGE) { db ->
                    update { current ->
                        val bands = current.curve as? EqualizerCurve.GraphicBands
                        if (bands == null) current else current.copy(
                            curve = EqualizerCurve.GraphicBands(bands.gainsDb.toMutableList().apply { set(index, db) }),
                        )
                    }
                }
            }
        }
        is EqualizerCurve.Parametric -> {
            if (curve.filters.size < EqualizerOptions.MAX_FILTERS) {
                item("add-filter") {
                    var adding by rememberSaveable { mutableStateOf(false) }
                    OutlinedButton(onClick = { adding = true }, modifier = Modifier.testTag("equalizer-add-filter")) {
                        Text(stringResource(R.string.equalizer_add_filter))
                    }
                    if (adding) {
                        val initial = EqualizerFilter(
                            EqualizerFilterType.PK, 1_000f, 0f, 1f,
                        )
                        EqualizerFilterDialog(
                            filter = initial,
                            save = { replace(EqualizerCurve.Parametric(curve.filters + it)); adding = false },
                            remove = null,
                            dismiss = { adding = false },
                        )
                    }
                }
            }
            itemsIndexed(curve.filters, key = { index, _ -> "filter-$index" }) { index, filter ->
                var editing by rememberSaveable(filter) { mutableStateOf(false) }
                ListItem(
                    headlineContent = {
                        Text(stringResource(R.string.equalizer_filter_heading, index + 1, stringResource(filter.type.label)))
                    },
                    supportingContent = {
                        val width = filter.bandwidthOctaves?.let {
                            stringResource(R.string.equalizer_bandwidth_value, formatEqualizerNumber(it))
                        } ?: stringResource(R.string.equalizer_quality_value, formatEqualizerNumber(requireNotNull(filter.q)))
                        val frequency = formatEqualizerFrequency(filter.frequencyHz)
                        val state = stringResource(if (filter.enabled) R.string.player_state_on else R.string.player_state_off)
                        val description = if (filter.type.usesGain) {
                            stringResource(
                                R.string.equalizer_filter_description, frequency, formatEqualizerGain(filter.gainDb), width, state,
                            )
                        } else {
                            stringResource(R.string.equalizer_filter_description_no_gain, frequency, width, state)
                        }
                        Text(description)
                    },
                    modifier = Modifier.testTag("equalizer-filter-$index").clickable { editing = true },
                )
                if (editing) {
                    EqualizerFilterDialog(
                        filter = filter,
                        save = { edited ->
                            replace(EqualizerCurve.Parametric(curve.filters.toMutableList().apply { set(index, edited) }))
                            editing = false
                        },
                        remove = {
                            replace(EqualizerCurve.Parametric(curve.filters.toMutableList().apply { removeAt(index) }))
                            editing = false
                        },
                        dismiss = { editing = false },
                    )
                }
            }
        }
        is EqualizerCurve.GraphicResponse -> {
            item("graphic-response") { EqualizerResponseGraph(curve.points) }
            itemsIndexed(curve.points, key = { _, point -> point.frequencyHz }) { index, point ->
                var editing by rememberSaveable(point) { mutableStateOf(false) }
                ListItem(
                    headlineContent = { Text(formatEqualizerFrequency(point.frequencyHz)) },
                    supportingContent = { Text(formatEqualizerGain(point.gainDb)) },
                    modifier = Modifier.testTag("equalizer-point-$index").clickable { editing = true },
                )
                if (editing) {
                    EqualizerPointDialog(
                        point = point,
                        frequencies = curve.points.asSequence().filterIndexed { i, _ -> i != index }.map { it.frequencyHz }.toSet(),
                        save = { edited ->
                            val points = curve.points.toMutableList().apply { set(index, edited) }.sortedBy { it.frequencyHz }
                            replace(EqualizerCurve.GraphicResponse(points))
                            editing = false
                        },
                        dismiss = { editing = false },
                    )
                }
            }
        }
    }
}

@Composable
private fun EqualizerCurvePicker(curve: EqualizerCurve, change: (EqualizerCurve) -> Unit) {
    val graphic = EqualizerOptions().curve
    val parametric = EqualizerCurve.Parametric(emptyList())
    var expanded by remember { mutableStateOf(false) }
    var replacement by remember(curve) { mutableStateOf<EqualizerCurve?>(null) }
    val current = when (curve) {
        is EqualizerCurve.GraphicBands -> R.string.equalizer_graphic_bands
        is EqualizerCurve.Parametric -> R.string.equalizer_parametric
        is EqualizerCurve.GraphicResponse -> R.string.equalizer_graphic_response
    }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            stringResource(R.string.equalizer_curve),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { heading() },
        )
        OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth().testTag("equalizer-curve")) {
            Text(stringResource(current))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            if (curve !is EqualizerCurve.GraphicBands) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.equalizer_graphic_bands)) },
                    onClick = {
                        expanded = false
                        if (curve == parametric) change(graphic) else replacement = graphic
                    },
                )
            }
            if (curve !is EqualizerCurve.Parametric) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.equalizer_parametric)) },
                    onClick = {
                        expanded = false
                        if (curve == graphic) change(parametric) else replacement = parametric
                    },
                )
            }
        }
    }
    replacement?.let { next ->
        AlertDialog(
            onDismissRequest = { replacement = null },
            title = { Text(stringResource(R.string.equalizer_replace_curve)) },
            text = { Text(stringResource(R.string.equalizer_replace_curve_hint)) },
            confirmButton = {
                TextButton(onClick = { replacement = null; change(next) }) { Text(stringResource(R.string.equalizer_replace)) }
            },
            dismissButton = {
                TextButton(onClick = { replacement = null }) { Text(stringResource(R.string.equalizer_cancel)) }
            },
        )
    }
}

@Composable
private fun EqualizerResponseGraph(points: List<EqualizerPoint>) {
    val color = MaterialTheme.colorScheme.primary
    val zero = MaterialTheme.colorScheme.outlineVariant
    val label = pluralStringResource(R.plurals.equalizer_point_count, points.size, points.size)
    val minLog = log10(EqualizerOptions.FREQUENCY_RANGE.start)
    val maxLog = log10(EqualizerOptions.FREQUENCY_RANGE.endInclusive)
    val gainRange = EqualizerOptions.GAIN_RANGE
    Column {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Canvas(Modifier.fillMaxWidth().height(100.dp).semantics { contentDescription = label }) {
            fun x(hz: Float) = (log10(hz) - minLog) / (maxLog - minLog) * size.width
            fun y(db: Float) = (gainRange.endInclusive - db) / (gainRange.endInclusive - gainRange.start) * size.height
            drawLine(zero, start = Offset(0f, y(0f)), end = Offset(size.width, y(0f)), strokeWidth = 1.dp.toPx())
            val path = Path().apply {
                moveTo(0f, y(points.first().gainDb))
                points.forEach { lineTo(x(it.frequencyHz), y(it.gainDb)) }
                lineTo(size.width, y(points.last().gainDb))
            }
            drawPath(path, color, style = Stroke(width = 2.dp.toPx()))
        }
    }
}

@Composable
internal fun formatEqualizerNumber(value: Float): String {
    val locale = LocalConfiguration.current.locales[0]
    val format = remember(locale) {
        NumberFormat.getNumberInstance(locale).apply {
            maximumFractionDigits = 5
            isGroupingUsed = false
        }
    }
    return format.format(value)
}

@Composable
internal fun formatEqualizerGain(value: Float): String =
    stringResource(R.string.equalizer_db, formatEqualizerNumber(value))

@Composable
private fun formatEqualizerFrequency(value: Float): String =
    stringResource(R.string.equalizer_hz, formatEqualizerNumber(value))

package io.github.lorddetson.piplayer.ui.player.equalizer

import android.content.ActivityNotFoundException
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.lorddetson.piplayer.R
import io.github.lorddetson.piplayer.settings.equalizer.EqualizerFileResult
import io.github.lorddetson.piplayer.settings.equalizer.EqualizerOptions
import io.github.lorddetson.piplayer.settings.equalizer.EqualizerPreset
import io.github.lorddetson.piplayer.settings.equalizer.EqualizerPresetFiles
import io.github.lorddetson.piplayer.settings.equalizer.EqualizerStore
import java.io.IOException
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EqualizerSheet(openAndroidPanel: (() -> Unit)?, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val store = remember(context) { EqualizerStore(context) }
    val scope = rememberCoroutineScope()
    var status by rememberSaveable { mutableStateOf<Int?>(null) }
    var exportedDocument by rememberSaveable { mutableStateOf<String?>(null) }
    var presetDialog by rememberSaveable(stateSaver = equalizerPresetDialogSaver) {
        mutableStateOf<EqualizerPresetDialog>(EqualizerPresetDialog.Closed)
    }
    val states = remember(store) { store.states.catch { if (it !is IOException) throw it } }
    val state by states.collectAsStateWithLifecycle(initialValue = null)
    val update: ((EqualizerOptions) -> EqualizerOptions) -> Unit = { transform ->
        scope.launch { status = if (store.update(transform)) null else R.string.equalizer_write_failed }
    }

    val importPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    context.contentResolver.openInputStream(uri)?.use(EqualizerPresetFiles::read)
                        ?: EqualizerFileResult.Unreadable
                } catch (_: IOException) {
                    EqualizerFileResult.Unreadable
                } catch (_: SecurityException) {
                    EqualizerFileResult.Unreadable
                }
            }
            status = when (result) {
                is EqualizerFileResult.Loaded ->
                    if (store.applyImported(result)) R.string.equalizer_imported else R.string.equalizer_import_conflict
                EqualizerFileResult.Invalid -> R.string.equalizer_import_invalid
                EqualizerFileResult.UnsupportedVersion -> R.string.equalizer_import_version
                EqualizerFileResult.TooLarge -> R.string.equalizer_import_large
                EqualizerFileResult.Unreadable -> R.string.equalizer_import_unreadable
            }
        }
    }
    val exportPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val snapshot = exportedDocument
        exportedDocument = null
        if (uri != null && snapshot != null) scope.launch {
            val written = writePreset(context.contentResolver, uri, snapshot)
            status = if (written) R.string.equalizer_exported else R.string.equalizer_export_failed
        }
    }
    val export: (EqualizerPreset) -> Unit = { preset ->
        exportedDocument = EqualizerPresetFiles.export(preset).decodeToString()
        try {
            exportPicker.launch("PiPlayer-equalizer.json")
        } catch (_: ActivityNotFoundException) {
            exportedDocument = null
            status = R.string.equalizer_export_failed
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.player_equalizer),
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.weight(1f).semantics { heading() },
                )
                TextButton(onClick = onDismiss, modifier = Modifier.testTag("equalizer-close")) {
                    Text(stringResource(R.string.equalizer_close))
                }
            }
            LazyColumn(
                Modifier.fillMaxWidth().weight(1f, fill = false).testTag("equalizer-sheet"),
                contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 4.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val snapshot = state
                if (snapshot == null) {
                    item { CircularProgressIndicator() }
                    return@LazyColumn
                }
                val options = snapshot.options
                item {
                    EqualizerSwitch(R.string.equalizer_enabled, "equalizer-enabled", options.enabled) { enabled ->
                        update { it.copy(enabled = enabled) }
                    }
                }
                item {
                    EqualizerPresetPicker(
                        state = snapshot,
                        selectBuiltIn = { preset -> update { preset.copy(enabled = it.enabled) } },
                        selectSaved = { preset ->
                            scope.launch { status = if (store.select(preset)) null else R.string.equalizer_write_failed }
                        },
                        showDialog = { presetDialog = it },
                    )
                }
                item {
                    OutlinedButton(
                        onClick = {
                            try {
                                importPicker.launch(arrayOf("*/*"))
                            } catch (_: ActivityNotFoundException) {
                                status = R.string.equalizer_import_unreadable
                            }
                        },
                        modifier = Modifier.fillMaxWidth().testTag("equalizer-import"),
                    ) { Text(stringResource(R.string.equalizer_import)) }
                }
                status?.let { label ->
                    item {
                        Text(
                            stringResource(label),
                            modifier = Modifier.testTag("equalizer-status").semantics { liveRegion = LiveRegionMode.Polite },
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
                if (openAndroidPanel != null) {
                    item {
                        TextButton(onClick = openAndroidPanel, modifier = Modifier.testTag("equalizer-system-panel")) {
                            Text(stringResource(R.string.equalizer_system_panel))
                        }
                    }
                }
                item {
                    EqualizerSwitch(R.string.equalizer_advanced, "equalizer-advanced", snapshot.advanced) { advanced ->
                        scope.launch {
                            if (!store.setAdvanced(advanced)) status = R.string.equalizer_write_failed
                        }
                    }
                }
                item {
                    EqualizerGainSlider(stringResource(R.string.equalizer_bass), "equalizer-bass", options.bassDb, EqualizerOptions.TONE_RANGE) {
                        update { current -> current.copy(bassDb = it) }
                    }
                }
                item {
                    EqualizerGainSlider(
                        stringResource(R.string.equalizer_treble), "equalizer-treble", options.trebleDb, EqualizerOptions.TONE_RANGE,
                    ) { update { current -> current.copy(trebleDb = it) } }
                }
                if (snapshot.advanced) {
                    item { EqualizerHeadroom(options, update) }
                    equalizerCurveItems(options, update)
                }
            }
        }
        EqualizerPresetDialogs(
            dialog = presetDialog,
            presets = state?.presets,
            showDialog = { presetDialog = it },
            save = store::save,
            delete = store::delete,
            export = export,
        )
    }
}

private suspend fun writePreset(resolver: android.content.ContentResolver, uri: Uri, snapshot: String): Boolean =
    withContext(Dispatchers.IO) {
        try {
            resolver.openOutputStream(uri, "wt")?.use { it.write(snapshot.encodeToByteArray()) } != null
        } catch (_: IOException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

@Composable
private fun EqualizerHeadroom(options: EqualizerOptions, update: ((EqualizerOptions) -> EqualizerOptions) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        EqualizerGainSlider(
            stringResource(R.string.equalizer_preamp), "equalizer-preamp", options.preampDb, EqualizerOptions.PREAMP_RANGE,
        ) { update { current -> current.copy(preampDb = it) } }
        Text(stringResource(R.string.equalizer_headroom_hint), style = MaterialTheme.typography.bodySmall)
        EqualizerSwitch(R.string.equalizer_limiter, "equalizer-limiter", options.limiterEnabled) { enabled ->
            update { it.copy(limiterEnabled = enabled) }
        }
    }
}

@Composable
internal fun EqualizerSwitch(label: Int, tag: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().testTag(tag).toggleable(checked, role = Role.Switch, onValueChange = change)
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(label), Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
internal fun EqualizerGainSlider(
    label: String,
    tag: String,
    gain: Float,
    range: ClosedFloatingPointRange<Float>,
    change: (Float) -> Unit,
) {
    var selection by remember(gain) { mutableFloatStateOf(gain) }
    val description = formatEqualizerGain(selection)
    Column {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(label, Modifier.weight(1f))
            Text(description)
        }
        Slider(
            value = selection,
            onValueChange = { selection = (it * 10).roundToInt() / 10f },
            onValueChangeFinished = { change(selection) },
            valueRange = range,
            modifier = Modifier.testTag(tag).semantics {
                contentDescription = label
                stateDescription = description
            },
        )
    }
}

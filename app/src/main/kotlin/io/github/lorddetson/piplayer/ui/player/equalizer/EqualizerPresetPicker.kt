package io.github.lorddetson.piplayer.ui.player.equalizer

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import io.github.lorddetson.piplayer.R
import io.github.lorddetson.piplayer.settings.configuration.ConfigurationJsonReader
import io.github.lorddetson.piplayer.settings.equalizer.EqualizerEditorState
import io.github.lorddetson.piplayer.settings.equalizer.EqualizerOptions
import io.github.lorddetson.piplayer.settings.equalizer.EqualizerPreset
import io.github.lorddetson.piplayer.settings.equalizer.equalizerPresetJson
import io.github.lorddetson.piplayer.settings.equalizer.readEqualizerPreset
import kotlinx.coroutines.launch

private data class BuiltInPreset(val label: Int, val options: EqualizerOptions)

private val builtInPresets = listOf(
    BuiltInPreset(R.string.equalizer_preset_flat, EqualizerOptions()),
    BuiltInPreset(R.string.equalizer_preset_bass, EqualizerOptions(bassDb = 5f, preampDb = -5f)),
    BuiltInPreset(R.string.equalizer_preset_treble, EqualizerOptions(trebleDb = 5f, preampDb = -5f)),
)

internal sealed interface EqualizerPresetDialog {
    data object Closed : EqualizerPresetDialog
    data object Manage : EqualizerPresetDialog
    data class Actions(val preset: EqualizerPreset) : EqualizerPresetDialog
    data class Name(val previous: EqualizerPreset?) : EqualizerPresetDialog
}

// Store the snapshot that save and delete compare against, even if the preset changes while the dialog is open.
internal val equalizerPresetDialogSaver = listSaver<EqualizerPresetDialog, String>(
    save = { dialog ->
        when (dialog) {
            EqualizerPresetDialog.Closed -> emptyList()
            EqualizerPresetDialog.Manage -> listOf("manage")
            is EqualizerPresetDialog.Actions -> listOf("actions", equalizerPresetJson(dialog.preset).toString())
            is EqualizerPresetDialog.Name -> dialog.previous?.let { listOf("edit", equalizerPresetJson(it).toString()) }
                ?: listOf("new")
        }
    },
    restore = { saved ->
        when (saved.firstOrNull()) {
            "manage" -> EqualizerPresetDialog.Manage
            "actions" -> saved.getOrNull(1)?.let(::restorePreset)?.let { EqualizerPresetDialog.Actions(it) }
            "edit" -> saved.getOrNull(1)?.let(::restorePreset)?.let { EqualizerPresetDialog.Name(it) }
            "new" -> EqualizerPresetDialog.Name(null)
            else -> null
        }
    },
)

private fun restorePreset(json: String): EqualizerPreset? = try {
    readEqualizerPreset(ConfigurationJsonReader(json).read())
} catch (_: IllegalArgumentException) {
    null
}

@Composable
internal fun EqualizerPresetPicker(
    state: EqualizerEditorState,
    selectBuiltIn: (EqualizerOptions) -> Unit,
    selectSaved: (EqualizerPreset) -> Unit,
    showDialog: (EqualizerPresetDialog) -> Unit,
) {
    var menu by rememberSaveable { mutableStateOf(false) }
    val label = stringResource(R.string.equalizer_presets)
    val builtIn = builtInPresets.find { it.options.copy(enabled = state.options.enabled) == state.options }
    val selected = state.presets.find { it.options == state.options }?.name
        ?: stringResource(builtIn?.label ?: R.string.equalizer_preset_custom)

    Box {
        OutlinedButton(
            onClick = { menu = true },
            modifier = Modifier.fillMaxWidth().testTag("equalizer-preset").semantics {
                contentDescription = label
                stateDescription = selected
            },
        ) { Text(stringResource(R.string.equalizer_preset_selection, selected)) }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            for (preset in builtInPresets) {
                DropdownMenuItem(
                    text = { Text(stringResource(preset.label)) },
                    onClick = { menu = false; selectBuiltIn(preset.options) },
                )
            }
            for (preset in state.presets) {
                DropdownMenuItem(
                    text = { Text(preset.name) },
                    onClick = { menu = false; selectSaved(preset) },
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.equalizer_preset_save_new)) },
                onClick = { menu = false; showDialog(EqualizerPresetDialog.Name(null)) },
                modifier = Modifier.testTag("equalizer-save-new"),
            )
            if (state.presets.isNotEmpty()) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.equalizer_preset_manage)) },
                    onClick = { menu = false; showDialog(EqualizerPresetDialog.Manage) },
                    modifier = Modifier.testTag("equalizer-manage-presets"),
                )
            }
        }
    }
}

@Composable
internal fun EqualizerPresetDialogs(
    dialog: EqualizerPresetDialog,
    presets: List<EqualizerPreset>?,
    showDialog: (EqualizerPresetDialog) -> Unit,
    save: suspend (String, EqualizerPreset?, Boolean) -> Boolean,
    delete: suspend (EqualizerPreset) -> Boolean,
    export: (EqualizerPreset) -> Unit,
) {
    val dismiss = { showDialog(EqualizerPresetDialog.Closed) }
    when (dialog) {
        EqualizerPresetDialog.Closed -> Unit
        EqualizerPresetDialog.Manage -> AlertDialog(
            onDismissRequest = dismiss,
            title = { Text(stringResource(R.string.equalizer_preset_manage)) },
            text = {
                if (presets == null) {
                    CircularProgressIndicator()
                } else {
                    LazyColumn(Modifier.heightIn(max = 360.dp)) {
                        items(presets, key = EqualizerPreset::id) { preset ->
                            ListItem(
                                headlineContent = { Text(preset.name) },
                                modifier = Modifier.testTag("equalizer-manage-preset-${preset.id}")
                                    .clickable { showDialog(EqualizerPresetDialog.Actions(preset)) },
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = dismiss) { Text(stringResource(R.string.equalizer_close)) }
            },
        )
        is EqualizerPresetDialog.Actions -> SavedPresetActions(
            preset = dialog.preset,
            onEdit = { showDialog(EqualizerPresetDialog.Name(dialog.preset)) },
            onExport = { dismiss(); export(dialog.preset) },
            onDismiss = dismiss,
            delete = delete,
        )
        is EqualizerPresetDialog.Name -> PresetNameDialog(dialog.previous, save, onDismiss = dismiss)
    }
}

@Composable
private fun SavedPresetActions(
    preset: EqualizerPreset,
    onEdit: () -> Unit,
    onExport: () -> Unit,
    onDismiss: () -> Unit,
    delete: suspend (EqualizerPreset) -> Boolean,
) {
    var confirming by rememberSaveable { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(preset.name) },
        text = {
            Column {
                if (confirming) {
                    Text(stringResource(R.string.equalizer_preset_delete_hint, preset.name))
                } else {
                    TextButton(onClick = onEdit) { Text(stringResource(R.string.equalizer_preset_edit)) }
                    TextButton(onClick = onExport, modifier = Modifier.testTag("equalizer-export-preset")) {
                        Text(stringResource(R.string.equalizer_preset_export))
                    }
                }
                if (error) {
                    Text(stringResource(R.string.equalizer_write_failed), color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy,
                onClick = {
                    if (confirming) {
                        busy = true
                        scope.launch {
                            if (delete(preset)) onDismiss() else error = true
                            busy = false
                        }
                    } else confirming = true
                },
            ) {
                Text(stringResource(R.string.equalizer_preset_delete))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.equalizer_close)) }
        },
    )
}

@Composable
private fun PresetNameDialog(
    previous: EqualizerPreset?,
    save: suspend (String, EqualizerPreset?, Boolean) -> Boolean,
    onDismiss: () -> Unit,
) {
    var name by rememberSaveable { mutableStateOf(previous?.name.orEmpty()) }
    var useCurrent by rememberSaveable { mutableStateOf(previous == null) }
    var error by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (previous == null) R.string.equalizer_preset_save_new else R.string.equalizer_preset_edit)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it; error = false },
                    modifier = Modifier.fillMaxWidth().testTag("equalizer-preset-name"),
                    label = { Text(stringResource(R.string.equalizer_preset_name)) },
                    singleLine = true,
                    isError = error,
                )
                if (previous != null) {
                    EqualizerSwitch(R.string.equalizer_preset_use_current, "equalizer-preset-update", useCurrent) { useCurrent = it }
                }
                if (error) {
                    Text(stringResource(R.string.equalizer_preset_save_failed), color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && EqualizerPreset.isValidName(name.trim()),
                onClick = {
                    busy = true
                    scope.launch {
                        if (save(name, previous, useCurrent)) onDismiss() else error = true
                        busy = false
                    }
                },
                modifier = Modifier.testTag("equalizer-preset-save"),
            ) { Text(stringResource(R.string.equalizer_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.equalizer_cancel)) } },
    )
}

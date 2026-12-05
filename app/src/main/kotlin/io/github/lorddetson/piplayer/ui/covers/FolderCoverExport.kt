package io.github.lorddetson.piplayer.ui.covers

import android.provider.MediaStore
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.lorddetson.piplayer.R
import io.github.lorddetson.piplayer.covers.CoverChoices
import io.github.lorddetson.piplayer.covers.CoverFolder
import io.github.lorddetson.piplayer.covers.Covers
import io.github.lorddetson.piplayer.covers.FolderCoverResult
import io.github.lorddetson.piplayer.covers.FolderCovers
import java.util.Locale
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

private data class ExportPrompt(val albumKey: String, val folders: List<CoverFolder>)

@Composable
internal fun rememberFolderCoverExport(choices: CoverChoices, snackbar: SnackbarHostState): (String) -> Unit {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<ExportPrompt?>(null) }
    var working by remember { mutableStateOf(false) }

    LifecycleResumeEffect(context) {
        val refresh = scope.launch { Covers.refreshFolderCovers(context) }
        onPauseOrDispose { refresh.cancel() }
    }

    pending?.let { export ->
        FolderCoverDestinationDialog(export.folders, onDismiss = { pending = null }) { folder ->
            pending = null
            working = true
            val result = CoverChoices.scope.async { choices.exportAlbumCover(export.albumKey, folder) }
            scope.launch {
                try {
                    snackbar.showSnackbar(resources.getString(exportMessage(result.await())))
                } finally {
                    working = false
                }
            }
        }
    }

    return remember(choices, snackbar, resources) {
        { key ->
            if (!working && pending == null) {
                working = true
                scope.launch {
                    try {
                        val folders = choices.albumCoverDestinations(key)
                        if (folders.isEmpty()) snackbar.showSnackbar(resources.getString(R.string.folder_cover_access_required))
                        else pending = ExportPrompt(key, folders)
                    } finally {
                        working = false
                    }
                }
            }
        }
    }
}

@Composable
internal fun FolderCoverDestinationDialog(folders: List<CoverFolder>, onDismiss: () -> Unit, onSave: (CoverFolder) -> Unit) {
    var selected by remember(folders) { mutableStateOf(folders.singleOrNull()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.folder_cover_save)) },
        text = {
            if (folders.size == 1) Text(destinationLabel(folders.single()))
            else Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()).selectableGroup()) {
                for (folder in folders) {
                    val checked = selected == folder
                    Row(
                        Modifier.fillMaxWidth()
                            .selectable(selected = checked, role = Role.RadioButton, onClick = { selected = folder })
                            .padding(vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = checked, onClick = null)
                        Text(destinationLabel(folder))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { selected?.let(onSave) }, enabled = selected != null) {
                Text(stringResource(R.string.folder_cover_confirm))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.dialog_cancel)) } },
    )
}

@Composable
private fun destinationLabel(folder: CoverFolder): String {
    val volume = if (folder.volume == MediaStore.VOLUME_EXTERNAL_PRIMARY) stringResource(R.string.internal_storage)
    else folder.volume.uppercase(Locale.ROOT)
    return "$volume\n/${folder.relativePath}${FolderCovers.FILE_NAME}"
}

private fun exportMessage(result: FolderCoverResult): Int = when (result) {
    FolderCoverResult.SAVED -> R.string.folder_cover_saved
    FolderCoverResult.OCCUPIED -> R.string.folder_cover_occupied
    FolderCoverResult.UNAVAILABLE -> R.string.folder_cover_access_required
    FolderCoverResult.NO_IMAGE -> R.string.folder_cover_no_image
    FolderCoverResult.FAILED -> R.string.folder_cover_failed
    FolderCoverResult.UNCONFIRMED -> R.string.folder_cover_unconfirmed
}

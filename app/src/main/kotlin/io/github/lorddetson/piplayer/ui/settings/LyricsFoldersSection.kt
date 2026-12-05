package io.github.lorddetson.piplayer.ui.settings

import android.content.ActivityNotFoundException
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import io.github.lorddetson.piplayer.R
import io.github.lorddetson.piplayer.playback.lyrics.LyricsFolderAccess
import io.github.lorddetson.piplayer.playback.lyrics.LyricsFolderGrants
import io.github.lorddetson.piplayer.playback.lyrics.LyricsTree
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LyricsFoldersSection() {
    val context = LocalContext.current.applicationContext
    val grants = remember(context) { LyricsFolderGrants(context) }
    val scope = rememberCoroutineScope()
    var remembered by remember { mutableStateOf(emptyList<LyricsFolderAccess>()) }
    var resume by remember { mutableIntStateOf(0) }
    var failed by rememberSaveable { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { resume++ }
    LaunchedEffect(grants, resume) {
        LyricsFolderGrants.revisions.collectLatest { remembered = grants.status() }
    }
    val choose = rememberLyricsFolderPicker(grants, onFinished = { failed = !it })

    Column {
        SectionTitle(stringResource(R.string.lyrics_folder_title))
        Text(
            stringResource(R.string.lyrics_folder_summary),
            modifier = Modifier.padding(horizontal = 24.dp),
            style = MaterialTheme.typography.bodyMedium,
        )
        TextButton(onClick = { choose(null) }, modifier = Modifier.padding(horizontal = 16.dp).testTag("lyrics-folder-grant")) {
            Text(stringResource(R.string.lyrics_folder_grant))
        }
        for ((tree, available) in remembered) {
            val volume = if (tree.folder.volume == MediaStore.VOLUME_EXTERNAL_PRIMARY) {
                stringResource(R.string.internal_storage)
            } else {
                tree.folder.volume
            }
            Column(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 8.dp)) {
                val path = tree.folder.segments.joinToString("/").ifEmpty { "/" }
                Text(stringResource(R.string.lyrics_folder_location, volume, path), style = MaterialTheme.typography.bodyLarge)
                Text(
                    stringResource(if (available) R.string.lyrics_folder_available else R.string.lyrics_folder_unavailable),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                )
                FlowRow {
                    if (!available) {
                        TextButton(onClick = { choose(tree) }) { Text(stringResource(R.string.lyrics_folder_regrant)) }
                    }
                    TextButton(onClick = { scope.launch { failed = !grants.remove(tree) } }) {
                        Text(stringResource(R.string.lyrics_folder_remove))
                    }
                }
            }
        }
        if (failed) LyricsFolderError(Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
    }
}

@Composable
fun LyricsFolderGrantButton(onChanged: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current.applicationContext
    val grants = remember(context) { LyricsFolderGrants(context) }
    var failed by rememberSaveable { mutableStateOf(false) }
    val choose = rememberLyricsFolderPicker(grants) { changed ->
        failed = !changed
        if (changed) onChanged()
    }
    Column(modifier) {
        TextButton(onClick = { choose(null) }, modifier = Modifier.testTag("lyrics-folder-grant")) {
            Text(stringResource(R.string.lyrics_folder_grant))
        }
        if (failed) LyricsFolderError()
    }
}

@Composable
private fun LyricsFolderError(modifier: Modifier = Modifier) {
    Text(
        stringResource(R.string.lyrics_folder_failed),
        modifier = modifier,
        color = MaterialTheme.colorScheme.error,
        style = MaterialTheme.typography.bodyMedium,
    )
}

@Composable
private fun rememberLyricsFolderPicker(grants: LyricsFolderGrants, onFinished: (Boolean) -> Unit): (LyricsTree?) -> Unit {
    val scope = rememberCoroutineScope()
    var previousUri by rememberSaveable { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val previous = previousUri?.let(Uri::parse)
        previousUri = null
        if (uri != null) scope.launch { onFinished(grants.grant(uri, previous)) }
    }
    return { previous ->
        previousUri = previous?.uri
        val initialUri = previous?.let { DocumentsContract.buildDocumentUriUsingTree(Uri.parse(it.uri), it.documentId) }
        try {
            picker.launch(initialUri)
        } catch (_: ActivityNotFoundException) {
            previousUri = null
            onFinished(false)
        }
    }
}

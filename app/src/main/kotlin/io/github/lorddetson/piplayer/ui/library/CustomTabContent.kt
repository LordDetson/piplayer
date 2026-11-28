package io.github.lorddetson.piplayer.ui.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.lorddetson.piplayer.R
import io.github.lorddetson.piplayer.library.customtabs.CustomTabRecord
import io.github.lorddetson.piplayer.library.customtabs.CustomTabSource
import io.github.lorddetson.piplayer.library.customtabs.CustomTabTemplateSource
import io.github.lorddetson.piplayer.library.customtabs.CustomTabTemplateSourceDocument
import io.github.lorddetson.piplayer.library.customtabs.CustomTabTracks
import io.github.lorddetson.piplayer.library.customtabs.watchCustomTab
import io.github.lorddetson.piplayer.library.identity.Hex
import io.github.lorddetson.piplayer.library.lists.SongQuery
import io.github.lorddetson.piplayer.library.lists.SongSort
import io.github.lorddetson.piplayer.settings.ListOrder
import io.github.lorddetson.piplayer.ui.player.QueueTarget
import io.github.lorddetson.piplayer.ui.selection.SavedSelection
import io.github.lorddetson.piplayer.ui.selection.SavedSelections
import io.github.lorddetson.piplayer.ui.selection.SelectionHolder
import io.github.lorddetson.piplayer.ui.selection.SelectionUi
import io.github.lorddetson.piplayer.ui.selection.isSelected
import io.github.lorddetson.piplayer.ui.songs.AudioAccess
import io.github.lorddetson.piplayer.ui.songs.SelectedSongs
import io.github.lorddetson.piplayer.ui.songs.SongSelection
import io.github.lorddetson.piplayer.ui.songs.SongsContent
import io.github.lorddetson.piplayer.ui.songs.SongsState
import java.security.MessageDigest
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.Json

/** Keeps live selection over recreation and saves the bounded form only for process death. */
internal class CustomTabSelectionViewModel(private val saved: SavedStateHandle) : ViewModel() {
    private var activeSource: String? = saved[SOURCE]
    private var generation = 0L
    private var holder = newHolder(SavedSelections.read(saved).takeIf { activeSource != null })

    fun forSource(source: String): SelectionHolder<Long> {
        if (activeSource != source) {
            clear()
            activeSource = source
            saved[SOURCE] = source
        }
        return holder
    }

    fun clear() {
        if (activeSource == null) return
        holder.end()
        activeSource = null
        saved.remove<String>(SOURCE)
        holder = newHolder(null)
    }

    private fun newHolder(selection: SavedSelection<Long>?): SelectionHolder<Long> {
        val token = ++generation
        return SelectionHolder(selection) {
            if (token == generation) SavedSelections.write(saved, it)
        }
    }

    private companion object {
        const val SOURCE = "custom_tab_selection_source"
    }
}

/** The active tab's rows drive both its content and its toolbar. */
internal class CustomTabList(
    private val currentTracks: State<CustomTabTracks>,
    private val currentSelection: State<SelectionUi<Long>?>,
    private val holder: SelectionHolder<Long>,
    val retry: () -> Unit,
) {
    val tracks: CustomTabTracks get() = currentTracks.value
    val selection: SelectionUi<Long>? get() = currentSelection.value

    fun rowSelection(): SongSelection {
        val selected = selection?.selection
        return SongSelection(selected != null, { selected?.isSelected(it) == true }, holder::toggle)
    }

    fun selectAll() {
        if ((tracks as? CustomTabTracks.Loaded)?.tracks?.isNotEmpty() == true) holder.selectAll()
    }

    fun endSelection() = holder.end()

    fun selected(): SelectedSongs? {
        val selected = holder.selection ?: return null
        val shown = tracks as? CustomTabTracks.Loaded ?: return null
        val songs = shown.tracks.filter { selected.isSelected(it.occurrence) }.map { it.song }
        if (songs.isEmpty()) return null
        return SelectedSongs(songs, QueueTarget.Songs(songs.map { it.id }.distinct()))
    }
}

@Composable
internal fun rememberCustomTabList(
    record: CustomTabRecord,
    order: ListOrder,
    search: String,
    granted: Boolean,
    selectionModel: CustomTabSelectionViewModel,
): CustomTabList {
    val identity = remember(record.definition.id, record.resolvedSource, record.playlistCreatedAt) {
        record.selectionIdentity()
    }
    return key(identity) {
        val holder = selectionModel.forSource(identity)
        val selection = holder.state.collectAsStateWithLifecycle()
        val context = LocalContext.current.applicationContext
        var attempt by remember { mutableIntStateOf(0) }
        val current = if (granted) {
            val tracks = remember(context, order, search, attempt) {
                flow {
                    if (search.isNotBlank()) delay(250)
                    emitAll(watchCustomTab(context, record, order, search))
                }
            }
            key(tracks) { tracks.collectAsStateWithLifecycle(initialValue = CustomTabTracks.Loading).value }
        } else CustomTabTracks.Loading
        val latestTracks = rememberUpdatedState(current)
        LaunchedEffect(holder, current, search) {
            when (current) {
                CustomTabTracks.Missing, CustomTabTracks.Unbound -> holder.end()
                is CustomTabTracks.Loaded -> holder.onList(current.tracks.map { it.occurrence }, search.trim())
                CustomTabTracks.Loading, CustomTabTracks.Failed -> Unit
            }
        }
        CustomTabList(latestTracks, selection, holder) { attempt++ }
    }
}

/** Binds restored selection to the same source without copying potentially large rule documents into saved state. */
private fun CustomTabRecord.selectionIdentity(): String {
    val source = when (val resolved = resolvedSource) {
        null -> "unbound"
        is CustomTabSource.Playlist -> "playlist:${resolved.id}:$playlistCreatedAt"
        is CustomTabSource.Folder -> "folder:${resolved.key.key}"
        is CustomTabSource.Collection -> "collection:${resolved.kind.token}"
        is CustomTabSource.Rules -> Json.encodeToString(CustomTabTemplateSourceDocument.from(definition.source))
    }
    val digest = MessageDigest.getInstance("SHA-256")
    digest.update("${definition.id}/".encodeToByteArray())
    return Hex.text(digest.digest(source.encodeToByteArray()))
}

@Composable
internal fun CustomTabContent(
    record: CustomTabRecord,
    list: CustomTabList,
    order: ListOrder,
    search: String,
    access: AudioAccess,
    host: LibraryHost,
    modifier: Modifier,
    onRebind: () -> Unit,
) {
    if (!access.granted) {
        SongsContent(SongsState.NeedsPermission(access.deniedForGood), access.request, access.openSettings, { _, _ -> }, modifier)
        return
    }
    when (val state = list.tracks) {
        CustomTabTracks.Loading -> Loading(modifier.testTag("custom_tab_loading"))
        CustomTabTracks.Failed -> Column(modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.custom_tab_read_failed))
            Button(onClick = list.retry) { Text(stringResource(R.string.custom_tab_retry)) }
        }
        CustomTabTracks.Unbound, CustomTabTracks.Missing ->
            MissingSource(record.definition.source, state == CustomTabTracks.Unbound, modifier, onRebind)
        is CustomTabTracks.Loaded -> {
            if (state.tracks.isEmpty()) {
                Empty(
                    stringResource(if (search.isBlank()) R.string.custom_tab_empty else R.string.search_nothing_found),
                    modifier.testTag("custom_tab_empty"),
                )
            } else {
                val songs = remember(state) { state.tracks.map { it.song } }
                val query = SongQuery.SONGS.copy(
                    sort = SongSort.of(order.field) ?: SongSort.TITLE,
                    reversed = order.reversed,
                    search = search,
                )
                SongsContent(
                    state = SongsState.Loaded(songs, query),
                    onAllowAccess = access.request,
                    onOpenSettings = access.openSettings,
                    onSongClick = { row, _ -> host.playSnapshot(songs.map { it.id }, row) },
                    modifier = modifier,
                    currentSongId = host.currentSongId,
                    menu = host.menu,
                    listTag = "custom_tab_songs",
                    selection = list.rowSelection(),
                    songKey = { row, _ -> state.tracks[row].occurrence },
                )
            }
        }
    }
}

@Composable
private fun MissingSource(source: CustomTabTemplateSource, unbound: Boolean, modifier: Modifier, onChoose: () -> Unit) {
    val message = when (source) {
        is CustomTabTemplateSource.Playlist ->
            if (unbound) stringResource(R.string.custom_tab_unbound_playlist, source.hint)
            else stringResource(R.string.custom_tab_missing_playlist)
        is CustomTabTemplateSource.Folder ->
            if (unbound) stringResource(R.string.custom_tab_unbound_folder, source.hint)
            else stringResource(R.string.custom_tab_missing_folder)
        else -> return
    }
    Column(modifier.fillMaxWidth().padding(16.dp).testTag("custom_tab_missing"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(message)
        Button(onClick = onChoose, modifier = Modifier.testTag("custom_tab_rebind")) {
            Text(stringResource(R.string.custom_tab_choose))
        }
    }
}

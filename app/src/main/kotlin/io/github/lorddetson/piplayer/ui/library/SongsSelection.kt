package io.github.lorddetson.piplayer.ui.library

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import io.github.lorddetson.piplayer.identification.entry.BatchRequest
import io.github.lorddetson.piplayer.ui.selection.SelectionBack
import io.github.lorddetson.piplayer.ui.selection.SelectionBar
import io.github.lorddetson.piplayer.ui.selection.SelectionMenuItems
import io.github.lorddetson.piplayer.ui.selection.SelectionUi
import io.github.lorddetson.piplayer.ui.songs.FavoriteBatch
import io.github.lorddetson.piplayer.ui.songs.SelectedSongs
import io.github.lorddetson.piplayer.ui.songs.SelectionMenuState
import io.github.lorddetson.piplayer.ui.songs.SelectionPlace
import io.github.lorddetson.piplayer.ui.songs.SongsViewModel
import io.github.lorddetson.piplayer.ui.songs.TrackMenu
import io.github.lorddetson.piplayer.ui.songs.TrackMenuEntry
import io.github.lorddetson.piplayer.ui.songs.TrackMenuOffers

/**
 * The selection bar of a library song list (docs/library.md §20): it takes the top bar's place while [viewModel] selects,
 * back ends the selection first, and its menu acts on the selected songs in the list's order.
 */
@Composable
internal fun SongsSelectionBar(host: LibraryHost, viewModel: SongsViewModel, state: SelectionUi<Long>) {
    SongsSelectionBar(host, state, viewModel::selected, viewModel::selectAll, viewModel::endSelection)
}

@Composable
internal fun SongsSelectionBar(
    host: LibraryHost,
    state: SelectionUi<Long>,
    readSelected: () -> SelectedSongs?,
    onSelectAll: () -> Unit,
    onEnd: () -> Unit,
) {
    SelectionBack(selecting = true, onEnd = onEnd)
    SelectionBar(state, onClose = onEnd, onSelectAll = onSelectAll, onDeselectAll = onEnd) { close ->
        val songs = readSelected()?.songs.orEmpty()
        val ids = songs.map { it.id }.distinct()
        val favoriteActions = host.favoriteBatch
        var favorites by remember(ids, favoriteActions) { mutableStateOf<FavoriteBatch?>(null) }
        LaunchedEffect(ids, favoriteActions) {
            if (ids.isNotEmpty()) favorites = favoriteActions?.state?.invoke(ids)
        }
        val offers = TrackMenuOffers(
            addToPlaylist = host.playlists != null,
            favorites = host.favoriteBatch != null,
            covers = false,
            details = host.menu.details != null,
            identify = host.batch != null,
        )
        val entries = TrackMenu.selectionEntries(SelectionPlace.LIST, offers, SelectionMenuState(songs.size, ids.size, favorites))
        SelectionMenuItems(entries, close) { entry ->
            val current = readSelected()?.takeIf { it.songs.isNotEmpty() } ?: return@SelectionMenuItems
            val target = current.target
            when (entry) {
                TrackMenuEntry.Play -> host.playSelection(target)
                TrackMenuEntry.PlayNext -> host.addToQueue(target, true)
                TrackMenuEntry.AddToQueue -> host.addToQueue(target, false)
                // A cancelled chooser keeps the selection (§20.3).
                TrackMenuEntry.AddToPlaylist -> {
                    host.playlists?.addSelected?.invoke(target, onEnd)
                    return@SelectionMenuItems
                }
                is TrackMenuEntry.Favorite -> favoriteActions?.set?.invoke(current.songs.map { it.id }.distinct(), !entry.favorite)
                TrackMenuEntry.Identify -> host.batch?.identify(BatchRequest.Selection(current.songs.map { it.id }.distinct()))
                TrackMenuEntry.Details -> {
                    val song = current.songs.singleOrNull() ?: return@SelectionMenuItems
                    host.menu.details?.invoke(song)
                }
                else -> Unit
            }
            onEnd()
        }
    }
}

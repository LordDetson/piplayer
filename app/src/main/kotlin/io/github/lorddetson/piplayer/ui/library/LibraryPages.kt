package io.github.lorddetson.piplayer.ui.library

import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.runtime.remember
import androidx.lifecycle.createSavedStateHandle
import androidx.compose.runtime.key
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Box
import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.lorddetson.piplayer.R
import io.github.lorddetson.piplayer.library.db.FolderKey
import io.github.lorddetson.piplayer.library.lists.FolderLevels
import io.github.lorddetson.piplayer.library.lists.SongQuery
import io.github.lorddetson.piplayer.settings.ListName
import io.github.lorddetson.piplayer.ui.player.MiniPlayer
import io.github.lorddetson.piplayer.ui.player.QueueTarget
import io.github.lorddetson.piplayer.ui.songs.PermissionCard
import io.github.lorddetson.piplayer.ui.songs.SongsScreen
import io.github.lorddetson.piplayer.ui.songs.SongsState
import io.github.lorddetson.piplayer.ui.songs.SongsViewModel
import io.github.lorddetson.piplayer.ui.playlists.PlayAndShuffle
import androidx.compose.ui.text.font.FontStyle
import io.github.lorddetson.piplayer.ui.songs.rememberAudioAccess
import io.github.lorddetson.piplayer.covers.CoverRequest
import io.github.lorddetson.piplayer.ui.covers.LibraryCover
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import io.github.lorddetson.piplayer.ui.FavoriteChoices
import io.github.lorddetson.piplayer.ui.player.FavoriteButton
import io.github.lorddetson.piplayer.ui.player.FavoriteState
import kotlinx.coroutines.launch

/**
 * A page's frame: the top bar with back, search and sort, and the mini player (docs/library.md §6.1). [titleStyle] sets the
 * title in italics where a name needs it ("Unknown genre", §19.3).
 */
@Composable
internal fun PageScaffold(
    title: String,
    host: LibraryHost,
    onBack: () -> Unit,
    searching: Boolean,
    search: String,
    onSearch: (String) -> Unit,
    onSearching: (Boolean) -> Unit,
    sort: @Composable () -> Unit,
    menu: QueueMenu? = null,
    actions: @Composable () -> Unit = {},
    titleStyle: FontStyle? = null,
    /** The page's song list, whose selection takes the top bar's place while it selects (docs/library.md §20.2). */
    selection: SongsViewModel? = null,
    content: @Composable (Modifier) -> Unit,
) {
    Scaffold(
        contentColor = MaterialTheme.colorScheme.onBackground,
        topBar = {
            val selected = selection?.selection?.collectAsStateWithLifecycle()?.value
            if (selection != null && selected != null) {
                SongsSelectionBar(host, selection, selected)
            } else {
                LibraryTopBar(title, onBack, searching, search, onSearch, onSearching, sort, titleStyle) {
                    actions()
                    menu?.let { QueueMenuButton(stringResource(R.string.page_menu), it) }
                }
            }
        },
        bottomBar = { MiniPlayer(host.player, host.cover, onOpen = host.openNowPlaying, coverName = host.coverName, snackbar = host.snackbar) },
        snackbarHost = { SnackbarHost(host.snackbar) },
    ) { padding -> content(Modifier.padding(padding).fillMaxSize()) }
}

/** The page of the album [key]: its title, artist and year, then its songs by disc and track. */
@Composable
fun AlbumPage(key: String, host: LibraryHost, onBack: () -> Unit) {
    val app = LocalContext.current.applicationContext as Application
    val access = rememberAudioAccess()
    var searching by rememberSaveable { mutableStateOf(false) }
    var search by rememberSaveable { mutableStateOf("") }
    val header = viewModel(key = "album") { AlbumPageViewModel(app, key) }
    val songs = viewModel(key = "songs") { SongsViewModel(app, SongQuery.album(key), ListName.ALBUM_PAGE, createSavedStateHandle()) }
    LaunchedEffect(search) { songs.setSearch(search) }
    LifecycleStartEffect(header, access.granted) {
        header.onStart(access.granted)
        onStopOrDispose { header.onStop() }
    }
    val state = header.state.collectAsStateWithLifecycle().value
    val album = (state as? GroupsState.Loaded)?.value
    // The album's favorite toggle (docs/library.md §15.2), read from the user database itself.
    val favorites = remember(app) { FavoriteChoices(app) }
    val favorite by remember(key) { favorites.albumFlow(key) }.collectAsStateWithLifecycle(false)
    val failed = stringResource(R.string.favorite_failed)
    PageScaffold(
        title = album?.title.orEmpty(),
        host = host,
        onBack = onBack,
        searching = searching,
        search = search,
        onSearch = { search = it },
        onSearching = { open -> searching = open; if (!open) search = "" },
        sort = { SortButton(ListName.ALBUM_PAGE, songs.order.collectAsStateWithLifecycle().value, songs::setOrder) },
        menu = album?.let { albumMenu(host, key) },
        selection = songs,
        actions = {
            if (album != null) {
                FavoriteButton(
                    FavoriteState(favorite) {
                        FavoriteChoices.scope.launch {
                            if (favorites.setAlbum(key, !favorite) == FavoriteChoices.Result.FAILED) host.snackbar.showSnackbar(failed)
                        }
                    },
                    Modifier.testTag(LibraryTags.ALBUM_FAVORITE),
                )
            }
        },
    ) { modifier ->
        when {
            !access.granted -> PermissionCard(access.deniedForGood, access.request, access.openSettings, modifier)
            state is GroupsState.Loading -> Loading(modifier)
            album == null -> Empty(stringResource(R.string.album_not_found), modifier)
            else -> SongsScreen(
                access = access,
                viewModel = songs,
                onSongClick = { row, song, list -> host.play(row, song, list) },
                modifier = modifier,
                currentSongId = host.currentSongId,
                menu = host.menu,
                listTag = LibraryTags.LIST,
                emptyText = stringResource(R.string.search_nothing_found),
                discHeaders = true,
                headerItems = 1,
            ) {
                item(key = "album header") {
                    Row(
                        Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        LibraryCover(CoverRequest.Album(key), album.title, size = 120.dp, shape = RoundedCornerShape(12.dp), noteSize = 48.dp)
                        Column {
                            Text(album.title, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
                            val details = listOfNotNull(
                                creditText(album.credit),
                                album.year?.toString(),
                                pluralStringResource(R.plurals.songs_count, album.songs, album.songs),
                            )
                            Text(details.joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }
    }
}

/** The page of the artist [key]: their albums by year, then all their songs. */
@Composable
fun ArtistPage(key: String, host: LibraryHost, onBack: () -> Unit) {
    val app = LocalContext.current.applicationContext as Application
    val access = rememberAudioAccess()
    var searching by rememberSaveable { mutableStateOf(false) }
    var search by rememberSaveable { mutableStateOf("") }
    val header = viewModel(key = "artist") { ArtistPageViewModel(app, key) }
    val songs = viewModel(key = "songs") { SongsViewModel(app, SongQuery.artist(key), ListName.ARTIST_PAGE, createSavedStateHandle()) }
    LaunchedEffect(search) {
        songs.setSearch(search)
        header.setSearch(search)
    }
    LifecycleStartEffect(header, access.granted) {
        header.onStart(access.granted)
        onStopOrDispose { header.onStop() }
    }
    val state = header.state.collectAsStateWithLifecycle().value
    val page = (state as? GroupsState.Loaded)?.value
    // The albums follow the Albums tab's choice of list or grid (docs/library.md §11.3), with as many columns as its grid.
    val grid by header.albumsGrid.collectAsStateWithLifecycle()
    val columns = gridColumns(with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp().value.toInt() })
    val albumRows = page?.albums.orEmpty().let { if (grid) it.chunked(columns) else it.map(::listOf) }
    PageScaffold(
        title = page?.artist?.name.orEmpty(),
        host = host,
        onBack = onBack,
        searching = searching,
        search = search,
        onSearch = { search = it },
        onSearching = { open -> searching = open; if (!open) search = "" },
        sort = { SortButton(ListName.ARTIST_PAGE, songs.order.collectAsStateWithLifecycle().value, songs::setOrder) },
        menu = page?.let { queue(host, QueueTarget.Artist(key)) },
        selection = songs,
    ) { modifier ->
        when {
            !access.granted -> PermissionCard(access.deniedForGood, access.request, access.openSettings, modifier)
            state is GroupsState.Loading -> Loading(modifier)
            page == null -> Empty(stringResource(R.string.artist_not_found), modifier)
            else -> SongsScreen(
                access = access,
                viewModel = songs,
                onSongClick = { row, song, list -> host.play(row, song, list) },
                modifier = modifier,
                currentSongId = host.currentSongId,
                menu = host.menu,
                listTag = LibraryTags.LIST,
                emptyText = stringResource(R.string.search_nothing_found),
                headerItems = albumRows.size + if (page.albums.isEmpty()) 1 else 2,
            ) {
                if (page.albums.isNotEmpty()) {
                    item(key = "albums heading") { SectionHeading(stringResource(R.string.artist_albums)) }
                    for (row in albumRows) {
                        item(key = "album " + row.first().key) {
                            if (grid) {
                                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp).testTag(LibraryTags.GRID)) {
                                    // Keyed, so that a tile's cover stays with its album when the row changes.
                                    for (album in row) key(album.key) { Box(Modifier.weight(1f)) { AlbumTile(album, host) } }
                                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                                }
                            } else {
                                AlbumRow(row.single(), host)
                            }
                        }
                    }
                }
                item(key = "songs heading") { SectionHeading(stringResource(R.string.artist_songs)) }
            }
        }
    }
}

/**
 * The page of the genre [key] (docs/library.md §19.3): its name, the number of songs, "Play" and "Shuffle", then its songs,
 * each playing the page's list from itself.
 */
@Composable
fun GenrePage(key: String, host: LibraryHost, onBack: () -> Unit) {
    val app = LocalContext.current.applicationContext as Application
    val access = rememberAudioAccess()
    var searching by rememberSaveable { mutableStateOf(false) }
    var search by rememberSaveable { mutableStateOf("") }
    val header = viewModel(key = "genre") { GenrePageViewModel(app, key) }
    val songs = viewModel(key = "songs") { SongsViewModel(app, SongQuery.genre(key), ListName.GENRE_PAGE, createSavedStateHandle()) }
    LaunchedEffect(search) { songs.setSearch(search) }
    LifecycleStartEffect(header, access.granted) {
        header.onStart(access.granted)
        onStopOrDispose { header.onStop() }
    }
    val state = header.state.collectAsStateWithLifecycle().value
    val genre = (state as? GroupsState.Loaded)?.value
    val loaded = songs.state.collectAsStateWithLifecycle().value as? SongsState.Loaded
    PageScaffold(
        title = genre?.let { genreName(it) }.orEmpty(),
        host = host,
        onBack = onBack,
        searching = searching,
        search = search,
        onSearch = { search = it },
        onSearching = { open -> searching = open; if (!open) search = "" },
        sort = { SortButton(ListName.GENRE_PAGE, songs.order.collectAsStateWithLifecycle().value, songs::setOrder) },
        menu = genre?.let { queue(host, QueueTarget.Genre(key)) },
        selection = songs,
        titleStyle = if (genre?.unknown == true) FontStyle.Italic else null,
    ) { modifier ->
        when {
            !access.granted -> PermissionCard(access.deniedForGood, access.request, access.openSettings, modifier)
            state is GroupsState.Loading -> Loading(modifier)
            genre == null -> Empty(stringResource(R.string.genre_not_found), modifier)
            else -> SongsScreen(
                access = access,
                viewModel = songs,
                onSongClick = { row, song, list -> host.play(row, song, list) },
                modifier = modifier,
                currentSongId = host.currentSongId,
                menu = host.menu,
                listTag = LibraryTags.LIST,
                emptyText = stringResource(R.string.search_nothing_found),
                headerItems = 1,
            ) {
                item(key = "genre header") {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            genreName(genre),
                            style = MaterialTheme.typography.headlineSmall,
                            fontStyle = if (genre.unknown) FontStyle.Italic else null,
                            modifier = Modifier.semantics { heading() },
                        )
                        PlayAndShuffle(loaded, host, GenreTags.PLAY, GenreTags.SHUFFLE)
                    }
                }
            }
        }
    }
}

/** The page of a folder: "Play all, with subfolders", its subfolders, then its own songs. */
@Composable
fun FolderPage(volume: String, relativePath: String, host: LibraryHost, onBack: () -> Unit) {
    val app = LocalContext.current.applicationContext as Application
    val access = rememberAudioAccess()
    var searching by rememberSaveable { mutableStateOf(false) }
    var search by rememberSaveable { mutableStateOf("") }
    val folder = FolderKey(volume, relativePath)
    val page = viewModel(key = "folder") { FolderPageViewModel(app, folder) }
    // The folder's own songs, which the content holds (docs/library.md §20.1).
    var songs by remember { mutableStateOf<SongsViewModel?>(null) }
    LaunchedEffect(search) { page.setSearch(search) }
    val title = when {
        relativePath.isNotEmpty() -> relativePath.dropLast(1).substringAfterLast('/')
        volume == FolderLevels.PRIMARY -> stringResource(R.string.internal_storage)
        else -> volume
    }
    PageScaffold(
        title = title,
        host = host,
        onBack = onBack,
        searching = searching,
        search = search,
        onSearch = { search = it },
        onSearching = { open -> searching = open; if (!open) search = "" },
        sort = { SortButton(ListName.FOLDERS, page.order.collectAsStateWithLifecycle().value, page::setOrder) },
        menu = folderMenu(host, volume, relativePath),
        selection = songs,
    ) { modifier -> FolderContent(access, page, folder, host, modifier, search, onSongs = { songs = it }) }
}

@Composable
private fun SectionHeading(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp).semantics { heading() },
    )
}

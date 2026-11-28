package io.github.lorddetson.piplayer.ui.library

import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.SharingStarted
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.lorddetson.piplayer.library.Library
import io.github.lorddetson.piplayer.library.db.FolderKey
import io.github.lorddetson.piplayer.library.lists.AlbumGroup
import io.github.lorddetson.piplayer.library.lists.AlbumSort
import io.github.lorddetson.piplayer.library.lists.ArtistGroup
import io.github.lorddetson.piplayer.library.lists.ArtistSort
import io.github.lorddetson.piplayer.library.lists.FolderBranch
import io.github.lorddetson.piplayer.library.lists.FolderEntry
import io.github.lorddetson.piplayer.library.lists.FolderTree
import io.github.lorddetson.piplayer.library.lists.GenreGroup
import io.github.lorddetson.piplayer.library.lists.GenreSort
import io.github.lorddetson.piplayer.library.lists.LibraryLists
import io.github.lorddetson.piplayer.library.songs.SongList
import io.github.lorddetson.piplayer.settings.FoldersMode
import io.github.lorddetson.piplayer.settings.LibrarySettings
import io.github.lorddetson.piplayer.settings.ListName
import io.github.lorddetson.piplayer.settings.ListOrder
import io.github.lorddetson.piplayer.settings.ListSorts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What a list of albums, artists or folders, or a page's header, shows; [value] null means not found. */
sealed interface GroupsState<out T> {
    data object Loading : GroupsState<Nothing>

    data class Loaded<T>(val value: T) : GroupsState<T>
}

/**
 * Reads a list of groups of the library (docs/library.md §6.5): when the screen starts, after every sync that changed
 * the library, a change of the hidden files or a run of the decision mirror that changed decided values ([SongList.changes],
 * §3.5), when the order or the search changes, and once more at the first start after a pass of the tag pass that changed
 * rows; never during a pass for its batches, nor for the decision mirror's runs for those batches, which count as a change
 * of the pass, so that nothing is grouped again under the user's finger.
 */
@OptIn(FlowPreview::class)
abstract class GroupsViewModel<T>(application: Application, val list: ListName?) : AndroidViewModel(application) {

    private val mutableState = MutableStateFlow<GroupsState<T>>(GroupsState.Loading)
    val state: StateFlow<GroupsState<T>> = mutableState.asStateFlow()

    private val mutableOrder = MutableStateFlow(ListOrder(list?.defaultField.orEmpty()))
    val order: StateFlow<ListOrder> = mutableOrder.asStateFlow()

    /** Whether the list shows as a grid (docs/library.md §11.3); only lists that offer one. */
    private val mutableGrid = MutableStateFlow(false)
    val grid: StateFlow<Boolean> = mutableGrid.asStateFlow()
    private val search = MutableStateFlow("")
    private val again = MutableStateFlow(0)
    private var readAfterPasses = -1L
    private var watching: Job? = null

    /** What the last read was made of; a start that changes none of it reads nothing. */
    private var lastRead: List<Any?>? = null

    init {
        list?.let { name -> viewModelScope.launch { ListSorts(application).order(name).collect { mutableOrder.value = it } } }
        list?.takeIf { it.offersGrid }?.let { name ->
            viewModelScope.launch { ListSorts(application).grid(name).collect { mutableGrid.value = it } }
        }
    }

    fun setGrid(grid: Boolean) {
        val name = list?.takeIf { it.offersGrid } ?: return
        mutableGrid.value = grid
        viewModelScope.launch { ListSorts(getApplication()).setGrid(name, grid) }
    }

    protected abstract fun read(lists: LibraryLists, order: ListOrder, search: String): T

    /** More that the list is read again for when it changes. */
    protected open val inputs: kotlinx.coroutines.flow.Flow<Any?> = kotlinx.coroutines.flow.flowOf(Unit)

    fun setOrder(order: ListOrder) {
        mutableOrder.value = order
        val name = list ?: return
        viewModelScope.launch { ListSorts(getApplication()).set(name, order) }
    }

    fun setSearch(text: String) {
        search.value = text.trim()
    }

    /** The screen started with [granted] access; without it nothing is read. */
    fun onStart(granted: Boolean) {
        if (!granted) return onStop()
        if (readAfterPasses >= 0 && readAfterPasses != SongList.changingPasses && !SongList.passRunning()) again.value++
        if (watching?.isActive == true) return
        val app = getApplication<Application>()
        watching = viewModelScope.launch {
            val typed = search.debounce { if (it.isEmpty()) 0L else SEARCH_PAUSE_MS }
            combine(SongList.changes(app), mutableOrder, typed, again, inputs) { key, order, search, again, more ->
                listOf(key, order, search, again, more)
            }
                .collectLatest { inputs ->
                    if (inputs == lastRead) return@collectLatest
                    val order = inputs[1] as ListOrder
                    val search = inputs[2] as String
                    val passes = SongList.changingPasses
                    val value = withContext(Dispatchers.IO) {
                        val hidden = LibrarySettings(app).readHiddenFiles()
                        Library.read(app) { database -> read(LibraryLists(database, hidden), order, search) }
                    }
                    readAfterPasses = passes
                    lastRead = inputs
                    mutableState.value = GroupsState.Loaded(value)
                }
        }
    }

    fun onStop() {
        watching?.cancel()
        watching = null
    }

    private companion object {
        /** Long enough for the next letter of someone typing. */
        const val SEARCH_PAUSE_MS = 250L
    }
}

class AlbumsViewModel(application: Application) : GroupsViewModel<List<AlbumGroup>>(application, ListName.ALBUMS) {

    private val mutableFavoritesOnly = MutableStateFlow(false)

    /** Whether the tab shows only favorite albums (docs/library.md §15.2); kept while the app runs, not saved. */
    val favoritesOnly: StateFlow<Boolean> = mutableFavoritesOnly.asStateFlow()

    fun setFavoritesOnly(on: Boolean) {
        mutableFavoritesOnly.value = on
    }

    // The filter reads the mirror, so a run of the mirror reads it again while it is on.
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    override val inputs = mutableFavoritesOnly.flatMapLatest { on ->
        if (on) Library.mirrorVersion(application).map { on to it } else kotlinx.coroutines.flow.flowOf(on to 0L)
    }

    override fun read(lists: LibraryLists, order: ListOrder, search: String) =
        lists.albums(AlbumSort.valueOf(order.field.uppercase()), order.reversed, search, favoritesOnly = mutableFavoritesOnly.value)
}

class ArtistsViewModel(application: Application) : GroupsViewModel<List<ArtistGroup>>(application, ListName.ARTISTS) {
    override fun read(lists: LibraryLists, order: ListOrder, search: String) =
        lists.artists(if (order.field == "songs") ArtistSort.SONGS else ArtistSort.NAME, order.reversed, search)
}

/** The Genres tab (docs/library.md §19.2), read as the Artists tab is (§6.5). */
class GenresViewModel(application: Application) : GroupsViewModel<List<GenreGroup>>(application, ListName.GENRES) {
    override fun read(lists: LibraryLists, order: ListOrder, search: String) =
        lists.genres(if (order.field == "songs") GenreSort.SONGS else GenreSort.NAME, order.reversed, search)
}

/** The header of a genre page: the genre, or null once no visible song has it (docs/library.md §19.3). */
class GenrePageViewModel(application: Application, private val key: String) : GroupsViewModel<GenreGroup?>(application, null) {
    override fun read(lists: LibraryLists, order: ListOrder, search: String) = lists.genre(key)
}

/** The header of an album page: the album, or null once it is gone. */
class AlbumPageViewModel(application: Application, private val key: String) : GroupsViewModel<AlbumGroup?>(application, null) {
    override fun read(lists: LibraryLists, order: ListOrder, search: String) = lists.album(key)
}

/** The artist of an artist page with their albums, or null once they are gone. */
data class ArtistPage(val artist: ArtistGroup, val albums: List<AlbumGroup>)

class ArtistPageViewModel(application: Application, private val key: String) : GroupsViewModel<ArtistPage?>(application, null) {

    /** Whether the page shows its albums as a grid, as the Albums tab does (docs/library.md §11.3); kept with the page. */
    val albumsGrid: StateFlow<Boolean> = ListSorts(application).grid(ListName.ALBUMS)
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    override fun read(lists: LibraryLists, order: ListOrder, search: String): ArtistPage? {
        val artist = lists.artist(key) ?: return null
        val albums = lists.artistAlbums(key)
        if (search.isEmpty()) return ArtistPage(artist, albums)
        val found = lists.albums(search = search).mapTo(HashSet()) { it.key }
        return ArtistPage(artist, albums.filter { it.key in found })
    }
}

/**
 * A level of folders: the subfolders of [folder] (or the volumes at the top, when there are more than one), or with a
 * search every matching folder below it. [folder] is null at a top of volumes and for a folder that is gone ([exists]).
 */
internal data class FolderPage(
    val folder: FolderKey?,
    val exists: Boolean,
    val entries: List<FolderEntry>,
    val searching: Boolean,
    val branches: List<FolderBranch>? = null,
    val mode: FoldersMode = FoldersMode.LEVELS,
)

/** The sorted graph is needed only when the Folders tab presents this snapshot as a tree. */
internal class FolderSnapshot(val level: FolderPage, private val graph: Lazy<FolderTree>? = null) {
    fun present(mode: FoldersMode, expanded: Set<FolderKey>): FolderPage {
        if (mode == FoldersMode.LEVELS) return level
        val branches = graph?.value?.visible(expanded)
        return level.copy(
            entries = branches?.map(FolderBranch::entry) ?: level.entries,
            branches = branches,
            mode = mode,
        )
    }
}

/** The Folders tab when [folder] is null, otherwise a folder page (docs/library.md §6.1). */
internal class FolderPageViewModel(application: Application, private val folder: FolderKey?) :
    GroupsViewModel<FolderSnapshot>(application, ListName.FOLDERS) {

    private val sorts = ListSorts(application)
    val foldersMode = sorts.foldersMode.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), FoldersMode.LEVELS)
    private val expandedFolders = MutableStateFlow(emptySet<FolderKey>())

    /** The tab's visible rows, reprojected from cached adjacency without reading the library when a branch is toggled. */
    val displayed: StateFlow<GroupsState<FolderPage>> = (if (folder == null) {
        combine(state, foldersMode, expandedFolders) { source, mode, expanded ->
            when (source) {
                GroupsState.Loading -> GroupsState.Loading
                is GroupsState.Loaded -> GroupsState.Loaded(source.value.present(mode, expanded))
            }
        }.distinctUntilChanged().flowOn(Dispatchers.Default)
    } else {
        state.map { source ->
            when (source) {
                GroupsState.Loading -> GroupsState.Loading
                is GroupsState.Loaded -> GroupsState.Loaded(source.value.level)
            }
        }
    }).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), GroupsState.Loading)

    fun setFoldersMode(mode: FoldersMode) {
        viewModelScope.launch { sorts.setFoldersMode(mode) }
    }

    fun toggleBranch(key: FolderKey) {
        expandedFolders.update { expanded -> if (key in expanded) expanded - key else expanded + key }
    }

    override fun read(lists: LibraryLists, order: ListOrder, search: String): FolderSnapshot {
        val levels = lists.folders()
        val top = if (folder == null) levels.top() else null
        val at = folder ?: top?.folder?.let { (volume, path) -> FolderKey(volume, path) }
        if (search.isNotEmpty()) {
            val found = levels.search(search).filter { entry ->
                at == null || (entry.volume == at.volume && entry.relativePath.startsWith(at.relativePath))
            }
            return FolderSnapshot(FolderPage(
                at, exists = at == null || levels.contains(at.volume, at.relativePath), found, searching = true,
            ))
        }
        if (top != null) {
            val entries = if (order.reversed) top.entries.asReversed() else top.entries
            return FolderSnapshot(FolderPage(at, exists = true, entries, searching = false), graph = lazy {
                levels.tree(order.reversed, top)
            })
        }
        checkNotNull(at)
        return FolderSnapshot(FolderPage(
            at, levels.contains(at.volume, at.relativePath), levels.children(at.volume, at.relativePath, order.reversed),
            searching = false,
        ))
    }
}

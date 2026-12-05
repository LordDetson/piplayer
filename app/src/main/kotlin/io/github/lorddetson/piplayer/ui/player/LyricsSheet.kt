package io.github.lorddetson.piplayer.ui.player

import androidx.annotation.OptIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import io.github.lorddetson.piplayer.R
import io.github.lorddetson.piplayer.playback.lyrics.EmbeddedLyricsSource
import io.github.lorddetson.piplayer.playback.lyrics.LyricsContent
import io.github.lorddetson.piplayer.playback.lyrics.LyricsTrack
import io.github.lorddetson.piplayer.playback.lyrics.LyricsOrigin
import io.github.lorddetson.piplayer.playback.lyrics.SidecarLyricsSource
import io.github.lorddetson.piplayer.playback.lyrics.lyricsTrackOf
import io.github.lorddetson.piplayer.playback.lyrics.parseLyrics
import io.github.lorddetson.piplayer.playback.lyrics.selectLyrics
import io.github.lorddetson.piplayer.ui.settings.LyricsFolderGrantButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withContext

private const val DELAY_STEP_MS = 100L
private const val MAX_DELAY_MS = 10_000L

private data class Read<out T>(val value: T?)

@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LyricsSheet(player: Player, onDismiss: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val item = rememberCurrentItemState(player).mediaItem
    val embedded = remember(context) { EmbeddedLyricsSource(context) }
    val sidecar = remember(context) { SidecarLyricsSource(context) }
    var transition by remember(player) { mutableIntStateOf(0) }
    var foldersRevision by remember { mutableIntStateOf(0) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) foldersRevision++
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(sidecar) { sidecar.changes.collect { foldersRevision++ } }
    LaunchedEffect(player) {
        withContext(Dispatchers.Main.immediate) {
            val listener = object : Player.Listener {
                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    transition++
                }
            }
            player.addListener(listener)
            try {
                awaitCancellation()
            } finally {
                player.removeListener(listener)
            }
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.testTag("lyrics-sheet").fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.lyrics_title), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            LyricsFolderGrantButton(onChanged = {}, modifier = Modifier.testTag("lyrics-folder-access"))

            val shownTransition = transition
            val mediaId = item?.mediaId.orEmpty()
            val uri = item?.localConfiguration?.uri
            key(player, shownTransition, mediaId, uri) {
                val track by produceState<Read<LyricsTrack>?>(null) {
                    value = Read(withContext(Dispatchers.IO) { lyricsTrackOf(context, mediaId, uri) })
                }
                val resolved = track
                if (resolved == null) {
                    LyricsUnavailable(loading = true)
                } else if (resolved.value == null) {
                    LyricsUnavailable(loading = false)
                } else {
                    LyricsForTrack(player, resolved.value, embedded, sidecar, foldersRevision) {
                        transition == shownTransition && player.currentMediaItem?.mediaId == mediaId
                    }
                }
            }
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun LyricsForTrack(
    player: Player,
    track: LyricsTrack,
    embedded: EmbeddedLyricsSource,
    sidecar: SidecarLyricsSource,
    foldersRevision: Int,
    isCurrent: () -> Boolean,
) {
    var delayMs by remember { mutableLongStateOf(0L) }
    val fromTags by produceState<Read<LyricsContent>?>(null) {
        value = Read(withContext(Dispatchers.IO) {
            embedded.read(track.uri, track.displayName, track.fileId)
        })
    }
    val fromFolder = key(foldersRevision) {
        val read by produceState<Read<LyricsContent>?>(null) {
            val volume = track.volumeName
            val path = track.relativePath
            val name = track.displayName
            value = Read(if (volume == null || path == null || name == null) null else withContext(Dispatchers.IO) {
                sidecar.read(volume, path, name)?.let(::parseLyrics)
            })
        }
        read
    }
    val current = selectLyrics(fromTags?.value, fromFolder?.value)
    if (current == null) {
        LyricsUnavailable(loading = fromTags == null || fromFolder == null)
        return
    }
    Text(
        stringResource(if (current.origin == LyricsOrigin.EMBEDDED) R.string.lyrics_from_tags else R.string.lyrics_from_lrc),
        style = MaterialTheme.typography.labelMedium,
    )
    when (val lyrics = current.content) {
        is LyricsContent.Plain -> LazyColumn(Modifier.heightIn(max = 440.dp)) {
            item { Text(lyrics.text, style = MaterialTheme.typography.bodyLarge) }
        }
        is LyricsContent.Timed -> {
            LyricsTimingControls(delayMs) { delayMs = it.coerceIn(-MAX_DELAY_MS, MAX_DELAY_MS) }
            TimedLyrics(player, lyrics, delayMs, isCurrent)
        }
    }
}

@Composable
private fun LyricsUnavailable(loading: Boolean) {
    Text(
        stringResource(if (loading) R.string.lyrics_loading else R.string.lyrics_empty),
        Modifier.testTag(if (loading) "lyrics-loading" else "lyrics-empty"),
    )
}

@Composable
private fun LyricsTimingControls(delayMs: Long, onChange: (Long) -> Unit) {
    Text(stringResource(R.string.lyrics_delay_ms, delayMs))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = { onChange(delayMs - DELAY_STEP_MS) }, enabled = delayMs > -MAX_DELAY_MS) {
            Text(stringResource(R.string.lyrics_earlier))
        }
        TextButton(
            onClick = { onChange(delayMs + DELAY_STEP_MS) },
            enabled = delayMs < MAX_DELAY_MS,
            modifier = Modifier.testTag("lyrics-offset-later"),
        ) { Text(stringResource(R.string.lyrics_later)) }
        TextButton(onClick = { onChange(0L) }, enabled = delayMs != 0L) {
            Text(stringResource(R.string.lyrics_reset_offset))
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun TimedLyrics(player: Player, lyrics: LyricsContent.Timed, delayMs: Long, isCurrent: () -> Boolean) {
    // Keep the exact position so a paused seek highlights a cue between progress ticks.
    val progress = rememberProgressInterval(player, tickIntervalMs = 0)
    val active by remember(progress, lyrics, delayMs) {
        derivedStateOf(structuralEqualityPolicy()) { lyrics.activeLine(progress.currentPositionMs, delayMs) }
    }
    val list = rememberLazyListState()
    LaunchedEffect(active, lyrics) {
        if (active >= 0 && list.layoutInfo.visibleItemsInfo.none { it.index == active }) list.scrollToItem(active)
    }
    LazyColumn(Modifier.heightIn(max = 440.dp), state = list) {
        itemsIndexed(lyrics.lines) { index, line ->
            val selected = index == active
            val scheme = MaterialTheme.colorScheme
            val canSeek = player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM) && player.isCurrentMediaItemSeekable
            Surface(color = if (selected) scheme.secondaryContainer else scheme.surface) {
                Box(
                    Modifier.fillMaxWidth().selectable(selected = selected, enabled = canSeek && line.text.isNotBlank(), role = Role.Button) {
                        if (isCurrent() && player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM) &&
                            player.isCurrentMediaItemSeekable && player.duration >= 0L
                        ) player.seekTo(line.seekPosition(delayMs, player.duration))
                    }.padding(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    Text(line.text, color = if (selected) scheme.onSecondaryContainer else scheme.onSurface,
                        style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
}

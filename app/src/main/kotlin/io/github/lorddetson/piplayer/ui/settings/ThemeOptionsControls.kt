package io.github.lorddetson.piplayer.ui.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.lorddetson.piplayer.R
import io.github.lorddetson.piplayer.settings.ArtworkShapePreset
import io.github.lorddetson.piplayer.settings.LibraryRowOptions
import io.github.lorddetson.piplayer.settings.LibraryRowRole
import io.github.lorddetson.piplayer.settings.SurfaceShapePreset
import io.github.lorddetson.piplayer.ui.library.LibraryListRow
import io.github.lorddetson.piplayer.ui.library.LibraryRowDetail
import io.github.lorddetson.piplayer.ui.theme.PiPlayerTheme
import io.github.lorddetson.piplayer.ui.theme.artworkShape

@Composable
internal fun ThemeOptionsControls(draft: ThemeEditorDraft, viewModel: SettingsViewModel) {
    Text(stringResource(R.string.theme_editor_shapes), style = MaterialTheme.typography.titleMedium)
    ShapeChoices(
        R.string.theme_editor_surface_shape, "theme_editor_surface_shape", draft.shapes.surface,
        SurfaceShapePreset.entries, SurfaceShapePreset::id, !draft.saving, viewModel::selectSurfaceShape,
    )
    ShapeChoices(
        R.string.theme_editor_artwork_shape, "theme_editor_artwork_shape", draft.shapes.artwork,
        ArtworkShapePreset.entries, ArtworkShapePreset::id, !draft.saving, viewModel::selectArtworkShape,
    )
    Text(stringResource(R.string.theme_editor_library_rows), style = MaterialTheme.typography.titleMedium)
    PiPlayerTheme(draft.source.theme, draft.palette, draft.font, draft.shapes, draft.libraryRows) {
        ThemeLibraryRowsPreview()
    }
    Column {
        for (role in LibraryRowRole.entries) {
            val visible = role !in draft.libraryRows.hidden
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("theme_editor_library_row_${role.id}")
                    .toggleable(visible, enabled = !draft.saving, role = Role.Switch) {
                        viewModel.setLibraryRowRoleVisible(role, it)
                    },
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(role.label()))
                Switch(checked = visible, onCheckedChange = null, enabled = !draft.saving)
            }
        }
    }
}

@Composable
private fun <T> ShapeChoices(
    @StringRes label: Int,
    tag: String,
    selected: T,
    choices: List<T>,
    id: (T) -> String,
    enabled: Boolean,
    select: (T) -> Unit,
) {
    Column(Modifier.testTag(tag)) {
        Text(stringResource(label), style = MaterialTheme.typography.bodyMedium)
        FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (choice in choices) {
                FilterChip(
                    selected = choice == selected,
                    onClick = { select(choice) },
                    label = { Text(stringResource(shapePresetLabel(id(choice)))) },
                    enabled = enabled,
                    modifier = Modifier.testTag("${tag}_${id(choice)}"),
                )
            }
        }
    }
}

@Composable
internal fun ThemeLibraryRowsPreview() {
    val trackCount = LibraryRowDetail(LibraryRowRole.TRACK_COUNT, pluralStringResource(R.plurals.songs_count, 8, 8))
    val artist = LibraryRowDetail(LibraryRowRole.ARTIST, stringResource(R.string.theme_editor_sample_artist))
    Column {
        LibraryListRow(
            title = stringResource(R.string.theme_editor_sample_song),
            details = listOf(artist, LibraryRowDetail(LibraryRowRole.DURATION, "3:24")),
            artwork = { SampleArtwork(R.drawable.ic_player_cover, RoundedCornerShape(6.dp)) },
        )
        LibraryListRow(
            title = stringResource(R.string.theme_editor_sample_album),
            details = listOf(artist, LibraryRowDetail(LibraryRowRole.YEAR, "2024"), trackCount),
            artwork = { SampleArtwork(R.drawable.ic_album, RoundedCornerShape(6.dp)) },
        )
        LibraryListRow(
            title = stringResource(R.string.theme_editor_sample_artist),
            details = listOf(LibraryRowDetail(LibraryRowRole.ALBUM_COUNT, pluralStringResource(R.plurals.albums_count, 2, 2)), trackCount),
            artwork = { SampleArtwork(R.drawable.ic_artist, CircleShape) },
        )
    }
}

@Composable
private fun SampleArtwork(icon: Int, stock: Shape) {
    Surface(
        shape = artworkShape(stock),
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        modifier = Modifier.size(48.dp),
    ) {
        Box(contentAlignment = Alignment.Center) { Icon(painterResource(icon), contentDescription = null) }
    }
}

@StringRes
internal fun shapePresetLabel(id: String): Int = when (id) {
    "square" -> R.string.theme_shape_square
    "rounded" -> R.string.theme_shape_rounded
    "circle" -> R.string.theme_shape_circle
    else -> R.string.theme_shape_stock
}

@StringRes
private fun LibraryRowRole.label(): Int = when (this) {
    LibraryRowRole.ARTWORK -> R.string.theme_row_artwork
    LibraryRowRole.ARTIST -> R.string.details_field_artist
    LibraryRowRole.DURATION -> R.string.theme_row_duration
    LibraryRowRole.YEAR -> R.string.theme_row_year
    LibraryRowRole.ALBUM_COUNT -> R.string.theme_row_album_count
    LibraryRowRole.TRACK_COUNT -> R.string.theme_row_track_count
}

@Composable
internal fun hiddenLibraryRowLabels(options: LibraryRowOptions): String {
    if (options.hidden.isEmpty()) return stringResource(R.string.theme_rows_all_visible)
    val labels = LibraryRowRole.entries.filter { it in options.hidden }.map { stringResource(it.label()) }
    return stringResource(R.string.theme_rows_hidden, labels.joinToString(" · "))
}

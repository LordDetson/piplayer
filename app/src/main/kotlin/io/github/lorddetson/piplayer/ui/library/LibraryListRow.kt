package io.github.lorddetson.piplayer.ui.library

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.lorddetson.piplayer.settings.LibraryRowRole
import io.github.lorddetson.piplayer.ui.theme.LocalLibraryRowOptions

private const val ARTWORK = "library_row_artwork"
private const val TITLE = "library_row_title"
private const val DETAILS = "library_row_details"
private const val ACTIONS = "library_row_actions"

/** A detail with no role is required by its list. */
internal data class LibraryRowDetail(val role: LibraryRowRole?, val text: String?)

/** The stock library row. Selection and reordering controls occupy a separate slot from artwork. */
@Composable
internal fun LibraryListRow(
    title: String,
    modifier: Modifier = Modifier,
    details: List<LibraryRowDetail> = emptyList(),
    note: String? = null,
    artwork: (@Composable () -> Unit)? = null,
    leadingControl: (@Composable () -> Unit)? = null,
    actions: (@Composable () -> Unit)? = null,
    titleColor: Color = Color.Unspecified,
    titleFontWeight: FontWeight? = null,
    titleFontStyle: FontStyle? = null,
    elevation: Dp = 0.dp,
    wrapDetails: Boolean = false,
) {
    val hidden = LocalLibraryRowOptions.current.hidden
    val metadata = details.mapNotNull { it.text?.takeIf { text -> text.isNotBlank() && it.role !in hidden } }.joinToString(" · ")
    val taggedArtwork: (@Composable () -> Unit)? = artwork?.takeUnless { LibraryRowRole.ARTWORK in hidden }?.let { content ->
        { Box(Modifier.testTag(ARTWORK)) { content() } }
    }
    val supportingContent: (@Composable () -> Unit)? = when {
        note != null -> {
            {
                Column(Modifier.testTag(DETAILS)) {
                    if (metadata.isNotEmpty()) Text(metadata, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
                }
            }
        }
        metadata.isNotEmpty() -> {
            {
                Text(
                    metadata,
                    modifier = Modifier.testTag(DETAILS),
                    maxLines = if (wrapDetails) Int.MAX_VALUE else 1,
                    overflow = if (wrapDetails) TextOverflow.Clip else TextOverflow.Ellipsis,
                )
            }
        }
        else -> null
    }
    ListItem(
        headlineContent = {
            Text(
                title,
                modifier = Modifier.testTag(TITLE),
                color = titleColor,
                fontWeight = titleFontWeight,
                fontStyle = titleFontStyle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        modifier = modifier,
        supportingContent = supportingContent,
        leadingContent = if (taggedArtwork != null && leadingControl != null) {
            {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    leadingControl()
                    taggedArtwork()
                }
            }
        } else {
            leadingControl ?: taggedArtwork
        },
        trailingContent = actions?.let { content -> { Box(Modifier.testTag(ACTIONS)) { content() } } },
        tonalElevation = elevation,
        shadowElevation = elevation,
    )
}

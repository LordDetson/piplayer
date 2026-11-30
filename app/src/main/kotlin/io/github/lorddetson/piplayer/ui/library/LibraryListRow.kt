package io.github.lorddetson.piplayer.ui.library

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.ListItem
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

private const val ARTWORK = "library_row_artwork"
private const val TITLE = "library_row_title"
private const val DETAILS = "library_row_details"
private const val ACTIONS = "library_row_actions"

/** The stock library row. Selection and reordering controls occupy a separate slot from artwork. */
@Composable
internal fun LibraryListRow(
    title: String,
    modifier: Modifier = Modifier,
    details: (@Composable (Modifier) -> Unit)? = null,
    artwork: (@Composable () -> Unit)? = null,
    leadingControl: (@Composable () -> Unit)? = null,
    actions: (@Composable () -> Unit)? = null,
    titleColor: Color = Color.Unspecified,
    titleFontWeight: FontWeight? = null,
    titleFontStyle: FontStyle? = null,
    elevation: Dp = 0.dp,
) {
    val taggedArtwork: (@Composable () -> Unit)? = artwork?.let { content ->
        { Box(Modifier.testTag(ARTWORK)) { content() } }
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
        supportingContent = details?.let { content -> { content(Modifier.testTag(DETAILS)) } },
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

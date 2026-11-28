package io.github.lorddetson.piplayer.ui.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.lorddetson.piplayer.R
import io.github.lorddetson.piplayer.library.lists.FolderBranch

/** The toggle and the ordinary folder row are siblings, with separate tap and accessibility targets. */
@Composable
internal fun FolderBranchRow(branch: FolderBranch, name: String, onToggle: () -> Unit, content: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = (branch.depth.coerceAtMost(6) * 12).dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (branch.hasChildren) {
            val state = stringResource(if (branch.expanded) R.string.folder_branch_expanded else R.string.folder_branch_collapsed)
            val action = stringResource(if (branch.expanded) R.string.folder_branch_collapse else R.string.folder_branch_expand)
            Box(
                Modifier.size(48.dp).clip(CircleShape)
                    .clickable(role = Role.Button, onClickLabel = action, onClick = onToggle)
                    .semantics {
                        contentDescription = name
                        stateDescription = state
                    },
                contentAlignment = Alignment.Center,
            ) {
                val angle = if (branch.expanded) 0f else if (LocalLayoutDirection.current == LayoutDirection.Ltr) -90f else 90f
                Icon(painterResource(R.drawable.ic_player_collapse), contentDescription = null, modifier = Modifier.rotate(angle))
            }
        } else {
            Box(Modifier.size(48.dp))
        }
        Box(Modifier.weight(1f)) { content() }
    }
}

package io.github.lorddetson.piplayer.ui.library

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.github.lorddetson.piplayer.ui.PiPlayerApp
import io.github.lorddetson.piplayer.ui.theme.PiPlayerTheme
import org.assertj.core.api.Assertions.assertThat

/** Finds the actual slots inside the clickable row reached through a library tab or page. */
internal fun SemanticsNodeInteractionsProvider.assertLibraryListRowSlots(
    listTag: String,
    title: String,
    menuDescription: String,
    hasArtwork: Boolean = true,
) {
    val titleSlot = hasTestTag("library_row_title") and hasText(title)
    val insideList = hasAnyAncestor(hasTestTag(listTag))
    onNode(titleSlot and insideList, useUnmergedTree = true).assertIsDisplayed()

    val row = hasClickAction() and hasAnyDescendant(titleSlot) and insideList
    val insideRow = hasAnyAncestor(row)
    onNode(hasTestTag("library_row_details") and insideRow, useUnmergedTree = true).assertIsDisplayed()

    val artwork = onNode(hasTestTag("library_row_artwork") and insideRow, useUnmergedTree = true)
    if (hasArtwork) artwork.assertIsDisplayed() else artwork.assertDoesNotExist()

    val actions = hasTestTag("library_row_actions")
    val description = hasContentDescription(menuDescription)
    val menuButton = hasClickAction() and (description or hasAnyDescendant(description))
    onNode(menuButton and hasAnyAncestor(actions) and insideRow, useUnmergedTree = true).assertIsDisplayed()
}

internal fun ComponentActivity.showLibraryWithLargeText() {
    setContent {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2.5f)) {
            Box(Modifier.width(205.dp).fillMaxHeight()) { PiPlayerTheme { PiPlayerApp() } }
        }
    }
}

internal fun SemanticsNodeInteractionsProvider.assertLibraryDetailsWrap(title: String) {
    val titleSlot = hasTestTag("library_row_title") and hasText(title)
    val row = hasClickAction() and hasAnyDescendant(titleSlot)
    val details = hasTestTag("library_row_details") and hasAnyAncestor(row)
    val layouts = mutableListOf<TextLayoutResult>()
    onNode(details, useUnmergedTree = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
    assertThat(layouts.single().lineCount).isGreaterThan(1)
}

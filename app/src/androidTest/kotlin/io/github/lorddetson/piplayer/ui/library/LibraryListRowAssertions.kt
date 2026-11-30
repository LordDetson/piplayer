package io.github.lorddetson.piplayer.ui.library

import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText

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

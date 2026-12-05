package io.github.lorddetson.piplayer.ui.library

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lorddetson.piplayer.R
import io.github.lorddetson.piplayer.TestFiles
import io.github.lorddetson.piplayer.covers.CoverFolder
import io.github.lorddetson.piplayer.ui.covers.FolderCoverDestinationDialog
import org.assertj.core.api.Assertions.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class FolderCoverDestinationTest {
    @get:Rule val compose = createComposeRule()

    private val first = CoverFolder("external_primary", "Music/Record/CD 1/", setOf("a.mp3"))
    private val second = CoverFolder("0000-0000", "Music/Record/CD 2/", setOf("b.mp3"))
    private var saved: CoverFolder? = null
    private var dismissed = false

    private fun text(id: Int) = TestFiles.targetContext.getString(id)

    private fun show(folders: List<CoverFolder>) = compose.setContent {
        MaterialTheme {
            FolderCoverDestinationDialog(folders, onDismiss = { dismissed = true }, onSave = { saved = it })
        }
    }

    @Test
    fun aSplitAlbumRequiresOneSelectedDestinationAndShowsItsRealVolumeAndPath() {
        show(listOf(first, second))
        val save = compose.onNodeWithText(text(R.string.folder_cover_confirm))

        save.assertIsNotEnabled()
        compose.onNodeWithText("0000-0000\n/Music/Record/CD 2/cover.jpg").performClick()
        save.assertIsEnabled().performClick()

        compose.runOnIdle { assertThat(saved).isEqualTo(second) }
    }

    @Test
    fun oneFolderShowsItsPathAndCancelNeverExports() {
        show(listOf(first))

        compose.onNodeWithText("${text(R.string.internal_storage)}\n/Music/Record/CD 1/cover.jpg").assertExists()
        compose.onNodeWithText(text(R.string.folder_cover_confirm)).assertIsEnabled()
        compose.onNodeWithText(text(R.string.dialog_cancel)).performClick()

        compose.runOnIdle {
            assertThat(dismissed).isTrue()
            assertThat(saved).isNull()
        }
    }
}

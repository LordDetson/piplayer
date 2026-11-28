package io.github.lorddetson.piplayer.ui.library

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lorddetson.piplayer.MainActivity
import io.github.lorddetson.piplayer.R
import io.github.lorddetson.piplayer.TestFiles
import io.github.lorddetson.piplayer.library.FakeMediaIndex
import io.github.lorddetson.piplayer.library.FakeMediaIndex.Companion.row
import io.github.lorddetson.piplayer.library.Library
import io.github.lorddetson.piplayer.library.LibraryRule
import io.github.lorddetson.piplayer.library.sort.Collation
import io.github.lorddetson.piplayer.library.sort.SortKey
import io.github.lorddetson.piplayer.library.sort.SortKeys
import io.github.lorddetson.piplayer.settings.configuration.ConfigurationPreviewResult
import io.github.lorddetson.piplayer.settings.configuration.ConfigurationStore
import io.github.lorddetson.piplayer.settings.configuration.ConfigurationWriteResult
import io.github.lorddetson.piplayer.ui.GrantAudioPermission
import io.github.lorddetson.piplayer.ui.player.withStockPlayerTheme
import io.github.lorddetson.piplayer.ui.selection.SelectionTags
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class FolderTreeScreenTest {
    private val index = FakeMediaIndex().apply {
        volume().rows = listOf(row(1, "Primary track", path = "Shared/Primary branch/"))
        volume("test_card").rows = listOf(
            row(2, "Card track", volume = "test_card", path = "Shared/Card branch/"),
        )
    }
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules = RuleChain.outerRule(GrantAudioPermission).around(LibraryRule { index }).around(compose)

    @Test
    fun treeKeepsSameNamedBranchesIndependentAndRestoresExpansionAfterSearchAndRecreation() =
        withStockPlayerTheme(TestFiles.targetContext, "library_") {
            val storage = text(R.string.internal_storage)
            val folders = hasText(text(R.string.tab_folders)) and hasAnyAncestor(hasTestTag(LibraryTags.TABS))
            waitFor(folders)
            compose.onNode(folders).performScrollTo().performClick()
            waitFor(hasText(storage))
            tap(description(R.string.library_sort))
            tap(hasTestTag("folders_mode_tree"))

            tap(branch(storage))
            tap(branch("test_card"))
            val shared = branch("Shared")
            compose.waitUntilExactlyOneExists(branch(storage, expanded = true), timeoutMillis = 10_000)
            compose.onAllNodes(shared)[0].performClick()
            waitFor(hasText("Primary branch"))
            compose.onNode(hasText("Card branch")).assertDoesNotExist()
            compose.onNode(shared).assertExists()

            tap(description(R.string.library_search))
            compose.onNode(hasSetTextAction()).performTextInput("Card branch")
            waitFor(hasText("Card branch") and hasAnyAncestor(hasTestTag(LibraryTags.LIST)))
            compose.onNode(branch(storage, expanded = true)).assertDoesNotExist()
            tap(description(R.string.library_search_close))
            waitFor(hasText("Primary branch"))
            compose.onNode(hasText("Card branch")).assertDoesNotExist()

            compose.activityRule.scenario.recreate()
            waitFor(hasText("Primary branch"))
            compose.onNode(shared).assertExists()
            val menu = hasContentDescription(compose.activity.getString(R.string.song_menu, "Primary branch"))
            compose.onNode(menu).assertExists()
            compose.onNode(hasText("Primary branch")).performTouchInput { longClick() }
            val selected = hasTestTag(SelectionTags.TITLE) and
                hasText(compose.activity.resources.getQuantityString(R.plurals.selection_count, 1, 1))
            waitFor(selected)
            tap(branch("Shared", expanded = true))
            compose.waitUntilDoesNotExist(selected, timeoutMillis = 10_000)
            compose.onAllNodes(shared)[0].performClick()
            tap(hasText("Primary branch"))
            waitFor(hasText("Primary track"))
        }

    @Test
    fun levelsLeavesNestedNamesUnsortedUntilAnImportedTreeModeNeedsThem() =
        withStockPlayerTheme(TestFiles.targetContext, "library_") {
            val context = TestFiles.targetContext
            runBlocking { Library.sync(context).awaitIdle() }
            val appLocales = context.resources.configuration.locales.let { locales ->
                List(locales.size()) { locales[it] }
            }
            val probeLocale = Locale.Builder().setLocale(appLocales.first()).setExtension('x', "pim96").build()
            val factory = SortKeys.factory
            val nestedFolderKeyReads = AtomicInteger()
            SortKeys.factory = { languages ->
                val collation = factory(languages)
                object : Collation by collation {
                    override fun key(text: String): SortKey {
                        if (text == "Primary branch") nestedFolderKeyReads.incrementAndGet()
                        return collation.key(text)
                    }
                }
            }
            try {
                SortKeys.use(listOf(probeLocale) + appLocales.drop(1))
                val storage = text(R.string.internal_storage)
                val folders = hasText(text(R.string.tab_folders)) and hasAnyAncestor(hasTestTag(LibraryTags.TABS))
                waitFor(folders)
                compose.onNode(folders).performScrollTo().performClick()
                waitFor(hasText(storage))
                waitFor(hasText("test_card"))
                assertThat(nestedFolderKeyReads.get()).describedAs("deep folder sorting before Tree is selected").isZero()

                runBlocking {
                    val store = ConfigurationStore(context)
                    val file = """{"version":3,"library":{"foldersMode":"tree"}}"""
                    val ready = store.preview(file.byteInputStream()) as ConfigurationPreviewResult.Ready
                    assertThat(store.apply(ready.preview)).isInstanceOf(ConfigurationWriteResult.Applied::class.java)
                }
                tap(branch(storage))
                tap(branch("Shared"))
                waitFor(hasText("Primary branch"))
                assertThat(nestedFolderKeyReads.get()).isPositive()
            } finally {
                SortKeys.factory = factory
                SortKeys.use(appLocales)
            }
        }

    private fun branch(name: String, expanded: Boolean = false): SemanticsMatcher {
        val states = if (expanded) listOf("Expanded", "Развёрнуто") else listOf("Collapsed", "Свёрнуто")
        return hasContentDescription(name) and SemanticsMatcher("branch is ${states.first()}") { node ->
            node.config.getOrNull(SemanticsProperties.StateDescription) in states
        }
    }

    private fun text(id: Int) = compose.activity.getString(id)

    private fun description(id: Int) = hasContentDescription(text(id))

    private fun waitFor(matcher: SemanticsMatcher) = compose.waitUntilAtLeastOneExists(matcher, timeoutMillis = 10_000)

    private fun tap(matcher: SemanticsMatcher) {
        waitFor(matcher)
        compose.onNode(matcher).performClick()
    }
}

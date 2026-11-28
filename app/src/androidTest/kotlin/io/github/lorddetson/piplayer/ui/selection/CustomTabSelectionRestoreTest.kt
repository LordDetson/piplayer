package io.github.lorddetson.piplayer.ui.selection

import androidx.activity.ComponentActivity
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lorddetson.piplayer.library.FakeMediaIndex
import io.github.lorddetson.piplayer.library.FakeMediaIndex.Companion.row
import io.github.lorddetson.piplayer.library.LibraryRule
import io.github.lorddetson.piplayer.library.customtabs.CustomTabDefinition
import io.github.lorddetson.piplayer.library.customtabs.CustomTabRecord
import io.github.lorddetson.piplayer.library.customtabs.CustomTabSource
import io.github.lorddetson.piplayer.library.customtabs.CustomTabTemplateSource
import io.github.lorddetson.piplayer.library.customtabs.CustomTabTracks
import io.github.lorddetson.piplayer.library.customtabs.TabTagRule
import io.github.lorddetson.piplayer.library.customtabs.TabTagRuleSet
import io.github.lorddetson.piplayer.library.customtabs.TabTextComparison
import io.github.lorddetson.piplayer.library.customtabs.TabTextField
import io.github.lorddetson.piplayer.library.customtabs.TagRuleMatch
import io.github.lorddetson.piplayer.library.customtabs.newCustomTabId
import io.github.lorddetson.piplayer.settings.ListOrder
import io.github.lorddetson.piplayer.ui.GrantAudioPermission
import io.github.lorddetson.piplayer.ui.library.CustomTabList
import io.github.lorddetson.piplayer.ui.library.CustomTabSelectionViewModel
import io.github.lorddetson.piplayer.ui.library.rememberCustomTabList
import org.assertj.core.api.Assertions.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class CustomTabSelectionRestoreTest {

    private val index = FakeMediaIndex().apply { volume().rows = List(1_003) { row(it + 1L, genre = "Rock") } }
    private val compose = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(GrantAudioPermission).around(LibraryRule { index }).around(compose)

    @Test
    fun savedSourceIdentityStaysBoundedAndDetectsEditsToLargeRules() {
        val id = newCustomTabId()
        val pad = " ".repeat(300_000)
        fun tab(genre: String): CustomTabRecord {
            val tagRules = checkNotNull(TabTagRuleSet.create(
                TagRuleMatch.ALL, listOf(TabTagRule.Text(TabTextField.GENRE, TabTextComparison.EXACT, pad + genre)),
            ))
            return CustomTabRecord(
                CustomTabDefinition(id, "Genres", CustomTabTemplateSource.Rules(tagRules)),
                CustomTabSource.Rules(tagRules),
            )
        }
        val current = mutableStateOf(tab("Rock"))
        lateinit var saved: SavedStateHandle
        lateinit var model: CustomTabSelectionViewModel
        compose.runOnUiThread {
            saved = SavedStateHandle()
            model = CustomTabSelectionViewModel(saved)
        }
        compose.setContent {
            rememberCustomTabList(current.value, ListOrder("title"), "", granted = false, selectionModel = model)
        }
        fun persistedIdentity() = compose.runOnIdle {
            saved.keys().mapNotNull { saved.get<String>(it) }.single()
        }
        val before = persistedIdentity()
        compose.runOnIdle { current.value = tab("Pop") }
        val after = persistedIdentity()

        assertThat(before.length).isLessThanOrEqualTo(100)
        assertThat(after.length).isLessThanOrEqualTo(100)
        assertThat(after).isNotEqualTo(before)
    }

    @Test
    fun recreatingTheContentWithTheSameLifecycleOwnerKeepsMoreThanOneThousandExcludedRows() {
        val tagRules = checkNotNull(TabTagRuleSet.create(
            TagRuleMatch.ALL, listOf(TabTagRule.Text(TabTextField.GENRE, TabTextComparison.EXACT, "Rock")),
        ))
        val record = CustomTabRecord(
            CustomTabDefinition(newCustomTabId(), "Rock", CustomTabTemplateSource.Rules(tagRules)),
            CustomTabSource.Rules(tagRules),
        )
        lateinit var current: CustomTabList
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            val model = viewModel { CustomTabSelectionViewModel(createSavedStateHandle()) }
            val list = rememberCustomTabList(record, ListOrder("title"), "", granted = true, selectionModel = model)
            SideEffect { current = list }
        }
        fun waitForRows() = compose.waitUntil(20_000) {
            compose.runOnIdle { (current.tracks as? CustomTabTracks.Loaded)?.tracks?.size == 1_003 }
        }
        waitForRows()
        val excluded = compose.runOnIdle {
            val tracks = (current.tracks as CustomTabTracks.Loaded).tracks
            val ids = tracks.take(1_001).map { it.occurrence }
            current.selectAll()
            val toggle = current.rowSelection().toggle
            ids.forEach(toggle)
            ids
        }
        compose.runOnIdle { assertThat(current.selection?.count).isEqualTo(2) }

        restoration.emulateSavedInstanceStateRestore()

        waitForRows()
        compose.runOnIdle {
            val selection = current.selection?.selection
            assertThat(selection).isEqualTo(Selection.AllExcept(excluded.toSet(), ""))
            assertThat(selection?.saved()).isNull()
        }
    }
}

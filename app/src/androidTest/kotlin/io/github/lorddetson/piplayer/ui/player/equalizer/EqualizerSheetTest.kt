package io.github.lorddetson.piplayer.ui.player.equalizer

import android.content.Context
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.core.app.ActivityOptionsCompat
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lorddetson.piplayer.R
import io.github.lorddetson.piplayer.TestFiles
import io.github.lorddetson.piplayer.settings.PlaybackOptionsStore
import io.github.lorddetson.piplayer.settings.SettingsFiles
import io.github.lorddetson.piplayer.settings.equalizer.EqualizerCurve
import io.github.lorddetson.piplayer.settings.equalizer.EqualizerFileResult
import io.github.lorddetson.piplayer.settings.equalizer.EqualizerFilter
import io.github.lorddetson.piplayer.settings.equalizer.EqualizerFilterType
import io.github.lorddetson.piplayer.settings.equalizer.EqualizerOptions
import io.github.lorddetson.piplayer.settings.equalizer.EqualizerPoint
import io.github.lorddetson.piplayer.settings.equalizer.EqualizerPresetFiles
import io.github.lorddetson.piplayer.settings.equalizer.EqualizerStore
import io.github.lorddetson.piplayer.ui.theme.PiPlayerTheme
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EqualizerSheetTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val context: Context = TestFiles.targetContext
    private val file = SettingsFiles.settings(context)
    private val equalizerStore: EqualizerStore = EqualizerStore(context = context)
    private val keys = listOf(
        PlaybackOptionsStore.EQUALIZER,
        stringPreferencesKey("equalizer_editor_mode"),
        stringPreferencesKey("equalizer_presets"),
    )
    private lateinit var savedValues: List<String?>
    private lateinit var input: File
    private lateinit var output: File

    @Before
    fun setUp() {
        input = File.createTempFile("equalizer-import-", ".txt", context.cacheDir)
        output = File.createTempFile("equalizer-export-", ".json", context.cacheDir)
        runBlocking {
            savedValues = file.data.first().let { prefs -> keys.map { prefs[it] } }
            SettingsFiles.edit(file) { prefs -> keys.forEach { prefs.remove(it) } }
        }
        val picker = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(
                    requestCode: Int,
                    contract: ActivityResultContract<I, O>,
                    input: I,
                    options: ActivityOptionsCompat?,
                ) {
                    val document = when (contract) {
                        is ActivityResultContracts.OpenDocument -> this@EqualizerSheetTest.input
                        is ActivityResultContracts.CreateDocument -> output
                        else -> error("Unexpected equalizer file contract")
                    }
                    dispatchResult(requestCode, Uri.fromFile(document))
                }
            }
        }
        compose.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                PiPlayerTheme { EqualizerSheet(openAndroidPanel = null, onDismiss = {}) }
            }
        }
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("equalizer-enabled")).fetchSemanticsNodes().isNotEmpty() }
    }

    @After
    fun tearDown() {
        input.delete()
        output.delete()
        runBlocking {
            SettingsFiles.edit(file) { prefs ->
                for ((index, key) in keys.withIndex()) {
                    val value = savedValues[index]
                    if (value == null) prefs.remove(key) else prefs[key] = value
                }
            }
        }
    }

    @Test
    fun graphicEQKeepsAllPointsAndRejectsAnInvalidFileWithoutChangingTheCurve() {
        val points = (0..126).map { EqualizerPoint(20f + it * 5, it / 10f) }
        input.writeText("GraphicEQ: " + points.joinToString("; ") { "${it.frequencyHz} ${it.gainDb}" })
        scrollAndClick("equalizer-import")
        compose.waitUntil(5_000) { current().curve == EqualizerCurve.GraphicResponse(points) }
        awaitToggleOn("equalizer-enabled")
        openAdvanced()
        scrollAndClick("equalizer-point-126")
        compose.onNodeWithTag("equalizer-gain").performTextReplacement("-4.125")
        compose.onNodeWithTag("equalizer-point-save").performClick()
        val updated = points.dropLast(1) + points.last().copy(gainDb = -4.125f)
        compose.waitUntil(5_000) { current().curve == EqualizerCurve.GraphicResponse(updated) }

        input.writeText("GraphicEQ: 20 1; 100 0\nInclude: another-file.txt")
        scrollAndClick("equalizer-import")
        compose.waitUntil(5_000) {
            val invalid = hasText(context.getString(R.string.equalizer_import_invalid))
            compose.onAllNodes(hasTestTag("equalizer-status") and invalid).fetchSemanticsNodes().isNotEmpty()
        }
        assertThat(current().curve).isEqualTo(EqualizerCurve.GraphicResponse(updated))
    }

    @Test
    fun apoPresetSupportsPreciseEditingAndExportThroughTheFilePicker() {
        input.writeText("Preamp: -6 dB\nFilter 1: ON LSC Fc 105.5 Hz Gain 2.5 dB Q 0.71")
        scrollAndClick("equalizer-import")
        compose.waitUntil(5_000) { current().curve is EqualizerCurve.Parametric }
        openAdvanced()
        scrollAndClick("equalizer-filter-0")
        compose.onNodeWithTag("equalizer-quality").performTextReplacement("0.8125")
        compose.onNodeWithTag("equalizer-filter-save").performClick()
        val original = EqualizerFilter(EqualizerFilterType.LSC, 105.5f, 2.5f, 0.8125f)
        compose.waitUntil(5_000) { current().curve == EqualizerCurve.Parametric(listOf(original)) }

        scrollAndClick("equalizer-preset")
        compose.onNodeWithTag("equalizer-save-new").performClick()
        compose.onNodeWithTag("equalizer-preset-name").performTextReplacement("Desk speakers")
        compose.onNodeWithTag("equalizer-preset-save").performClick()
        compose.waitUntil(5_000) { runBlocking { equalizerStore.states.first().presets.size == 1 } }
        val preset = runBlocking { equalizerStore.states.first().presets.single() }
        scrollAndClick("equalizer-preset")
        compose.onNodeWithTag("equalizer-manage-presets").performClick()
        compose.onNodeWithTag("equalizer-manage-preset-${preset.id}").performClick()
        compose.onNodeWithTag("equalizer-export-preset").performClick()
        compose.waitUntil(5_000) { output.length() > 0 }
        assertThat(output.inputStream().use(EqualizerPresetFiles::read))
            .isEqualTo(EqualizerFileResult.Loaded(current(), preset))
    }

    @Test
    fun apoBandwidthAndCornerShelvesKeepTheirParametersWhileEditing() {
        input.writeText("Filter: ON PEQ Fc 12000 Hz Gain 9 dB BW Oct 1.3\nFilter: ON LS 6dB Fc 100 Hz Gain 6 dB")
        scrollAndClick("equalizer-import")
        compose.waitUntil(5_000) { (current().curve as? EqualizerCurve.Parametric)?.filters?.size == 2 }
        openAdvanced()
        scrollAndClick("equalizer-filter-0")
        compose.onNodeWithTag("equalizer-bandwidth").performTextReplacement("1.45")
        compose.onNodeWithTag("equalizer-filter-save").performClick()
        compose.waitUntil(5_000) {
            (current().curve as? EqualizerCurve.Parametric)?.filters?.first()?.bandwidthOctaves == 1.45f
        }
        scrollAndClick("equalizer-filter-1")
        compose.onNodeWithTag("equalizer-frequency").assertIsDisplayed()
        compose.onNodeWithTag("equalizer-filter-save").performClick()
        compose.waitForIdle()
        val filters = (current().curve as EqualizerCurve.Parametric).filters
        assertThat(filters[0].q).isNull()
        assertThat(filters[1].type).isEqualTo(EqualizerFilterType.LS)
        assertThat(filters[1].frequencyHz).isEqualTo(100f)
    }

    private fun current(): EqualizerOptions = runBlocking { PlaybackOptionsStore(file).current().equalizer }

    private fun openAdvanced() {
        val tag = "equalizer-advanced"
        scrollAndClick(tag)
        awaitToggleOn(tag)
    }

    private fun awaitToggleOn(tag: String) {
        val switchedOn = hasTestTag(tag) and SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On)
        compose.waitUntil(5_000) { compose.onAllNodes(switchedOn).fetchSemanticsNodes().size == 1 }
    }

    private fun scrollAndClick(tag: String) {
        compose.onNodeWithTag("equalizer-sheet").performScrollToNode(hasTestTag(tag))
        compose.onNodeWithTag(tag).assertIsDisplayed().performClick()
    }
}

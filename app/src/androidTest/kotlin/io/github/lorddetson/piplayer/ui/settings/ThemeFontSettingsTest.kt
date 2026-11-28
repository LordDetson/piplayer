package io.github.lorddetson.piplayer.ui.settings

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Density
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lorddetson.piplayer.TestFiles
import io.github.lorddetson.piplayer.settings.AppearanceSettings
import io.github.lorddetson.piplayer.settings.CustomThemesSettings
import io.github.lorddetson.piplayer.settings.SettingsFiles
import io.github.lorddetson.piplayer.settings.ThemeFontSelection
import io.github.lorddetson.piplayer.settings.ThemeMode
import io.github.lorddetson.piplayer.settings.UiCanvasSettings
import io.github.lorddetson.piplayer.settings.bottomNavigationLayouts
import io.github.lorddetson.piplayer.settings.librarytabs.LibraryTabsSettings
import io.github.lorddetson.piplayer.settings.miniPlayerPanels
import io.github.lorddetson.piplayer.settings.nowPlayingPanels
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
@OptIn(ExperimentalTestApi::class)
class ThemeFontSettingsTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val context = TestFiles.targetContext
    private val settings = AppearanceSettings(context)
    private val file = SettingsFiles.settings(context)
    private var previousThemes: String? = null
    private var previousSelected: String? = null
    private var previousMode: String? = null
    private lateinit var document: File
    private var importedFileName: String? = null
    private var savedThemeId: String? = null

    @Before
    fun startFromSystemTheme() {
        val preferences = runBlocking { file.data.first() }
        previousThemes = preferences[CustomThemesSettings.THEMES]
        previousSelected = preferences[CustomThemesSettings.SELECTED]
        previousMode = preferences[AppearanceSettings.THEME]
        runBlocking { settings.setTheme(ThemeMode.SYSTEM) }
        document = File.createTempFile("font-document-", ".bin", context.cacheDir)
    }

    @After
    fun restoreAppearance() {
        document.delete()
        runBlocking {
            SettingsFiles.edit(file) { preferences ->
                val themes = CustomThemesSettings.THEMES
                val selected = CustomThemesSettings.SELECTED
                val mode = AppearanceSettings.THEME
                previousThemes?.let { preferences[themes] = it } ?: preferences.remove(themes)
                previousSelected?.let { preferences[selected] = it } ?: preferences.remove(selected)
                previousMode?.let { preferences[mode] = it } ?: preferences.remove(mode)
                savedThemeId?.let { id ->
                    preferences.remove(AppearanceSettings.themeLayoutKey(id))
                    preferences.remove(LibraryTabsSettings.panelKey(id))
                    preferences.remove(UiCanvasSettings.key(id))
                    preferences.remove(nowPlayingPanels.key(id))
                    preferences.remove(miniPlayerPanels.key(id))
                    preferences.remove(bottomNavigationLayouts.key(id))
                }
            }
        }
        importedFileName?.let { name ->
            val directory = File(context.noBackupFilesDir, "theme-fonts")
            File(directory, name).delete()
            File(directory, "$name.pending").delete()
        }
    }

    @Test
    fun chooseAndSaveBuiltInFontFromSettingsAtLargeFontScale() {
        showSettings(fontScale = 2f)
        openEditor()

        compose.onNodeWithTag("theme_font_system").performScrollTo().assertIsSelected()
        compose.onNodeWithTag("theme_font_inter").performScrollTo().performClick().assertIsSelected()
        val default = Typography().bodyLarge
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithTag("theme_font_preview").performScrollTo()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val preview = layouts.single().layoutInput
        assertThat(preview.density.fontScale).isEqualTo(2f)
        assertThat(preview.style.fontFamily).isNotEqualTo(default.fontFamily)
        assertThat(preview.style.fontSize).isEqualTo(default.fontSize)
        assertThat(preview.style.fontWeight).isEqualTo(default.fontWeight)
        assertThat(settings.read().customTheme).isNull()

        save("Large Inter")

        assertThat(settings.read().customTheme?.font).isEqualTo(ThemeFontSelection.BuiltIn("inter"))
    }

    @Test
    fun unsupportedDocumentKeepsThePreviouslySelectedFont() {
        document.writeText("Not a font")
        showSettings()
        openEditor()
        compose.onNodeWithTag("theme_font_inter").performScrollTo().performClick().assertIsSelected()
        compose.onNodeWithTag("theme_font_import").performScrollTo().performClick()
        compose.waitUntilExactlyOneExists(hasTestTag("theme_font_error"), timeoutMillis = 5_000)
        compose.onNodeWithTag("theme_font_error").performScrollTo().assertExists()
        compose.onNodeWithTag("theme_font_inter").performScrollTo().assertIsSelected()

        save("Keep Inter")

        assertThat(settings.read().customTheme?.font).isEqualTo(ThemeFontSelection.BuiltIn("inter"))
    }

    @Test
    fun choosingARealFontCopiesItPrivatelyAndSavingSurvivesLosingTheDocument() {
        val original = TestFiles.assets.open("fonts/IBMPlexMono-Regular.otf").use { it.readBytes() }
        document.writeBytes(original)
        showSettings()
        openEditor()
        compose.onNodeWithTag("theme_font_import").performScrollTo().performClick()
        compose.waitUntilExactlyOneExists(hasTestTag("theme_font_imported"), timeoutMillis = 5_000)
        compose.onNodeWithTag("theme_font_imported").performScrollTo().assertIsSelected()
        compose.onNodeWithTag("theme_font_preview").performScrollTo()
        compose.waitUntil(5_000) { fontFamilyOf("theme_font_preview") != Typography().bodyLarge.fontFamily }
        assertThat(settings.read().customTheme).isNull()

        save("Local Plex")
        val font = checkNotNull(AppearanceSettings(context).read().customTheme?.font as? ThemeFontSelection.Imported)
        importedFileName = font.fileName
        assertThat(font.displayName).isEqualTo(document.name)
        assertThat(document.delete()).isTrue()

        val ownCopy = File(File(context.noBackupFilesDir, "theme-fonts"), font.fileName)
        val marker = File(ownCopy.parentFile, "${font.fileName}.pending")
        compose.waitUntil(5_000) { !marker.exists() }
        assertThat(ownCopy.readBytes()).containsExactly(*original)
        assertThat(AppearanceSettings(context).read().customTheme?.font).isEqualTo(font)
    }

    @Test
    fun thePickerAdmitsFontFilesWithUnexpectedProviderMimeTypes() {
        showSettings(pickedDocument = null)
        openEditor()
        compose.onNodeWithTag("theme_font_import").performScrollTo().performClick()
        compose.onNodeWithTag("theme_font_system").performScrollTo().assertIsSelected()
    }

    @Test
    fun nestedThemeInheritsActiveFontUntilSystemIsRequested() {
        compose.setContent {
            PiPlayerTheme(font = ThemeFontSelection.BuiltIn("ibm_plex_mono")) {
                Column {
                    Text("Outer font", Modifier.testTag("outer"), style = MaterialTheme.typography.bodyLarge)
                    PiPlayerTheme {
                        Text("Inherited font", Modifier.testTag("inherited"), style = MaterialTheme.typography.bodyLarge)
                    }
                    PiPlayerTheme(font = ThemeFontSelection.System) {
                        Text("System font", Modifier.testTag("system"), style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        }
        val default = Typography().bodyLarge.fontFamily
        val outer = fontFamilyOf("outer")
        assertThat(outer).isNotEqualTo(default)
        assertThat(fontFamilyOf("inherited")).isEqualTo(outer)
        assertThat(fontFamilyOf("system")).isEqualTo(default)
    }

    private fun fontFamilyOf(tag: String): FontFamily? {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        return layouts.single().layoutInput.style.fontFamily
    }

    private fun showSettings(fontScale: Float = 1f, pickedDocument: Uri? = Uri.fromFile(document)) {
        val picker = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(
                    requestCode: Int,
                    contract: ActivityResultContract<I, O>,
                    input: I,
                    options: ActivityOptionsCompat?,
                ) {
                    assertThat(contract).isInstanceOf(ActivityResultContracts.OpenDocument::class.java)
                    assertThat((input as Array<*>).toList()).containsExactly("*/*")
                    dispatchResult(requestCode, pickedDocument)
                }
            }
        }
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(
                LocalActivityResultRegistryOwner provides picker,
                LocalDensity provides Density(density, fontScale),
            ) {
                PiPlayerTheme { SettingsScreen(onBack = {}, onOpenFolders = {}) }
            }
        }
    }

    private fun openEditor() {
        compose.onNodeWithTag("theme_editor_open").performScrollTo().performClick()
    }

    private fun save(name: String) {
        compose.onNodeWithTag("theme_editor_name").performScrollTo().performTextReplacement(name)
        compose.onNodeWithTag("theme_editor_save").performClick()
        compose.waitUntil(5_000) { settings.read().customTheme?.name == name }
        savedThemeId = settings.read().customTheme?.id
    }
}

package io.github.lorddetson.piplayer.ui.settings

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.datastore.preferences.core.Preferences
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextLayoutResult
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lorddetson.piplayer.R
import io.github.lorddetson.piplayer.TestFiles
import io.github.lorddetson.piplayer.identification.fingerprint.PipeTestProvider
import io.github.lorddetson.piplayer.library.customtabs.CustomTabSourceDraft
import io.github.lorddetson.piplayer.library.lists.ListKind
import io.github.lorddetson.piplayer.settings.AppearanceSettings
import io.github.lorddetson.piplayer.settings.ArtworkShapePreset
import io.github.lorddetson.piplayer.settings.LibraryRowRole
import io.github.lorddetson.piplayer.settings.SurfaceShapePreset
import io.github.lorddetson.piplayer.settings.ThemeOptionsSettings
import io.github.lorddetson.piplayer.settings.BottomDestination
import io.github.lorddetson.piplayer.settings.CustomTheme
import io.github.lorddetson.piplayer.settings.CustomThemesSettings
import io.github.lorddetson.piplayer.settings.MiniPlayerElement
import io.github.lorddetson.piplayer.settings.NowPlayingElement
import io.github.lorddetson.piplayer.settings.NowPlayingLayout
import io.github.lorddetson.piplayer.settings.SettingsFiles
import io.github.lorddetson.piplayer.settings.ThemeFontSelection
import io.github.lorddetson.piplayer.settings.ThemeMode
import io.github.lorddetson.piplayer.settings.ThemePalette
import io.github.lorddetson.piplayer.settings.UiBuiltInGesture
import io.github.lorddetson.piplayer.settings.UiCanvasLayout
import io.github.lorddetson.piplayer.settings.UiCanvasSettings
import io.github.lorddetson.piplayer.settings.UiGesture
import io.github.lorddetson.piplayer.settings.UiGestureAction
import io.github.lorddetson.piplayer.settings.UiGestureActionId
import io.github.lorddetson.piplayer.settings.UiGestureBinding
import io.github.lorddetson.piplayer.settings.UiGestureEnvironment
import io.github.lorddetson.piplayer.settings.UiGestureProfile
import io.github.lorddetson.piplayer.settings.UiGestureSlot
import io.github.lorddetson.piplayer.settings.UiGestureTarget
import io.github.lorddetson.piplayer.settings.UiSurface
import io.github.lorddetson.piplayer.settings.UiSurfaceGestures
import io.github.lorddetson.piplayer.settings.bottomNavigationLayouts
import io.github.lorddetson.piplayer.settings.librarytabs.CustomTabWrite
import io.github.lorddetson.piplayer.settings.librarytabs.CustomTabsSettings
import io.github.lorddetson.piplayer.settings.librarytabs.LibraryTabsSettings
import io.github.lorddetson.piplayer.settings.miniPlayerPanels
import io.github.lorddetson.piplayer.settings.nowPlayingPanels
import io.github.lorddetson.piplayer.ui.player.NOW_PLAYING_COVER_ID
import io.github.lorddetson.piplayer.ui.player.nextCoverGesture
import io.github.lorddetson.piplayer.ui.player.previousCoverGesture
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
class ThemePaletteEditorScreenTest {
    @Test
    fun opensTheThemeEditorWithShapeAndLibraryRowControls() {
        openEditor()
        compose.onNodeWithTag("theme_editor_surface_shape").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("theme_editor_artwork_shape").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("theme_editor_library_row_artwork").performScrollTo().assertIsDisplayed()
    }

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val context = TestFiles.targetContext
    private val settings = AppearanceSettings(context)
    private val file = SettingsFiles.settings(context)
    private lateinit var before: Preferences
    private var fontDocument: Uri? = null

    @Before
    fun showSettings() {
        runBlocking {
            before = file.data.first()
            settings.setTheme(ThemeMode.LIGHT)
            SettingsFiles.edit(file) {
                ThemeOptionsSettings.storeShapes(it, ThemeMode.LIGHT.stored, null)
                ThemeOptionsSettings.storeLibraryRows(it, ThemeMode.LIGHT.stored, null)
            }
        }
        val picker = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(
                    requestCode: Int,
                    contract: ActivityResultContract<I, O>,
                    input: I,
                    options: ActivityOptionsCompat?,
                ) {
                    check(contract is ActivityResultContracts.OpenDocument)
                    dispatchResult(requestCode, fontDocument)
                }
            }
        }
        compose.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                PiPlayerTheme { SettingsScreen(onBack = {}, onOpenFolders = {}) }
            }
        }
    }

    @After
    fun resetAppearance() {
        runBlocking {
            SettingsFiles.edit(file) { preferences ->
                val relevant = listOf(
                    "theme_mode", "custom_themes", "selected_custom_theme_id", "now_playing_presentation_",
                    "library_panel_", "now_playing_panel_", "mini_player_panel_", "bottom_navigation_",
                    "ui_canvas_", "custom_library_tab_", "theme_shapes_", "theme_library_rows_",
                )
                for (key in (preferences.asMap().keys + before.asMap().keys).filter { key ->
                    relevant.any(key.name::startsWith)
                }) {
                    @Suppress("UNCHECKED_CAST")
                    val stringKey = key as Preferences.Key<String>
                    before[stringKey]?.let { preferences[stringKey] = it } ?: preferences.remove(key)
                }
            }
        }
    }

    @Test
    fun theThreePaletteRolesUpdateThePreviewAndAnIncompleteHexKeepsItsLastColor() {
        openEditor()
        node("save").assertIsNotEnabled()
        enter("name", "x".repeat(81))
        node("save").assertIsNotEnabled()
        enter("name", "Bright tests")
        node("accent_swatch_#6559B5").performScrollTo().performClick()
        assertPreview("accent", 0x6559B5)
        enter("accent", "#E65100")
        enter("background", "394963")
        enter("surface", "a8c7af")
        assertPreview("accent", 0xE65100)
        assertPreview("background", 0x394963)
        assertPreview("surface", 0xA8C7AF)

        enter("surface", "a8")
        node("save").assertIsNotEnabled()
        assertPreview("surface", 0xA8C7AF)
        enter("surface", "１２３ＡＢＣ")
        node("save").assertIsNotEnabled()
        assertPreview("surface", 0xA8C7AF)
        node("surface_inherit").performScrollTo().performClick()
        node("save").assertIsEnabled()
    }

    @Test
    fun automaticTextCanBeRestoredWithoutLosingTheManualColor() {
        openEditor()
        enter("background", "000000")
        enter("surface", "FFFFFF")
        node("contrast_warning").assertDoesNotExist()
        assertPreviewText("background", Color.White)
        assertPreviewText("surface", Color.Black)

        node("automatic_text").performScrollTo().performClick()
        enter("accent", "000000")
        enter("text", "000000")
        node("contrast_warning").performScrollTo()
        assertPreviewText("background", Color.Black)

        node("automatic_text").performScrollTo().performClick()
        node("contrast_warning").assertDoesNotExist()
        assertPreviewText("background", Color.White)
        node("automatic_text").performScrollTo().performClick()
        node("contrast_warning").performScrollTo()
        assertPreviewText("background", Color.Black)
    }

    @Test
    fun saveCreatesAndSelectsADurableThemeWhileKeepingTheSourceTheme() {
        val source = CustomTheme(
            "Palette source",
            ThemeMode.GRAPHITE,
            ThemePalette(surfaceRgb = 0x252525),
            ThemeFontSelection.BuiltIn("inter"),
        )
        val sourcePackage = runBlocking {
            CustomThemesSettings(context).save(source, select = true)
            settings.setNowPlayingLayout(NowPlayingLayout.EXPANDED)
            val tabs = CustomTabsSettings(context)
            assertThat(tabs.create("Palette test tab", CustomTabSourceDraft.Collection(ListKind.FAVORITES)))
                .isEqualTo(CustomTabWrite.STORED)
            val tab = tabs.tabs.first().last().definition.id
            val panel = LibraryTabsSettings(context)
            panel.setVisible("artists", false, source.id)
            panel.move(tab, 0)
            nowPlayingPanels.forContext(context).edit(source.id) { it.copy(hidden = it.hidden + NowPlayingElement.FAVORITE) }
            miniPlayerPanels.forContext(context).edit(source.id) { it.copy(hidden = it.hidden + MiniPlayerElement.COVER) }
            bottomNavigationLayouts.forContext(context).edit(source.id) { it.hide(BottomDestination.SEARCH) }
            val binding = UiGestureBinding(
                UiGestureSlot(UiGestureTarget.component(NOW_PLAYING_COVER_ID), UiGesture.builtIn(UiBuiltInGesture.TRIPLE_TAP)),
                UiGestureAction(UiGestureActionId.PLAY_PAUSE),
            )
            val surface = UiSurface.NOW_PLAYING
            val profile = UiGestureProfile().editSurface(surface, UiSurfaceGestures().assign(binding))
            assertThat(UiCanvasSettings(context).saveGestures(
                source.id,
                surface,
                UiCanvasLayout(emptyList(), hiddenStock = emptySet(), snapping = false),
                profile,
                UiGestureEnvironment(setOf(NOW_PLAYING_COVER_ID), emptyList(), listOf(previousCoverGesture, nextCoverGesture)),
            )).isTrue()
            settings.exportThemePackage { it.stored }.also {
                assertThat(it.panel?.tabs?.visible?.first()).isEqualTo(tab)
                assertThat(it.canvases?.gestures).isEqualTo(profile)
            }
        }
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("saved_theme_${source.id}")).fetchSemanticsNodes().isNotEmpty() }
        openEditor()
        assertPreview("surface", 0x252525)
        enter("name", "Palette copy")
        enter("accent", "FBE060")
        node("save").performClick()
        compose.waitUntil(5_000) { settings.read().customTheme?.name == "Palette copy" }
        val copy = checkNotNull(settings.read().customTheme)
        assertThat(copy.id).isNotEqualTo(source.id)
        assertThat(copy.palette).isEqualTo(source.palette.copy(accentRgb = 0xFBE060))
        assertThat(copy.font).isEqualTo(source.font)
        assertThat(settings.read().nowPlayingLayout).isEqualTo(NowPlayingLayout.EXPANDED)
        assertThat(runBlocking { settings.exportThemePackage { it.stored } })
            .isEqualTo(sourcePackage.copy(name = copy.name, palette = copy.palette))
        compose.onNodeWithText(context.getString(R.string.settings_now_playing_layout)).performScrollTo().performClick()
        val minimal = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton) and
            hasText(context.getString(R.string.now_playing_layout_minimal))
        compose.onNode(minimal).performClick()
        compose.waitUntil(5_000) { settings.read().nowPlayingLayout == NowPlayingLayout.MINIMAL }
        compose.onNodeWithTag("saved_theme_${source.id}").performScrollTo().performClick()
        compose.waitUntil(5_000) { settings.read().customTheme?.id == source.id }
        assertThat(settings.read().customTheme).isEqualTo(source)
        assertThat(settings.read().nowPlayingLayout).isEqualTo(NowPlayingLayout.EXPANDED)
        compose.onNodeWithTag("saved_theme_${copy.id}").performScrollTo().performClick()
        compose.waitUntil(5_000) { settings.read().customTheme?.id == copy.id }
        assertThat(AppearanceSettings(context).read().customTheme).isEqualTo(copy)
        assertThat(settings.read().nowPlayingLayout).isEqualTo(NowPlayingLayout.MINIMAL)
    }

    @Test
    fun anExternalThemeChangeDoesNotCloneTheWrongSettings() {
        openEditor()
        enter("name", "Stale palette draft")
        runBlocking { settings.setTheme(ThemeMode.DARK) }
        node("save").performClick()
        compose.waitUntilExactlyOneExists(hasTestTag("theme_editor_error"), timeoutMillis = 5_000)
        node("error").assertIsDisplayed()
        assertThat(settings.read().theme).isEqualTo(ThemeMode.DARK)
        assertThat(runBlocking { CustomThemesSettings(context).state.first().themes })
            .noneMatch { it.name == "Stale palette draft" }
    }

    @Test
    fun theThemeEditorAnnouncesItsOwnPaneUntilItCloses() {
        val pane = compose.onNode(SemanticsMatcher.expectValue(
            SemanticsProperties.PaneTitle, context.getString(R.string.theme_editor_title),
        ))
        pane.assertDoesNotExist()

        openEditor()
        pane.assertIsDisplayed()

        node("cancel").performClick()
        pane.assertDoesNotExist()
    }

    @Test
    fun theThemeEditorTitleIsAHeading() {
        openEditor()

        compose.onNodeWithText(context.getString(R.string.theme_editor_title)).assert(isHeading())
    }

    @Test
    fun cancelAndBackLeaveTheSavedAppearanceAlone() {
        val before = settings.read()
        openEditor()
        enter("name", "Canceled draft")
        enter("accent", "995599")
        node("surface_shape_square").performScrollTo().performClick()
        node("artwork_shape_circle").performScrollTo().performClick()
        node("library_row_artwork").performScrollTo().performClick()
        node("cancel").performClick()
        assertThat(settings.read()).isEqualTo(before)

        openEditor()
        enter("name", "Back draft")
        enter("surface", "339922")
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitUntilExactlyOneExists(hasTestTag("theme_editor_open"), timeoutMillis = 5_000)
        assertThat(settings.read()).isEqualTo(before)
    }

    @Test
    fun persistsIndependentShapeAndLibraryRowChoicesInASavedVariant() {
        val source = settings.read()
        openEditor()
        enter("name", "Shapes and rows")
        node("surface_shape_square").performScrollTo().performClick()
        node("artwork_shape_circle").performScrollTo().performClick()
        node("library_row_artist").performScrollTo().performClick()
        node("save").performClick()
        compose.waitUntil(5_000) { settings.read().customTheme?.name == "Shapes and rows" }
        val variant = settings.read()
        assertThat(variant.shapes.surface).isEqualTo(SurfaceShapePreset.SQUARE)
        assertThat(variant.shapes.artwork).isEqualTo(ArtworkShapePreset.CIRCLE)
        assertThat(variant.libraryRows.hidden).containsExactly(LibraryRowRole.ARTIST)
        runBlocking { settings.setTheme(source.theme) }
        assertThat(settings.read()).isEqualTo(source)
    }

    @Test
    fun dismissingTheDraftClosesAnOngoingFontReadWithoutChangingTheNextDraft() {
        val uri = PipeTestProvider.stalledFont(context)
        fontDocument = uri
        val directory = File(context.noBackupFilesDir, "theme-fonts")
        val existing = directory.list().orEmpty().toSet()
        try {
            openEditor()
            compose.onNodeWithTag("theme_font_import").performScrollTo().performClick()
            compose.waitUntil(5_000) {
                directory.list().orEmpty().any { it.startsWith("font-") && it !in existing }
            }
            node("cancel").performClick()
            openEditor()
            compose.waitUntil(5_000) { PipeTestProvider.isFontReaderClosed(context, uri) }
            compose.waitUntil(5_000) { directory.list().orEmpty().all { it in existing } }
            compose.onNodeWithTag("theme_font_system").performScrollTo().assertIsSelected()
            compose.onNodeWithTag("theme_font_error").assertDoesNotExist()
        } finally {
            PipeTestProvider.closeFontPipe(context, uri)
        }
    }

    private fun openEditor() = node("open").performScrollTo().performClick()

    private fun node(suffix: String) = compose.onNodeWithTag("theme_editor_$suffix")

    private fun enter(suffix: String, value: String) =
        node(suffix).performScrollTo().performTextReplacement(value)

    private fun assertPreview(role: String, rgb: Int) {
        val pixels = node("preview_$role").performScrollTo().captureToImage().toPixelMap()
        assertThat(pixels[pixels.width / 2, pixels.height / 2].toArgb() and 0xFFFFFF).isEqualTo(rgb)
    }

    private fun assertPreviewText(role: String, color: Color) {
        val layouts = mutableListOf<TextLayoutResult>()
        node("preview_${role}_label").performScrollTo()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertThat(layouts.single().layoutInput.style.color).isEqualTo(color)
    }
}

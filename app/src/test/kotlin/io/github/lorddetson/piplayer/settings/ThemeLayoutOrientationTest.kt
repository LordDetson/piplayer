package io.github.lorddetson.piplayer.settings

import io.github.lorddetson.piplayer.settings.ThemeLayoutOrientation.LANDSCAPE
import io.github.lorddetson.piplayer.settings.ThemeLayoutOrientation.PORTRAIT
import io.github.lorddetson.piplayer.settings.librarytabs.LibraryTabsSettings
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class ThemeLayoutOrientationTest {
    private val file = MemoryDataStore()
    private val canvases = UiCanvasSettings(file)
    private val appearance = AppearanceSettings(file)
    private val themeId = ThemeMode.SYSTEM.stored
    private val surface = UiSurface.NOW_PLAYING
    private val cover = UiCanvasItem("now:cover", UiCanvasBounds(0, 0, 300, 400))
    private val portrait = UiCanvasLayout(listOf(cover), hiddenStock = emptySet())
    private val landscape = portrait.move(cover.id, 400, 0)

    @Test
    fun `reading an unset landscape is neutral and saves and resets address only the captured orientation`() = runBlocking<Unit> {
        assertThat(canvases.save(themeId, surface, portrait, PORTRAIT)).isTrue()
        val before = file.data.first()
        assertThat(canvases.state(LANDSCAPE).first().layouts.panels).isEmpty()
        assertThat(file.data.first()).isEqualTo(before)
        assertThat(canvases.save(themeId, surface, landscape, LANDSCAPE)).isTrue()
        assertThat(canvases.state(PORTRAIT).first().layouts.panels).containsEntry(surface, portrait)
        assertThat(canvases.state(LANDSCAPE).first().layouts.panels).containsEntry(surface, landscape)
        assertThat(canvases.save(themeId, surface, null, LANDSCAPE)).isTrue()
        assertThat(file.data.first()).isEqualTo(before)
    }

    @Test
    fun `captured unset layout rejects an intervening import only in the same orientation`() = runBlocking<Unit> {
        val unset = UiCanvasSettings.ExpectedLayout(null)
        assertThat(canvases.save(themeId, surface, portrait, PORTRAIT, unset)).isTrue()
        assertThat(canvases.save(themeId, surface, landscape, LANDSCAPE, unset)).isTrue()
        val beforeStaleSave = file.data.first()
        assertThat(canvases.save(themeId, surface, portrait, LANDSCAPE, unset)).isFalse()
        val environment = UiGestureEnvironment(setOf(cover.id), emptyList(), emptyList())
        assertThat(canvases.saveGestures(themeId, surface, portrait, UiGestureProfile(), environment,
            orientation = LANDSCAPE, expectedLayout = unset)).isFalse()
        assertThat(file.data.first()).isEqualTo(beforeStaleSave)
    }

    @Test
    fun `stale editor measurement cannot certify a replacement after a library control is hidden`() = runBlocking<Unit> {
        val stock = UiGestureBinding(
            UiGestureSlot(UiGestureTarget.component("tab:songs"), UiGesture.builtIn(UiBuiltInGesture.TAP)),
            UiGestureAction(UiGestureActionId.STOCK_CLICK, targetId = "tab:songs"),
        )
        val replacement = stock.copy(slot = UiGestureSlot(
            UiGestureTarget.component("library:search"), UiGesture.builtIn(UiBuiltInGesture.SWIPE_UP),
        ))
        val environment = UiGestureEnvironment(setOf("tab:songs", "library:search"), emptyList(), listOf(stock))
        val profile = UiGestureProfile(surfaces = mapOf(UiSurface.LIBRARY to UiSurfaceGestures(
            bindings = listOf(replacement), unbound = setOf(stock.slot),
        )))
        LibraryTabsSettings(file).setButtonVisible("search", false, themeId, PORTRAIT)
        val before = file.data.first()
        assertThat(canvases.saveGestures(themeId, UiSurface.LIBRARY, null, profile, environment,
            expectedLayout = UiCanvasSettings.ExpectedLayout(null))).isFalse()
        assertThat(file.data.first()).isEqualTo(before)
    }

    @Test
    fun `orientation fallbacks keep the shared profile and prune a binding only after both layouts lose its timeline`() = runBlocking<Unit> {
        val target = UiGestureTarget.component(cover.id)
        val animated = UiGestureTarget.component("now:play_pause")
        val binding = UiGestureBinding(
            UiGestureSlot(target, UiGesture.builtIn(UiBuiltInGesture.SWIPE_UP)),
            UiGestureAction(UiGestureActionId.NEXT_TRACK),
            listOf(UiGestureMotionPreset.FADE.timeline(animated)),
        )
        val profile = UiGestureProfile(surfaces = mapOf(surface to UiSurfaceGestures(listOf(binding))))
        val environment = UiGestureEnvironment(setOf(cover.id, "now:play_pause"), emptyList(), emptyList())
        assertThat(canvases.saveGestures(themeId, surface, null, profile, environment)).isTrue()
        assertThat(canvases.state(LANDSCAPE).first().layouts.gestures).isEqualTo(profile)
        val hiddenCover = UiCanvasLayout(emptyList(), hiddenStock = setOf(cover.id))
        assertThat(canvases.save(themeId, surface, hiddenCover, PORTRAIT)).isTrue()
        assertThat(canvases.state(PORTRAIT).first().layouts.gestures).isEqualTo(profile)
        val hiddenAnimation = UiCanvasLayout(emptyList(), hiddenStock = setOf("now:play_pause"))
        assertThat(canvases.save(themeId, surface, hiddenAnimation, LANDSCAPE)).isTrue()
        assertThat(canvases.state(PORTRAIT).first().layouts.gestures.isEmpty).isTrue()
        assertThat(canvases.state(LANDSCAPE).first().layouts.gestures.isEmpty).isTrue()
    }

    @Test
    fun `save as and standalone import transfer both layouts and old import starts with adaptive landscape`() = runBlocking<Unit> {
        assertThat(canvases.save(themeId, surface, portrait, PORTRAIT)).isTrue()
        assertThat(canvases.save(themeId, surface, landscape, LANDSCAPE)).isTrue()
        appearance.setNowPlayingLayout(NowPlayingLayout.MINIMAL, themeId, PORTRAIT)
        appearance.setNowPlayingLayout(NowPlayingLayout.EXPANDED, themeId, LANDSCAPE)
        val tabs = LibraryTabsSettings(file)
        tabs.setVisible("artists", false, themeId, LANDSCAPE)
        val copied = CustomTheme("Copy")
        assertThat(appearance.saveThemeVariant(appearance.read(LANDSCAPE), copied)).isEqualTo(ThemeVariantSave.SAVED)
        assertThat(canvases.state(PORTRAIT).first().layouts.panels).containsEntry(surface, portrait)
        assertThat(canvases.state(LANDSCAPE).first().layouts.panels).containsEntry(surface, landscape)
        assertThat(tabs.panel(PORTRAIT).first().layout.tabs.visible).contains("artists")
        assertThat(tabs.panel(LANDSCAPE).first().layout.tabs.hidden).contains("artists")
        val exported = appearance.exportThemePackage { it.stored }
        val packageBytes = ThemePackageCodec.encode(exported)
        val imported = (ThemePackageCodec.decode(packageBytes.inputStream()) as ThemePackageRead.Loaded).theme
        val theme = CustomTheme(imported.name, imported.base, imported.palette)
        assertThat(appearance.applyCustomTheme(theme, layout = imported.layout, canvases = imported.canvases, landscape = imported.landscape))
            .isInstanceOf(ThemeApplyResult.Applied::class.java)
        assertThat(appearance.read(PORTRAIT).nowPlayingLayout).isEqualTo(NowPlayingLayout.MINIMAL)
        assertThat(appearance.read(LANDSCAPE).nowPlayingLayout).isEqualTo(NowPlayingLayout.EXPANDED)
        assertThat(canvases.state(LANDSCAPE).first().layouts.panels).containsEntry(surface, landscape)

        assertThat(appearance.applyCustomTheme(CustomTheme("Legacy"), layout = NowPlayingLayout.MINIMAL))
            .isInstanceOf(ThemeApplyResult.Applied::class.java)
        assertThat(canvases.state(LANDSCAPE).first().layouts.panels).isEmpty()
        assertThat(appearance.read(LANDSCAPE).nowPlayingLayout).isEqualTo(NowPlayingLayout.STANDARD)
        assertThat(canvases.state(PORTRAIT).first().layouts.panels).containsEntry(surface, portrait)
    }

    @Test
    fun `save as preserves the effective built-in landscape presentation and panel orders`() = runBlocking<Unit> {
        appearance.setTheme(ThemeMode.DARK)
        val source = appearance.read(LANDSCAPE)
        val before = file.data.first()
        val copied = CustomTheme("Dark copy", base = ThemeMode.DARK)
        assertThat(appearance.saveThemeVariant(source, copied)).isEqualTo(ThemeVariantSave.SAVED)
        val after = file.data.first()
        assertThat(appearance.read(LANDSCAPE).nowPlayingLayout).isEqualTo(NowPlayingLayout.EXPANDED)
        assertThat(AppearanceSettings.savedPresentation(after, copied.id, LANDSCAPE)).isEqualTo(NowPlayingLayout.EXPANDED)
        assertThat(LibraryTabsSettings.panelOf(after, copied.id, LANDSCAPE))
            .isEqualTo(LibraryTabsSettings.panelOf(before, source.themeId, LANDSCAPE))
        assertThat(nowPlayingPanels.panelOf(after, copied.id, LANDSCAPE))
            .isEqualTo(nowPlayingPanels.panelOf(before, source.themeId, LANDSCAPE))
        assertThat(miniPlayerPanels.panelOf(after, copied.id, LANDSCAPE))
            .isEqualTo(miniPlayerPanels.panelOf(before, source.themeId, LANDSCAPE))
        assertThat(bottomNavigationLayouts.panelOf(after, copied.id, LANDSCAPE))
            .isEqualTo(bottomNavigationLayouts.panelOf(before, source.themeId, LANDSCAPE))
        assertThat(LibraryTabsSettings.savedPanel(after, copied.id, LANDSCAPE)).isNull()
        assertThat(nowPlayingPanels.savedPanel(after, copied.id, LANDSCAPE)).isNull()
        assertThat(miniPlayerPanels.savedPanel(after, copied.id, LANDSCAPE)).isNull()
        assertThat(bottomNavigationLayouts.savedPanel(after, copied.id, LANDSCAPE)).isNull()
        val canvasState = canvases.state(LANDSCAPE).first()
        assertThat(canvasState.layouts.panels).isEmpty()
        assertThat(canvasState.adaptiveStockFallback(surface)).isTrue()
    }
}

package io.github.lorddetson.piplayer.settings

import io.github.lorddetson.piplayer.settings.librarytabs.BuiltInLibraryTab
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class ThemePackageOrientationTest {
    @Test
    fun `current standalone export identifies the orientation format for an adaptive theme`() = runBlocking<Unit> {
        val packageData = AppearanceSettings(MemoryDataStore()).exportThemePackage(ThemeMode::stored)
        val exported = ThemePackageCodec.encode(packageData).decodeToString()
        assertThat(exported).contains(""""version":12""", """"landscape":{}""")
        assertThat(decode(12, "")).isInstanceOf(ThemePackageRead.Loaded::class.java)
    }

    @Test
    fun `a version eleven portrait-only stock replacement can be imported with adaptive landscape`() = runBlocking<Unit> {
        val group = UiGestureTarget.group(setOf("now:cover", "now:play_pause"))
        val stock = UiGestureSlot(UiGestureTarget.component("now:cover"), UiGesture.builtIn(UiBuiltInGesture.SWIPE_LEFT))
        val replacement = UiGestureBinding(
            UiGestureSlot(group, UiGesture.builtIn(UiBuiltInGesture.SWIPE_UP)), UiGestureAction(UiGestureActionId.NEXT_TRACK),
        )
        val profile = UiGestureProfile(surfaces = mapOf(UiSurface.NOW_PLAYING to UiSurfaceGestures(
            bindings = listOf(replacement), unbound = setOf(stock),
        )))
        val geometry = UiCanvasLayout(emptyList(), hiddenStock = emptySet(), groups = listOf(group.members.toSet()))
        val theme = ThemePackage("Legacy", ThemeMode.SYSTEM,
            canvases = UiThemeCanvases(mapOf(UiSurface.NOW_PLAYING to geometry), profile),
            shapes = ThemeShapes(artwork = ArtworkShapePreset.CIRCLE))
        val export = ThemePackageCodec.encode(theme)
        assertThat(export.decodeToString()).contains(""""version":11""")
        val decoded = ThemePackageCodec.decode(export.inputStream()) as ThemePackageRead.Loaded
        assertThat(AppearanceSettings(MemoryDataStore()).canPreviewThemePackage(decoded.theme)).isTrue()
    }

    @Test
    fun `version twelve preserves different portrait and landscape layouts`() {
        val imported = decode(12, ""","layout":"minimal","landscape":{"layout":"expanded"}""")
        assertThat(imported).isInstanceOf(ThemePackageRead.Loaded::class.java)
        val exported = ThemePackageCodec.encode((imported as ThemePackageRead.Loaded).theme)
        assertThat(exported.decodeToString()).contains(
            """"version":12""", """"layout":"minimal"""", """"landscape":{"layout":"expanded"}""",
        )
        assertThat(ThemePackageCodec.decode(exported.inputStream())).isEqualTo(imported)
    }

    @Test
    fun `landscape package rejects unknown presentation and orientation fields`() {
        assertThat(decode(12, ""","landscape":{"layout":"future"}""")).isEqualTo(ThemePackageRead.Invalid)
        assertThat(decode(12, ""","landscape":{"palette":{"accentRgb":1}}""")).isEqualTo(ThemePackageRead.Invalid)
        assertThat(decode(11, ""","landscape":{"layout":"expanded"}""")).isEqualTo(ThemePackageRead.Invalid)
    }

    @Test
    fun `portable tab removal restores stock when the remaining substitute has a masked timeline`() = runBlocking<Unit> {
        val custom = "tab:custom-ecba143b-16d4-47d5-85d4-f27c6f9042de"
        val songs = UiGestureTarget.component("tab:songs")
        val stock = UiGestureSlot(songs, UiGesture.builtIn(UiBuiltInGesture.TAP))
        val action = UiGestureAction(UiGestureActionId.STOCK_CLICK, targetId = songs.members.single())
        val alternate = UiGestureBinding(
            UiGestureSlot(songs, UiGesture.builtIn(UiBuiltInGesture.SWIPE_DOWN)), action,
            listOf(UiGestureMotionPreset.FADE.timeline(UiGestureTarget.component("library:search"))),
        )
        val deleted = UiGestureBinding(
            UiGestureSlot(UiGestureTarget.component(custom), UiGesture.builtIn(UiBuiltInGesture.SWIPE_UP)), action,
        )
        val profile = UiGestureProfile(surfaces = mapOf(UiSurface.LIBRARY to
            UiSurfaceGestures(listOf(alternate, deleted), setOf(stock))))
        val geometry = UiThemeCanvases(mapOf(
            UiSurface.LIBRARY to UiCanvasLayout(listOf(UiCanvasItem(custom, UiCanvasBounds(0, 0, 100, 100))), emptySet()),
            UiSurface.LIBRARY_WORKSPACE to UiCanvasLayout(emptyList(), hiddenStock = setOf("workspace:toolbar")),
        ))
        val theme = ThemePackage("Portable", ThemeMode.SYSTEM,
            canvases = geometry.copy(gestures = profile), landscape = ThemePackageLayout(canvases = geometry))
        val decoded = ThemePackageCodec.decode(ThemePackageCodec.encode(theme).inputStream()) as ThemePackageRead.Loaded
        assertThat(decoded.theme.canvases?.gestures?.surfaces?.get(UiSurface.LIBRARY)?.unbound.orEmpty()).doesNotContain(stock)
        assertThat(AppearanceSettings(MemoryDataStore()).canPreviewThemePackage(decoded.theme)).isTrue()
    }

    @Test
    fun `two individually supported icon budgets round trip above the version eleven byte cap`() {
        val icon = UiIconAsset(UiIconFormat.SVG, "<svg><!--" + "я".repeat(12_000) + "--><path d=\"M0 0 L1 1\"/></svg>")
        fun canvas(ids: List<String>) = UiCanvasLayout(ids.mapIndexed { index, id ->
            UiCanvasItem(id, UiCanvasBounds(index * 100, 0, 100, 100), style = UiControlStyle(icon = icon))
        }, hiddenStock = emptySet())
        val canvases = UiThemeCanvases(mapOf(
            UiSurface.LIBRARY to canvas(BuiltInLibraryTab.ids.map { "tab:$it" }),
            UiSurface.NOW_PLAYING to canvas(listOf("now:cover", "now:previous", "now:play_pause", "now:next", "now:seek", "now:queue")),
            UiSurface.BOTTOM_NAVIGATION to canvas(BottomDestination.entries.map { "nav:${it.id}" }),
        ))
        assertThat(canvases.isValid).isTrue()
        val variant = Json.encodeToString(canvases)
        val document = ""","canvases":$variant,"landscape":{"canvases":$variant}"""
        assertThat(document.encodeToByteArray().size).isGreaterThan(512 * 1_024)
        assertThat(decode(11, ""","canvases":$variant""")).isInstanceOf(ThemePackageRead.Loaded::class.java)
        assertThat(decode(11, document)).isEqualTo(ThemePackageRead.TooLarge)
        val decoded = decode(12, document) as ThemePackageRead.Loaded
        val encoded = ThemePackageCodec.encode(decoded.theme)
        assertThat(encoded.size).isGreaterThan(512 * 1_024)
        assertThat(ThemePackageCodec.decode(encoded.inputStream())).isEqualTo(decoded)
    }

    private fun decode(version: Int, extra: String) = ThemePackageCodec.decode(
        """{"version":$version,"name":"Example","base":"system"$extra}""".byteInputStream(),
    )
}

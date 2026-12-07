package io.github.lorddetson.piplayer.settings.configuration

import io.github.lorddetson.piplayer.settings.AppearanceSettings
import io.github.lorddetson.piplayer.settings.ArtworkShapePreset
import io.github.lorddetson.piplayer.settings.LibraryRowRole
import io.github.lorddetson.piplayer.settings.MemoryDataStore
import io.github.lorddetson.piplayer.settings.NowPlayingLayout
import io.github.lorddetson.piplayer.settings.ThemeLayoutOrientation.LANDSCAPE
import io.github.lorddetson.piplayer.settings.UiBuiltInGesture
import io.github.lorddetson.piplayer.settings.UiCanvasSettings
import io.github.lorddetson.piplayer.settings.UiGesture
import io.github.lorddetson.piplayer.settings.UiGestureAction
import io.github.lorddetson.piplayer.settings.UiGestureActionId
import io.github.lorddetson.piplayer.settings.UiGestureBinding
import io.github.lorddetson.piplayer.settings.UiGestureEnvironment
import io.github.lorddetson.piplayer.settings.UiGestureMotionPreset
import io.github.lorddetson.piplayer.settings.UiGestureProfile
import io.github.lorddetson.piplayer.settings.UiGestureSlot
import io.github.lorddetson.piplayer.settings.UiGestureTarget
import io.github.lorddetson.piplayer.settings.UiSurface
import io.github.lorddetson.piplayer.settings.UiSurfaceGestures
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class ConfigurationOrientationTest {
    private val file = MemoryDataStore()
    private val store = ConfigurationStore(file, object : ConfigurationLocale {
        override val backend = "activity"
        override fun read(): String? = null
        override fun write(value: String?) = false
    }, { "installation" })

    @Test
    fun `current export identifies the orientation format for an adaptive theme`() = runBlocking<Unit> {
        assertThat(store.export().decodeToString()).contains(""""version": 8""")
    }

    @Test
    fun `a legacy portrait replacement with a custom group imports over adaptive landscape`() = runBlocking<Unit> {
        val (profile, defaultNext) = applyLegacyPortraitCoverReplacement()
        val exported = store.export().decodeToString()
        assertThat(exported).contains(""""version": 8""", """"unbound"""", """"SWIPE_UP"""")
        val state = UiCanvasSettings(file).state(LANDSCAPE).first()
        assertThat(state.adaptiveStockFallback(UiSurface.NOW_PLAYING)).isTrue()
        assertThat(state.layouts.gestures).isEqualTo(profile)
        val environment = UiGestureEnvironment(setOf("now:cover", "now:play_pause"), emptyList(), listOf(defaultNext))
        val effective = state.layouts.gestures.withAdaptiveStockFallback(UiSurface.NOW_PLAYING, environment)
        assertThat(effective.resolve(UiSurface.NOW_PLAYING, environment)).containsExactly(defaultNext)
        val appearance = AppearanceSettings(file)
        appearance.setNowPlayingLayout(NowPlayingLayout.EXPANDED, orientation = LANDSCAPE)
        assertThat(appearance.read(LANDSCAPE).nowPlayingLayout).isEqualTo(NowPlayingLayout.EXPANDED)
        assertThat(UiCanvasSettings(file).state(LANDSCAPE).first().adaptiveStockFallback(UiSurface.NOW_PLAYING)).isTrue()
        val explicit = layout(8, """"landscape":{"canvases":{"now_playing":{"items":[],"hiddenStock":[]}}}""")
        assertThat(store.preview(explicit.byteInputStream())).isEqualTo(ConfigurationPreviewResult.Invalid)
    }

    @Test
    fun `landscape visual choices preserve the adaptive stock action of a legacy portrait replacement`() = runBlocking<Unit> {
        applyLegacyPortraitCoverReplacement()
        val visual = layout(8, """"landscape":{"shapes":{"artwork":"square"},"libraryRows":{"hidden":["year"]}}""")
        val before = UiCanvasSettings(file).state(LANDSCAPE).first().layouts.gestures
        assertThat(store.apply(preview(visual))).isInstanceOf(ConfigurationWriteResult.Applied::class.java)
        val saved = UiCanvasSettings(file).state(LANDSCAPE).first()
        assertThat(saved.layouts.gestures).isEqualTo(before)
        assertThat(saved.adaptiveStockFallback(UiSurface.NOW_PLAYING)).isTrue()
        val appearance = AppearanceSettings(file).read(LANDSCAPE)
        assertThat(appearance.shapes.artwork).isEqualTo(ArtworkShapePreset.SQUARE)
        assertThat(appearance.libraryRows.hidden).containsExactly(LibraryRowRole.YEAR)
    }

    @Test
    fun `landscape mini-player and workspace placement do not change the adaptive Now Playing stock action`() = runBlocking<Unit> {
        applyLegacyPortraitCoverReplacement()
        val unrelated = layout(8, """"landscape":{"canvases":{
            "mini_player":{"items":[],"hiddenStock":["mini:progress"]},
            "library_workspace":{"items":[],"hiddenStock":["workspace:toolbar"]}
        }}""")
        val before = UiCanvasSettings(file).state(LANDSCAPE).first().layouts.gestures
        assertThat(store.apply(preview(unrelated))).isInstanceOf(ConfigurationWriteResult.Applied::class.java)
        val saved = UiCanvasSettings(file).state(LANDSCAPE).first()
        assertThat(saved.layouts.gestures).isEqualTo(before)
        assertThat(saved.adaptiveStockFallback(UiSurface.NOW_PLAYING)).isTrue()
        assertThat(saved.adaptiveStockFallback(UiSurface.BOTTOM_NAVIGATION)).isTrue()
        assertThat(saved.adaptiveStockFallback(UiSurface.MINI_PLAYER)).isFalse()
        assertThat(saved.adaptiveStockFallback(UiSurface.LIBRARY)).isFalse()
    }

    private suspend fun applyLegacyPortraitCoverReplacement(): Pair<UiGestureProfile, UiGestureBinding> {
        val group = UiGestureTarget.group(setOf("now:cover", "now:play_pause"))
        val stock = UiGestureSlot(UiGestureTarget.component("now:cover"), UiGesture.builtIn(UiBuiltInGesture.SWIPE_LEFT))
        val replacement = UiGestureBinding(
            UiGestureSlot(group, UiGesture.builtIn(UiBuiltInGesture.SWIPE_UP)),
            UiGestureAction(UiGestureActionId.NEXT_TRACK),
        )
        val profile = UiGestureProfile(surfaces = mapOf(UiSurface.NOW_PLAYING to UiSurfaceGestures(
            bindings = listOf(replacement), unbound = setOf(stock),
        )))
        val canvas = """"canvases":{"now_playing":{"items":[],"hiddenStock":[],"groups":[["now:cover","now:play_pause"]]}}"""
        val document = layout(6, """$canvas,"gestures":${writeUnit(UiGestureProfile.serializer(), profile)}""")
        assertThat(store.apply(preview(document))).isInstanceOf(ConfigurationWriteResult.Applied::class.java)
        return profile to UiGestureBinding(stock, replacement.action)
    }

    @Test
    fun `landscape patch and legacy portrait patch remain independent across export and undo`() = runBlocking<Unit> {
        val landscape = preview(layout(8, """"landscape":{"presentation":"expanded"}"""))
        assertThat(store.apply(landscape)).isInstanceOf(ConfigurationWriteResult.Applied::class.java)
        val portrait = preview(layout(6, """"presentation":"minimal""""))
        assertThat(store.apply(portrait)).isInstanceOf(ConfigurationWriteResult.Applied::class.java)
        val exported = store.export().decodeToString()
        assertThat(exported).contains(
            """"version": 8""", """"presentation": "minimal"""", """"landscape": {""", """"presentation": "expanded"""",
        )

        val before = file.data.first()
        val reset = preview(layout(8, """"landscape":null"""))
        val applied = store.apply(reset) as ConfigurationWriteResult.Applied
        assertThat(store.export().decodeToString()).contains(""""presentation": "minimal"""").doesNotContain("landscape")
        assertThat(store.apply(reset)).isEqualTo(ConfigurationWriteResult.Stale)
        assertThat(store.undo(applied.undo)).isInstanceOf(ConfigurationWriteResult.Restored::class.java)
        assertThat(file.data.first()).isEqualTo(before)
    }

    @Test
    fun `mixed orientation patch is atomic when landscape is malformed`() = runBlocking<Unit> {
        val valid = preview(layout(8, """"presentation":"minimal","landscape":{"presentation":"expanded"}"""))
        assertThat(store.apply(valid)).isInstanceOf(ConfigurationWriteResult.Applied::class.java)
        val before = file.data.first()
        val invalid = layout(8, """"presentation":"expanded","landscape":{"presentation":"future"}""")
        assertThat(store.preview(invalid.byteInputStream())).isEqualTo(ConfigurationPreviewResult.Invalid)
        assertThat(file.data.first()).isEqualTo(before)
    }

    @Test
    fun `legacy version cannot opt into a landscape patch`() = runBlocking<Unit> {
        val input = layout(6, """"landscape":{"presentation":"expanded"}""")
        assertThat(store.preview(input.byteInputStream())).isEqualTo(ConfigurationPreviewResult.Invalid)
    }

    @Test
    fun `complete shared gesture must be reachable within one variant`() = runBlocking<Unit> {
        val source = UiGestureTarget.component("now:cover")
        val animated = UiGestureTarget.component("now:play_pause")
        val binding = UiGestureBinding(
            UiGestureSlot(source, UiGesture.builtIn(UiBuiltInGesture.SWIPE_UP)),
            UiGestureAction(UiGestureActionId.NEXT_TRACK),
            listOf(UiGestureMotionPreset.SCALE.timeline(animated)),
        )
        val profile = UiGestureProfile(surfaces = mapOf(UiSurface.NOW_PLAYING to UiSurfaceGestures(listOf(binding))))
        val gestures = writeUnit(UiGestureProfile.serializer(), profile)
        val portrait = """"canvases":{"now_playing":{"items":[],"hiddenStock":["now:cover"]}}"""
        val valid = preview(layout(8, """$portrait,"gestures":$gestures,"landscape":{"presentation":"expanded"}"""))
        assertThat(store.apply(valid)).isInstanceOf(ConfigurationWriteResult.Applied::class.java)
        assertThat(store.export().decodeToString()).contains(""""timelines"""")
        val before = file.data.first()

        val split = """"landscape":{"canvases":{"now_playing":{"items":[],"hiddenStock":["now:play_pause"]}}}"""
        assertThat(store.preview(layout(8, split).byteInputStream())).isEqualTo(ConfigurationPreviewResult.Invalid)
        assertThat(file.data.first()).isEqualTo(before)
    }

    @Test
    fun `a portrait replacement cannot leave a displaced landscape stock action unavailable`() = runBlocking<Unit> {
        val stock = UiGestureSlot(UiGestureTarget.component("now:cover"), UiGesture.builtIn(UiBuiltInGesture.SWIPE_LEFT))
        val binding = UiGestureBinding(
            stock.copy(target = UiGestureTarget.component("now:play_pause")),
            UiGestureAction(UiGestureActionId.NEXT_TRACK),
        )
        val profile = UiGestureProfile(surfaces = mapOf(UiSurface.NOW_PLAYING to
            UiSurfaceGestures(listOf(binding), setOf(stock))))
        val gestures = writeUnit(UiGestureProfile.serializer(), profile)
        val landscape = """"landscape":{"canvases":{"now_playing":{"items":[],"hiddenStock":["now:play_pause"]}}}"""
        assertThat(store.preview(layout(8, """"gestures":$gestures,$landscape""").byteInputStream()))
            .isEqualTo(ConfigurationPreviewResult.Invalid)
        assertThat(file.data.first().asMap()).isEmpty()
    }

    private suspend fun preview(json: String): ConfigurationPreview {
        val result = store.preview(json.byteInputStream())
        assertThat(result).isInstanceOf(ConfigurationPreviewResult.Ready::class.java)
        return (result as ConfigurationPreviewResult.Ready).preview
    }

    private fun layout(version: Int, fields: String): String =
        """{"version":$version,"appearance":{"builtInOverrides":{"system":{$fields}}}}"""
}

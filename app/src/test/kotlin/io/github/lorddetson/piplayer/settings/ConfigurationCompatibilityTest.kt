package io.github.lorddetson.piplayer.settings

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import io.github.lorddetson.piplayer.nativelib.taglib.Id3v1WritePolicy
import io.github.lorddetson.piplayer.settings.configuration.ConfigurationLocale
import io.github.lorddetson.piplayer.settings.configuration.ConfigurationPreviewResult
import io.github.lorddetson.piplayer.settings.configuration.ConfigurationStore
import io.github.lorddetson.piplayer.settings.configuration.ConfigurationWriteResult
import io.github.lorddetson.piplayer.settings.configuration.ListPatch
import io.github.lorddetson.piplayer.settings.configuration.SleepTimerPatch
import io.github.lorddetson.piplayer.settings.configuration.TagWritingPatch
import io.github.lorddetson.piplayer.settings.configuration.generalConfiguration
import io.github.lorddetson.piplayer.settings.librarytabs.CustomTabsSettings
import io.github.lorddetson.piplayer.tagging.write.TagCoverPreset
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class ConfigurationCompatibilityTest {
    private val deviceOnly = stringPreferencesKey("local_compatibility_test_choice")

    @Test
    fun `standalone theme versions preserve their appearance on clean and customized profiles`() = runBlocking<Unit> {
        for (customized in listOf(false, true)) {
            for ((index, fields) in historicalThemes.withIndex()) {
                val version = index + 1
                val file = MemoryDataStore()
                val appearance = AppearanceSettings(file)
                if (customized) {
                    appearance.setNowPlayingLayout(NowPlayingLayout.EXPANDED)
                    file.edit {
                        it[deviceOnly] = "keep"
                        UiCanvasSettings.store(it, "system", UiThemeCanvases(
                            mapOf(UiSurface.NOW_PLAYING to UiCanvasLayout(listOf(
                                UiCanvasItem("now:cover", UiCanvasBounds(100, 100, 300, 300)),
                            ))),
                            localGestures,
                        ))
                    }
                }
                val before = file.data.first()
                val json = """{"version":$version,"name":"Historical $version","base":"dark",$fields}"""
                val read = ThemePackageCodec.decode(json.byteInputStream())
                assertThat(read).describedAs("Standalone version %s", version).isInstanceOf(ThemePackageRead.Loaded::class.java)
                val theme = (read as ThemePackageRead.Loaded).theme
                val applied = appearance.applyCustomTheme(
                    CustomTheme(theme.name, theme.base, theme.palette), theme.layout, theme.panel, theme.player,
                    theme.miniPlayer, theme.navigation, theme.canvases,
                )
                assertThat(applied).describedAs("Standalone version %s, customized %s", version, customized)
                    .isInstanceOf(ThemeApplyResult.Applied::class.java)
                val effective = appearance.exportThemePackage(ThemeMode::stored)
                assertThat(effective.name).isEqualTo("Historical $version")
                assertThat(effective.base).isEqualTo(ThemeMode.DARK)
                assertThat(effective.layout).isEqualTo(
                    if (customized || version == 1) NowPlayingLayout.EXPANDED else NowPlayingLayout.STANDARD,
                )
                assertThat(file.data.first()[deviceOnly]).isEqualTo(before[deviceOnly])
                assertThat(UiCanvasSettings.savedLayouts(file.data.first(), "system"))
                    .isEqualTo(UiCanvasSettings.savedLayouts(before, "system"))
                assertHistoricalAppearance(version, customized, effective)
            }
        }
    }

    @Test
    fun `full configuration versions apply portable values and preserve omitted preferences`() = runBlocking<Unit> {
        for (customized in listOf(false, true)) {
            for ((index, fields) in historicalConfigurations.withIndex()) {
                val version = index + 1
                val file = MemoryDataStore()
                val locale = HistoricalLocale(if (customized) "en-GB,fr-CA" else "")
                val originalLocale = locale.read()
                val store = ConfigurationStore(file, locale, { "installation" })
                if (customized) {
                    file.edit {
                        it[deviceOnly] = "keep"
                        it[AppearanceSettings.MOOD_BACKGROUND] = true
                        it[ListSorts.FOLDERS_MODE] = "levels"
                        it[AppearanceSettings.themeLayoutKey("dark")] = "expanded"
                    }
                }
                val before = file.data.first()
                val json = """{"version":$version,$fields}"""
                val result = store.preview(json.byteInputStream())
                assertThat(result).describedAs("Full configuration version %s", version)
                    .isInstanceOf(ConfigurationPreviewResult.Ready::class.java)
                assertThat(file.data.first()).isEqualTo(before)
                assertThat(locale.read()).isEqualTo(originalLocale)
                val applied = store.apply((result as ConfigurationPreviewResult.Ready).preview) as ConfigurationWriteResult.Applied
                val after = file.data.first()
                assertThat(after[HiddenFiles.SHOW_RECORDINGS]).isTrue()
                assertThat(after[deviceOnly]).isEqualTo(before[deviceOnly])
                assertThat(locale.read()).isEqualTo(if (version == 1) "ru" else originalLocale)
                assertThat(after[AppearanceSettings.MOOD_BACKGROUND])
                    .isEqualTo(if (version == 1) false else before[AppearanceSettings.MOOD_BACKGROUND])
                assertThat(after[ListSorts.FOLDERS_MODE]).isEqualTo(if (version == 3) "tree" else before[ListSorts.FOLDERS_MODE])
                assertThat(after[AppearanceSettings.themeLayoutKey("dark")])
                    .isEqualTo(if (version == 1) null else before[AppearanceSettings.themeLayoutKey("dark")])
                if (version == 1) {
                    val general = generalConfiguration(after)
                    assertThat(general.library.showSystemSounds).isTrue()
                    assertThat(general.library.minLengthSeconds).isEqualTo(30)
                    assertThat(general.library.legacyEncodingId).isEqualTo("windows-1251")
                    assertThat(general.library.lists.getValue(ListName.SONGS)).isEqualTo(ListPatch("artist", true, true))
                    assertThat(general.tagWriting).isEqualTo(TagWritingPatch(Id3v1WritePolicy.REMOVE, TagCoverPreset.CAR_STEREO))
                    assertThat(general.sleepTimer).isEqualTo(SleepTimerPatch(hours = 1, minutes = 8, finishTrack = true))
                    val appearance = AppearanceSettings(file).read()
                    assertThat(AppearanceSettings.builtInTheme(after)).isEqualTo(ThemeMode.DARK)
                    assertThat(appearance.theme).isEqualTo(ThemeMode.GRAPHITE)
                    assertThat(appearance.nowPlayingLayout).isEqualTo(NowPlayingLayout.EXPANDED)
                    assertThat(appearance.customTheme).isEqualTo(CustomTheme(
                        "Historical active", ThemeMode.GRAPHITE,
                        ThemePalette(accentRgb = 66051, backgroundRgb = 658188, textRgb = 16777215, automaticText = false),
                        ThemeFontSelection.BuiltIn("pt_serif"), activeTheme,
                    ))
                    val activeLayout = UiCanvasSettings.savedLayouts(after, activeTheme)
                    assertThat(activeLayout.panels.getValue(UiSurface.NOW_PLAYING).items.single().id).isEqualTo("now:cover")
                    assertThat(activeLayout.gestures.surfaces.getValue(UiSurface.NOW_PLAYING).bindings.single().action.id)
                        .isEqualTo(UiGestureActionId.NEXT_TRACK)
                    assertThat(UiCanvasSettings.savedLayouts(after, dormantTheme).panels.getValue(UiSurface.MINI_PLAYER)
                        .items.single().id).isEqualTo("mini:track_info")
                }
                if (version == 2) assertThat(CustomTabsSettings.definitionsOf(after).getValue(legacyTab).name).isEqualTo("Bach")
                assertThat(store.undo(applied.undo)).isInstanceOf(ConfigurationWriteResult.Restored::class.java)
                assertThat(file.data.first()).isEqualTo(before)
                assertThat(locale.read()).isEqualTo(originalLocale)
            }
        }
    }

    private fun assertHistoricalAppearance(version: Int, customized: Boolean, theme: ThemePackage) {
        val canvases = theme.canvases ?: UiThemeCanvases()
        if (version < 10) assertThat(canvases.gestures.isEmpty).isTrue()
        if (version < 6) {
            val items = canvases.panels[UiSurface.NOW_PLAYING]?.items.orEmpty()
            assertThat(items.map(UiCanvasItem::id)).containsExactlyElementsOf(if (customized) listOf("now:cover") else emptyList())
        }
        when (version) {
            1 -> assertThat(theme.palette.backgroundRgb).isEqualTo(12345)
            2 -> assertThat(theme.panel!!.tabs.visible.first()).isEqualTo("albums")
            3 -> assertThat(theme.player!!.rowOf(NowPlayingElement.QUEUE)).isEqualTo(NowPlayingRow.CONTROLS)
            4 -> assertThat(theme.miniPlayer!!.progressAtBottom).isTrue()
            5 -> assertThat(theme.navigation!!.visible.map(BottomDestination::id)).containsExactly("search", "library")
            6 -> {
                val player = canvases.panels.getValue(UiSurface.NOW_PLAYING)
                assertThat(player.hiddenStock).isNull()
                assertThat(player.items.map(UiCanvasItem::id)).containsExactly("now:track_info", "now:format")
                assertThat(canvases.panels.getValue(UiSurface.MINI_PLAYER).items.single().id).isEqualTo("mini:track_info")
            }
            7 -> assertThat(canvases.panels.getValue(UiSurface.NOW_PLAYING).hiddenStock).containsExactly("now:format")
            8 -> {
                val player = canvases.panels.getValue(UiSurface.NOW_PLAYING)
                assertThat(player.placement).isEqualTo(UiPlacementMode.PUSH)
                assertThat(player.snapping).isFalse()
                assertThat(player.groups).containsExactly(setOf("now:cover", "now:track_info"))
                assertThat(player.items.last().style.textAlignment).isEqualTo(UiTextAlignment.CENTER)
            }
            9 -> assertThat(canvases.panels.getValue(UiSurface.LIBRARY_WORKSPACE).items.single().style.tabDirection)
                .isEqualTo(UiTabDirection.VERTICAL)
            10 -> {
                val gestures = canvases.gestures.surfaces.getValue(UiSurface.NOW_PLAYING)
                val binding = gestures.bindings.single()
                assertThat(binding.action.id).isEqualTo(UiGestureActionId.NEXT_TRACK)
                assertThat(binding.slot.gesture.builtIn).isEqualTo(UiBuiltInGesture.CIRCLE_CLOCKWISE)
                assertThat(binding.timelines.single().at(1f).rotation).isEqualTo(8f)
                assertThat(gestures.unbound.single().gesture.builtIn).isEqualTo(UiBuiltInGesture.SWIPE_LEFT)
            }
        }
    }

    private val localGestures = UiGestureProfile(surfaces = mapOf(UiSurface.NOW_PLAYING to UiSurfaceGestures(
        bindings = listOf(UiGestureBinding(
            UiGestureSlot(UiGestureTarget.component("now:cover"), UiGesture.builtIn(UiBuiltInGesture.SWIPE_UP)),
            UiGestureAction(UiGestureActionId.VOLUME_UP),
        )),
    )))

    private companion object {
        // Released JSON shapes, independent of the current writers.
        val historicalThemes = listOf(
            """"layout":"expanded","palette":{"backgroundRgb":12345}""",
            """"panel":{"tabOrder":"albums,songs,artists,playlists,genres,folders","hiddenTabs":"artists","buttonOrder":"settings,search,sort","hiddenButtons":"sort"}""",
            """"player":{"top":"identify,favorite,more","content":"track_info,cover,format,seek","controls":"shuffle,previous,queue,play_pause,next,repeat","extras":"timer,stop_after,equalizer","hidden":"cover,shuffle"}""",
            """"miniPlayer":{"order":"play_pause,cover,track_info","hidden":"track_info,progress","progress":"bottom"}""",
            """"navigation":{"order":"search,library,fix","hidden":"fix"}""",
            """"canvases":{"panels":{"NOW_PLAYING":{"items":[
                {"id":"now:track_info","bounds":{"x":0,"y":0,"width":400,"height":120}},
                {"id":"now:format","bounds":{"x":0,"y":120,"width":400,"height":80}}]},
                "MINI_PLAYER":{"items":[{"id":"mini:track_info","bounds":{"x":180,"y":0,"width":600,"height":150}}]}}}""",
            """"canvases":{"panels":{"NOW_PLAYING":{"items":[
                {"id":"now:cover","bounds":{"x":50,"y":50,"width":400,"height":400}}],"hiddenStock":["now:format"]}}}""",
            """"canvases":{"panels":{"NOW_PLAYING":{"items":[
                {"id":"now:cover","bounds":{"x":0,"y":0,"width":400,"height":400}},
                {"id":"now:track_info","bounds":{"x":0,"y":400,"width":400,"height":120},"style":{"textAlignment":"CENTER"}}],
                "hiddenStock":[],"groups":[["now:cover","now:track_info"]],"snapping":false,"placement":"PUSH"}}}""",
            """"canvases":{"panels":{"LIBRARY_WORKSPACE":{"items":[
                {"id":"workspace:tabs","bounds":{"x":30,"y":150,"width":300,"height":750},"style":{"tabDirection":"VERTICAL"}}],
                "hiddenStock":[]}}}""",
            """"canvases":{"gestures":{"surfaces":{"NOW_PLAYING":{
                "bindings":[{"slot":{"target":{"members":["now:cover"]},"gesture":{"builtIn":"CIRCLE_CLOCKWISE"}},
                "action":{"id":"NEXT_TRACK"},"timelines":[{"target":{"members":["now:cover"]},
                "keyframes":[{"progress":0.0},{"progress":1.0,"transform":{"rotation":8.0}}]}]}],
                "unbound":[{"target":{"members":["now:cover"]},"gesture":{"builtIn":"SWIPE_LEFT"}}]}}}}""",
        )
        const val activeTheme = "00000000-0000-4000-8000-000000000001"
        const val dormantTheme = "00000000-0000-4000-8000-000000000002"
        const val legacyTab = "custom-00000000-0000-4000-8000-000000000001"
        val historicalConfigurations = listOf(
            """"language":"ru","library":{"showSystemSounds":true,"showRecordings":true,"minLengthSeconds":30,
                "legacyEncodingId":"windows-1251","lists":{"songs":{"field":"artist","reversed":true,"grid":true}}},
                "tagWriting":{"id3v1":"remove","cover":"car_stereo"},"sleepTimer":{"hours":1,"minutes":8,"finishTrack":true},
                "appearance":{"builtInTheme":"dark","activeTheme":"$activeTheme","nowPlayingMoodBackground":false,
                "builtInOverrides":{"dark":{"presentation":null}},"savedThemes":{
                "$activeTheme":{"name":"Historical active","base":"graphite","font":"pt_serif","palette":{
                    "accentRgb":66051,"backgroundRgb":658188,"textRgb":16777215,"automaticText":false},
                    "layout":{"presentation":"expanded","canvases":{"now_playing":{"items":[
                    {"id":"now:cover","bounds":{"x":30,"y":50,"width":400,"height":400}}],"hiddenStock":[]}},
                    "gestures":{"surfaces":{"NOW_PLAYING":{"bindings":[
                    {"slot":{"target":{"members":["now:cover"]},"gesture":{"builtIn":"CIRCLE_CLOCKWISE"}},
                    "action":{"id":"NEXT_TRACK"}}],"unbound":[{"target":{"members":["now:cover"]},
                    "gesture":{"builtIn":"SWIPE_LEFT"}}]}}}}},
                "$dormantTheme":{"name":"Historical dormant","base":"light","layout":{
                    "canvases":{"mini_player":{"items":[{"id":"mini:track_info",
                    "bounds":{"x":0,"y":0,"width":600,"height":150}}]}}}}}}""",
            """"library":{"showRecordings":true,"customTabs":{"$legacyTab":{
                "name":"Bach","source":{"type":"rules","match":"any","rules":[{"field":"composer","comparison":"contains","text":"Bach"}]}
            }}}""",
            """"library":{"showRecordings":true,"foldersMode":"tree"}""",
        )
    }

    private class HistoricalLocale(private var value: String?) : ConfigurationLocale {
        override val backend = "platform"
        override fun read() = value
        override fun write(value: String?): Boolean {
            this.value = value
            return true
        }
    }
}

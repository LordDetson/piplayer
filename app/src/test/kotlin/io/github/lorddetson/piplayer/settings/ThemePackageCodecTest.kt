package io.github.lorddetson.piplayer.settings

import io.github.lorddetson.piplayer.settings.librarytabs.LibraryButtonLayout
import io.github.lorddetson.piplayer.settings.librarytabs.LibraryPanelLayout
import io.github.lorddetson.piplayer.settings.librarytabs.BuiltInLibraryTab
import io.github.lorddetson.piplayer.settings.librarytabs.LibraryTabLayout
import java.io.IOException
import java.io.InputStream
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatIllegalArgumentException
import org.junit.jupiter.api.Test

class ThemePackageCodecTest {
    @Test
    fun `version eleven accepts shapes and library row options without a canvas`() {
        val result = decode(
            """{"version":11,"name":"Example","base":"system",
                "shapes":{"surface":"square","artwork":"circle"},
                "libraryRows":{"hidden":["artwork","year"]}}""",
        )
        assertThat(result).isInstanceOf(ThemePackageRead.Loaded::class.java)
    }

    @Test
    fun `version eleven validates every supplied visual option`() {
        val header = """{"version":11,"name":"Example","base":"system"}""".dropLast(1)
        for (fields in listOf(
            """"shapes":{"surface":"circle"}""",
            """"shapes":{"artwork":true}""",
            """"shapes":{"unknown":"square"}""",
            """"libraryRows":{"hidden":["title"]}""",
            """"libraryRows":{"hidden":["artist","artist"]}""",
            """"libraryRows":{"hidden":"year"}""",
            """"libraryRows":null""",
            """"shapes":{"artwork":"square","artwork":"circle"}""",
        )) {
            assertThat(decode("$header,$fields}")).describedAs(fields).isEqualTo(ThemePackageRead.Invalid)
        }
        assertThat(decode("$header}")).isInstanceOf(ThemePackageRead.Loaded::class.java)
        assertThat(decode(document.withField(""""shapes":{"surface":"square"}""")))
            .isEqualTo(ThemePackageRead.Invalid)
    }

    @Test
    fun `version eleven canvases may omit gestures or carry a valid nonempty profile`() {
        val prefix = """{"version":11,"name":"Example","base":"system","shapes":{"artwork":"rounded"}"""
        val panels = """"panels":{"NOW_PLAYING":{"items":[]}}"""
        val layoutOnly = "$prefix,\"canvases\":{$panels}}"
        assertThat(decode(layoutOnly)).isInstanceOf(ThemePackageRead.Loaded::class.java)
        assertThat(decode("$prefix,\"canvases\":{$panels,\"gestures\":{}}}")).isEqualTo(ThemePackageRead.Invalid)
        assertThat(decode("$prefix,\"canvases\":{$panels,\"gestures\":null}}")).isEqualTo(ThemePackageRead.Invalid)

        val target = UiGestureTarget.component("now:cover")
        val binding = UiGestureBinding(
            UiGestureSlot(target, UiGesture.builtIn(UiBuiltInGesture.SWIPE_LEFT)),
            UiGestureAction(UiGestureActionId.NEXT_TRACK),
        )
        val gestures = UiGestureProfile().editSurface(UiSurface.NOW_PLAYING, UiSurfaceGestures(listOf(binding)))
        val theme = ThemePackage("Example", ThemeMode.SYSTEM, canvases = UiThemeCanvases(gestures = gestures))
        val versionTen = ThemePackageCodec.encode(theme).decodeToString()
        val versionEleven = versionTen.replace("\"version\":10", "\"version\":11,\"shapes\":{\"artwork\":\"rounded\"}")
        assertThat((decode(versionEleven) as ThemePackageRead.Loaded).theme.canvases?.gestures).isEqualTo(gestures)
    }

    @Test
    fun `standalone package projects dynamic tabs and restores a displaced stock action`() {
        val custom = "custom-ecba143b-16d4-47d5-85d4-f27c6f9042de"
        val component = "tab:$custom"
        val songs = "tab:songs"
        val stock = UiGestureSlot(UiGestureTarget.component(songs), UiGesture.builtIn(UiBuiltInGesture.TAP))
        val context = UiGestureSlot(UiGestureTarget.component(songs), UiGesture.builtIn(UiBuiltInGesture.LONG_PRESS))
        val replacement = UiGestureBinding(
            UiGestureSlot(UiGestureTarget.component(component), UiGesture.builtIn(UiBuiltInGesture.SWIPE_UP)),
            UiGestureAction(UiGestureActionId.STOCK_CLICK, targetId = songs),
        )
        val secondReplacement = UiGestureBinding(stock, UiGestureAction(UiGestureActionId.CONTEXT_MENU, targetId = songs))
        val theme = ThemePackage("Example", ThemeMode.SYSTEM,
            panel = LibraryPanelLayout(LibraryTabLayout(listOf(custom) + BuiltInLibraryTab.ids, BuiltInLibraryTab.ids.toSet())),
            canvases = UiThemeCanvases(
                panels = mapOf(UiSurface.LIBRARY to UiCanvasLayout(emptyList(), hiddenStock = emptySet(),
                    labelDisplays = mapOf(component to UiLabelDisplay.TEXT_ONLY))),
                gestures = UiGestureProfile().editSurface(UiSurface.LIBRARY,
                    UiSurfaceGestures(listOf(replacement, secondReplacement), setOf(context))),
            ),
        )

        val bytes = ThemePackageCodec.encode(theme)
        assertThat(bytes.decodeToString()).doesNotContain(custom)
        val decoded = ThemePackageCodec.decode(bytes.inputStream()) as ThemePackageRead.Loaded
        assertThat(decoded.theme.panel?.tabs?.visible).containsExactly("songs")
        assertThat(decoded.theme.canvases?.gestures?.surfaces?.get(UiSurface.LIBRARY)).isNull()
    }

    @Test
    fun `projection of a floating custom-only tab retains the floating stock layout`() {
        val custom = "tab:custom-ecba143b-16d4-47d5-85d4-f27c6f9042de"
        val tab = UiCanvasItem(custom, UiCanvasBounds(0, 0, 300, 400))
        val toolbar = UiCanvasItem("library:search", UiCanvasBounds(400, 0, 200, 400))
        val canvas = UiCanvasLayout(listOf(tab, toolbar))
        val theme = ThemePackage("Example", ThemeMode.SYSTEM,
            canvases = UiThemeCanvases(mapOf(UiSurface.LIBRARY to canvas)),
        )

        val decoded = ThemePackageCodec.decode(ThemePackageCodec.encode(theme).inputStream()) as ThemePackageRead.Loaded
        val layout = requireNotNull(decoded.theme.canvases?.panels?.get(UiSurface.LIBRARY))
        assertThat(layout.hiddenStock).isNull()
        assertThat(layout.items).containsExactly(UiCanvasItem("tab:songs", tab.bounds), toolbar)
    }

    @Test
    fun `a version one file uses stable ids and parses Unicode names and optional overrides`() {
        val expected = ThemePackage(
            name = "Ночная тема",
            base = ThemeMode.GRAPHITE,
            palette = ThemePalette(accentRgb = 0xFFFFFF, backgroundRgb = 0, textRgb = 7, automaticText = false),
            layout = NowPlayingLayout.EXPANDED,
        )

        val encoded = ThemePackageCodec.encode(expected)
        assertThat(encoded.decodeToString()).contains("\"version\":1", "\"graphite\"", "\"expanded\"")
        assertThat(ThemePackageCodec.decode(encoded.inputStream())).isEqualTo(ThemePackageRead.Loaded(expected))
        assertThat(decode("""{"version":1,"name":"Ночная тема","base":"graphite","layout":"expanded",
            "palette":{"accentRgb":16777215,"backgroundRgb":0,"textRgb":7,"automaticText":false}}"""))
            .isEqualTo(ThemePackageRead.Loaded(expected))

        val punctuation = expected.copy(name = "Mix [42] {Demo} \"Night\"")
        assertThat(ThemePackageCodec.decode(ThemePackageCodec.encode(punctuation).inputStream()))
            .isEqualTo(ThemePackageRead.Loaded(punctuation))
    }

    @Test
    fun `a missing palette and layout inherit the local choices`() {
        assertThat(decode(document)).isEqualTo(ThemePackageRead.Loaded(ThemePackage("Example", ThemeMode.SYSTEM)))
    }

    @Test
    fun `known fields and stable identifiers are required`() {
        for (json in listOf(
            document.replace("\"system\"", "\"future_base\""),
            document.withField(""""layout":"custom_code""""),
            document.withField(""""script":"external.js""""),
            document.withField(""""palette":{"badRole":123}"""),
            document.withField(""""palette":{"accentRgb":-1}"""),
            document.withField(""""palette":{"textRgb":16777216}"""),
            document.replace("Example", " "),
            document.replace("Example", "\\u0000"),
            document.replace("Example", "x".repeat(81)),
        )) {
            assertThat(decode(json)).describedAs(json).isEqualTo(ThemePackageRead.Invalid)
        }
    }

    @Test
    fun `palette expects unquoted numbers and booleans and no nested structures`() {
        assertThat(decode(document.withField(""""palette":{"accentRgb":"123"}""")))
            .isEqualTo(ThemePackageRead.Invalid)
        assertThat(decode(document.withField(""""palette":{"automaticText":"false"}""")))
            .isEqualTo(ThemePackageRead.Invalid)
        assertThat(decode(document.withField(""""palette":{"accentRgb":{"value":123}}""")))
            .isEqualTo(ThemePackageRead.Invalid)
        val nestedArrays = "[".repeat(2048) + "0" + "]".repeat(2048)
        assertThat(decode(document.withField("\"palette\":$nestedArrays"))).isEqualTo(ThemePackageRead.Invalid)
    }

    @Test
    fun `future versions are distinguished from invalid schema markers`() {
        assertThat(decode(document.replace(":1,", ":12,"))).isEqualTo(ThemePackageRead.UnsupportedVersion)
        assertThat(decode(document.replace(":1,", ":6,"))).isEqualTo(ThemePackageRead.Invalid)
        assertThat(decode(document.replace(":1,", ":\"1\","))).isEqualTo(ThemePackageRead.Invalid)
        assertThat(decode(document.replace("\"version\":1,", ""))).isEqualTo(ThemePackageRead.Invalid)
    }

    @Test
    fun `workspace cannot hide the last gesture for a reassigned library menu in an import`() {
        val source = UiGestureSlot(UiGestureTarget.component("tab:songs"), UiGesture.builtIn(UiBuiltInGesture.LONG_PRESS))
        val original = UiGestureAction(UiGestureActionId.CONTEXT_MENU, targetId = "tab:songs")
        val replacement = UiGestureSlot(UiGestureTarget.component("tab:artists"), UiGesture.builtIn(UiBuiltInGesture.SWIPE_UP))
        val workspace = UiCanvasLayout(emptyList(), hiddenStock = setOf("workspace:tabs"))
        fun importWith(
            alternative: UiGestureSlot,
            assign: Boolean,
            childLayout: UiCanvasLayout? = null,
            legacyPanel: LibraryPanelLayout? = null,
        ): ThemePackageRead {
            val bindings = if (assign) UiSurfaceGestures().assign(UiGestureBinding(source, UiGestureAction(UiGestureActionId.VOLUME_UP)))
                else UiSurfaceGestures().unbind(source)
            val gestures = UiGestureProfile().editSurface(UiSurface.LIBRARY,
                bindings.assign(UiGestureBinding(alternative, original)))
            val panels = buildMap {
                put(UiSurface.LIBRARY_WORKSPACE, workspace)
                childLayout?.let { put(UiSurface.LIBRARY, it) }
            }
            val theme = ThemePackage("Workspace", ThemeMode.SYSTEM, panel = legacyPanel,
                canvases = UiThemeCanvases(panels, gestures))
            return ThemePackageCodec.decode(ThemePackageCodec.encode(theme).inputStream())
        }

        assertThat(importWith(replacement, assign = false)).isEqualTo(ThemePackageRead.Invalid)
        assertThat(importWith(replacement, assign = true)).isEqualTo(ThemePackageRead.Invalid)
        val toolbar = replacement.copy(target = UiGestureTarget.component("library:search"))
        assertThat(importWith(toolbar, assign = false)).isInstanceOf(ThemePackageRead.Loaded::class.java)
        assertThat(importWith(toolbar, assign = false,
            childLayout = UiCanvasLayout(emptyList(), hiddenStock = setOf("library:search"))))
            .isEqualTo(ThemePackageRead.Invalid)
        val legacyHidden = LibraryPanelLayout(buttons = LibraryButtonLayout.DEFAULT.copy(hidden = setOf("search")))
        assertThat(importWith(toolbar, assign = false, legacyPanel = legacyHidden)).isEqualTo(ThemePackageRead.Invalid)
    }

    @Test
    fun `version nine transfers workspace positions and display preferences`() {
        val source = """{"version":9,"name":"Workspace","base":"system","canvases":{
            "panels":{"LIBRARY_WORKSPACE":{"items":[{"id":"workspace:tabs",
            "bounds":{"x":30,"y":150,"width":300,"height":750},"style":{"tabDirection":"VERTICAL"}}],"hiddenStock":[]},
            "LIBRARY":{"items":[{"id":"tab:songs","bounds":{"x":0,"y":0,"width":300,"height":80},
            "style":{"labelDisplay":"ICON_ONLY"}}],"hiddenStock":[]}}}}"""
        val loaded = decode(source)
        assertThat(loaded).isInstanceOf(ThemePackageRead.Loaded::class.java)
        val encoded = ThemePackageCodec.encode((loaded as ThemePackageRead.Loaded).theme)
        assertThat(encoded.decodeToString()).contains("\"version\":9", "\"VERTICAL\"", "\"ICON_ONLY\"")
        assertThat(ThemePackageCodec.decode(encoded.inputStream())).isEqualTo(loaded)
        assertThat(decode(source.replace("\"version\":9", "\"version\":8"))).isEqualTo(ThemePackageRead.Invalid)
    }

    @Test
    fun `a version five theme preserves the bottom navigation order and keeps a reachable destination`() {
        val source = """{"version":5,"name":"Mix","base":"dark","navigation":{"order":"search,library,fix","hidden":"fix"}}"""
        val loaded = decode(source)
        assertThat(loaded).isInstanceOf(ThemePackageRead.Loaded::class.java)
        val bytes = ThemePackageCodec.encode((loaded as ThemePackageRead.Loaded).theme)
        assertThat(bytes.decodeToString()).contains("\"version\":5", "search,library,fix", "\"hidden\":\"fix\"")
        assertThat(ThemePackageCodec.decode(bytes.inputStream())).isEqualTo(loaded)
        assertThat(decode(source.replace("\"hidden\":\"fix\"", "\"hidden\":\"search,library,fix\""))).isEqualTo(ThemePackageRead.Invalid)
        assertThat(decode(source.replace("search,library,fix", "search,library,library"))).isEqualTo(ThemePackageRead.Invalid)
    }

    @Test
    fun `a version four theme preserves the mini player order progress edge and hidden elements`() {
        val source = """{"version":4,"name":"Mix","base":"dark","miniPlayer":{"order":"play_pause,cover,track_info","hidden":"track_info,progress","progress":"bottom"}}"""
        val loaded = decode(source)
        assertThat(loaded).isInstanceOf(ThemePackageRead.Loaded::class.java)
        val bytes = ThemePackageCodec.encode((loaded as ThemePackageRead.Loaded).theme)
        assertThat(bytes.decodeToString()).contains("\"version\":4", "play_pause,cover,track_info", "\"progress\":\"bottom\"")
        assertThat(ThemePackageCodec.decode(bytes.inputStream())).isEqualTo(loaded)
        assertThat(decode(source.replace("play_pause,cover,track_info", "play_pause,cover,cover"))).isEqualTo(ThemePackageRead.Invalid)
        assertThat(decode(source.replace("play_pause,cover,track_info", "play_pause,progress,track_info"))).isEqualTo(ThemePackageRead.Invalid)
        assertThat(decode(source.replace("\"bottom\"", "\"side\""))).isEqualTo(ThemePackageRead.Invalid)
    }

    @Test
    fun `a version three theme preserves moved and hidden now playing elements`() {
        val source = """{"version":3,"name":"Mix","base":"dark","player":{"top":"identify,favorite,more","content":"track_info,cover,format,seek","controls":"shuffle,previous,queue,play_pause,next,repeat","extras":"timer,stop_after,equalizer","hidden":"cover,shuffle"}}"""
        val loaded = decode(source)
        assertThat(loaded).isInstanceOf(ThemePackageRead.Loaded::class.java)
        val bytes = ThemePackageCodec.encode((loaded as ThemePackageRead.Loaded).theme)
        assertThat(bytes.decodeToString()).contains("\"version\":3", "\"hidden\":\"cover,shuffle\"", "previous,queue,play_pause")
        assertThat(ThemePackageCodec.decode(bytes.inputStream())).isEqualTo(loaded)
        assertThat(decode(source.replace("track_info,cover,format,seek", "track_info,queue,cover,format,seek")))
            .isEqualTo(ThemePackageRead.Invalid)
        assertThat(decode(source.replace("previous,queue,play_pause", "previous,play_pause"))).isEqualTo(ThemePackageRead.Invalid)
    }

    @Test
    fun `a version two theme preserves the order and visibility of tabs and buttons`() {
        val source = """{"version":2,"name":"Mix","base":"dark","panel":{"tabOrder":"albums,songs,artists,playlists,genres,folders","hiddenTabs":"artists","buttonOrder":"settings,search,sort","hiddenButtons":"sort"}}"""
        val loaded = decode(source)
        assertThat(loaded).isInstanceOf(ThemePackageRead.Loaded::class.java)
        val bytes = ThemePackageCodec.encode((loaded as ThemePackageRead.Loaded).theme)
        assertThat(bytes.decodeToString()).contains("\"version\":2", "\"hiddenTabs\":\"artists\"", "\"hiddenButtons\":\"sort\"", "\"buttonOrder\":\"settings,search,sort\"")
        assertThat(ThemePackageCodec.decode(bytes.inputStream())).isEqualTo(loaded)
        assertThat(decode(source.replace("settings,search,sort", "custom,search,sort"))).isEqualTo(ThemePackageRead.Invalid)
        assertThat(decode(source.replace("\"hiddenTabs\":\"artists\"", "\"hiddenTabs\":\"albums,songs,artists,playlists,genres,folders\"")))
            .isEqualTo(ThemePackageRead.Invalid)
    }

    @Test
    fun `a truncated file trailing content and malformed UTF8 are rejected`() {
        assertThat(decode(document.dropLast(1))).isEqualTo(ThemePackageRead.Invalid)
        assertThat(decode("$document $document")).isEqualTo(ThemePackageRead.Invalid)
        val malformed = document.substringBefore("Example").encodeToByteArray() +
            byteArrayOf(0xC3.toByte(), 0x28) + document.substringAfter("Example").encodeToByteArray()
        assertThat(ThemePackageCodec.decode(malformed.inputStream())).isEqualTo(ThemePackageRead.Invalid)
    }

    @Test
    fun `size is bounded even when a provider has no advertised length`() {
        val padded = document.padEnd(ThemePackageCodec.LEGACY_MAX_BYTES, ' ')
        assertThat(decode(padded)).isInstanceOf(ThemePackageRead.Loaded::class.java)
        assertThat(decode("$padded ")).isEqualTo(ThemePackageRead.TooLarge)
        val canvas = """{"version":6,"name":"Test","base":"system","canvases":{"panels":{}}}"""
            .padEnd(ThemePackageCodec.MAX_BYTES, ' ')
        assertThat(decode(canvas)).isInstanceOf(ThemePackageRead.Loaded::class.java)
        assertThat(decode("$canvas ")).isEqualTo(ThemePackageRead.TooLarge)
    }

    @Test
    fun `a broken content stream is distinguished from an invalid package`() {
        val broken = object : InputStream() {
            override fun read(): Int = throw IOException("Source removed")
        }
        assertThat(ThemePackageCodec.decode(broken)).isEqualTo(ThemePackageRead.Unreadable)
    }

    @Test
    fun `export validates the data before writing it`() {
        assertThatIllegalArgumentException().isThrownBy {
            ThemePackageCodec.encode(ThemePackage("", ThemeMode.SYSTEM))
        }
        assertThatIllegalArgumentException().isThrownBy {
            ThemePackageCodec.encode(ThemePackage("Invalid color", ThemeMode.SYSTEM, ThemePalette(surfaceRgb = -2)))
        }
    }

    private fun decode(json: String) = ThemePackageCodec.decode(json.byteInputStream())

    private fun String.withField(field: String) = dropLast(1) + ",$field}"

    private val document = """{"version":1,"name":"Example","base":"system"}"""
}

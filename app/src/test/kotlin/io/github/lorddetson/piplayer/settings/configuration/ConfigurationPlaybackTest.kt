package io.github.lorddetson.piplayer.settings.configuration

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import io.github.lorddetson.piplayer.settings.MemoryDataStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class ConfigurationPlaybackTest {
    private val file = MemoryDataStore()
    private val locale = object : ConfigurationLocale {
        override val backend = "platform"
        override fun read(): String = "en"
        override fun write(value: String?): Boolean = error("Invalid import must never change the language")
    }
    private val store = ConfigurationStore(file, locale, { "installation" })
    private val unrelated = booleanPreferencesKey("user_device_choice")

    @Test
    fun `version six imports and exports the global lyrics offset`() = runBlocking<Unit> {
        val preview = ready("""{"version":6,"playback":{"lyricsOffsetMs":-700}}""")
        assertThat(preview.changes.map { it.path }).containsExactly("playback.lyricsOffsetMs")
        assertThat(store.apply(preview)).isInstanceOf(ConfigurationWriteResult.Applied::class.java)

        val exported = parseObject(store.export().decodeToString())
        assertThat(exported["version"]).isEqualTo(parseObject("""{"version":8}""")["version"])
        assertThat(exported.getValue("playback").jsonObject["lyricsOffsetMs"])
            .isEqualTo(parseObject("""{"lyricsOffsetMs":-700}""")["lyricsOffsetMs"])
    }

    @Test
    fun `omitted lyrics offsets preserve the setting and explicit zero resets it`() = runBlocking<Unit> {
        assertThat(store.apply(ready("""{"version":6,"playback":{"lyricsOffsetMs":10000}}""")))
            .isInstanceOf(ConfigurationWriteResult.Applied::class.java)
        val offset = parseObject("""{"lyricsOffsetMs":10000}""")["lyricsOffsetMs"]
        for (version in 1..6) {
            val seconds = if (version % 2 == 0) 15 else 5
            val patch = ready("""{"version":$version,"library":{"minLengthSeconds":$seconds}}""")
            assertThat(patch.changes.map { it.path }).containsExactly("library.minLengthSeconds")
            assertThat(store.apply(patch)).isInstanceOf(ConfigurationWriteResult.Applied::class.java)
            val exported = parseObject(store.export().decodeToString())
            assertThat(exported.getValue("playback").jsonObject["lyricsOffsetMs"]).isEqualTo(offset)
        }

        val saved = file.data.first()
        val reset = store.apply(ready("""{"version":6,"playback":{"lyricsOffsetMs":0}}""")) as ConfigurationWriteResult.Applied
        val exported = parseObject(store.export().decodeToString())
        assertThat(exported.getValue("playback").jsonObject["lyricsOffsetMs"])
            .isEqualTo(parseObject("""{"lyricsOffsetMs":0}""")["lyricsOffsetMs"])
        assertThat(store.undo(reset.undo)).isInstanceOf(ConfigurationWriteResult.Restored::class.java)
        assertThat(file.data.first()).isEqualTo(saved)
    }

    @Test
    fun `invalid or device-local lyrics offsets reject the whole configuration`() = runBlocking<Unit> {
        val before = file.data.first()
        val invalid = listOf("10001", "-10001", "99", "100.0", "null", "\"100\"")
        for (offset in invalid) {
            val document = """{"version":6,"language":"ru","library":{"showRecordings":true},"playback":{"lyricsOffsetMs":$offset}}"""
            assertThat(store.preview(document.byteInputStream())).describedAs(offset).isEqualTo(ConfigurationPreviewResult.Invalid)
        }
        for (field in listOf("trackLyricsOffsets", "routeLyricsOffsets")) {
            val document = """{"version":6,"library":{"showRecordings":true},"playback":{"$field":100}}"""
            assertThat(store.preview(document.byteInputStream())).describedAs(field).isEqualTo(ConfigurationPreviewResult.Invalid)
        }
        val old = """{"version":5,"playback":{"lyricsOffsetMs":100}}"""
        assertThat(store.preview(old.byteInputStream())).isEqualTo(ConfigurationPreviewResult.Invalid)
        assertThat(file.data.first()).isEqualTo(before)
        assertThat(locale.read()).isEqualTo("en")
    }

    @Test
    fun `playback and appearance preview without writes and apply and undo together`() = runBlocking<Unit> {
        file.edit { it[unrelated] = true }
        val before = file.data.first()
        val preview = ready(
            """{"version":4,"playback":{"speedPercent":125,"pitchSemitones":-3,"skipSilence":true},
                "appearance":{"builtInOverrides":{"system":{"libraryRows":{"hidden":["artist"]}}}}}""",
        )

        assertThat(preview.changes.filter { it.section == ConfigurationSection.PLAYBACK }.map { it.path }).containsExactlyInAnyOrder(
            "playback.speedPercent", "playback.pitchSemitones", "playback.skipSilence",
        )
        assertThat(preview.changes.map { it.path }).contains("appearance.builtInOverrides.system.libraryRows")
        assertThat(file.data.first()).isEqualTo(before)
        val applied = store.apply(preview) as ConfigurationWriteResult.Applied
        assertThat(encodePlayback()).isEqualTo(parseObject("""{"speedPercent":125,"pitchSemitones":-3,"skipSilence":true}"""))
        val appearance = parseObject(store.export().decodeToString()).getValue("appearance").jsonObject
        val system = appearance.getValue("builtInOverrides").jsonObject.getValue("system").jsonObject
        assertThat(system["libraryRows"]).isEqualTo(parseObject("""{"hidden":["artist"]}"""))
        assertThat(file.data.first()[unrelated]).isTrue()
        assertThat(store.undo(applied.undo)).isInstanceOf(ConfigurationWriteResult.Restored::class.java)
        assertThat(file.data.first()).isEqualTo(before)
    }

    @Test
    fun `old configurations and omitted version four fields preserve playback choices`() = runBlocking<Unit> {
        val playback = """{"speedPercent":155,"pitchSemitones":7,"skipSilence":true}"""
        assertThat(store.apply(ready("""{"version":4,"playback":$playback}""")))
            .isInstanceOf(ConfigurationWriteResult.Applied::class.java)

        for ((index, minimum) in listOf(0, 5, 15, 30).withIndex()) {
            val document = """{"version":${index + 1},"library":{"minLengthSeconds":$minimum}}"""
            assertThat(store.apply(ready(document))).isInstanceOf(ConfigurationWriteResult.Applied::class.java)
            assertThat(encodePlayback()).isEqualTo(parseObject(playback))
        }

        val change = ready("""{"version":4,"playback":{"skipSilence":false}}""")
        assertThat(change.changes.map { it.path }).containsExactly("playback.skipSilence")
        val applied = store.apply(change) as ConfigurationWriteResult.Applied
        assertThat(encodePlayback()).isEqualTo(parseObject("""{"speedPercent":155,"pitchSemitones":7,"skipSilence":false}"""))
        assertThat(store.undo(applied.undo)).isInstanceOf(ConfigurationWriteResult.Restored::class.java)
        assertThat(encodePlayback()).isEqualTo(parseObject(playback))
    }

    @Test
    fun `invalid playback data rejects the whole file and keeps the current settings and language`() = runBlocking<Unit> {
        file.edit { it[unrelated] = true }
        val before = file.data.first()
        val invalidOptions = listOf(
            """"speedPercent":24""",
            """"speedPercent":301""",
            """"speedPercent":1.25""",
            """"pitchSemitones":13""",
            """"pitchSemitones":-13""",
            """"skipSilence":"true"""",
            """"skipSilence":null""",
            """"skipSilence":true,"skipSilence":false""",
            """"playbackMode":"unknown"""",
        )
        for (options in invalidOptions) {
            val document = """{"version":4,"language":"ru","library":{"showRecordings":true},"playback":{$options}}"""
            assertThat(store.preview(document.byteInputStream())).describedAs(options)
                .isEqualTo(ConfigurationPreviewResult.Invalid)
            assertThat(file.data.first()).isEqualTo(before)
            assertThat(locale.read()).isEqualTo("en")
        }
        val oldWithNewField = """{"version":3,"playback":{"speedPercent":125}}"""
        assertThat(store.preview(oldWithNewField.byteInputStream())).isEqualTo(ConfigurationPreviewResult.Invalid)
    }

    private suspend fun ready(document: String): ConfigurationPreview {
        val result = store.preview(document.byteInputStream())
        assertThat(result).isInstanceOf(ConfigurationPreviewResult.Ready::class.java)
        return (result as ConfigurationPreviewResult.Ready).preview
    }

    private suspend fun encodePlayback() = JsonObject(
        parseObject(store.export().decodeToString()).getValue("playback").jsonObject
            .filterKeys { it in listOf("speedPercent", "pitchSemitones", "skipSilence") },
    )
    private fun parseObject(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject
}

package io.github.lorddetson.piplayer.settings.configuration

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import io.github.lorddetson.piplayer.settings.MemoryDataStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class ConfigurationEqualizerTest {
    private val file = MemoryDataStore()
    private val locale = object : ConfigurationLocale {
        override val backend = "platform"
        override fun read(): String = "en"
        override fun write(value: String?): Boolean = error("No language change expected")
    }
    private val store = ConfigurationStore(file, locale, { "installation" })
    private val key = stringPreferencesKey("playback_equalizer")

    @Test
    fun `version seven imports all equalizer fields as a single preview item and can undo`() = runBlocking<Unit> {
        val before = file.data.first()
        val preview = ready(document(7))
        assertThat(preview.changes.map { it.path }).containsExactly("playback.equalizer")
        assertThat(file.data.first()).isEqualTo(before)
        val applied = store.apply(preview) as ConfigurationWriteResult.Applied
        val exported = Json.parseToJsonElement(store.export().decodeToString()).jsonObject
        assertThat(exported.getValue("version").toString()).isEqualTo("8")
        val expected = Json.parseToJsonElement(EQ)
        assertThat(exported.getValue("playback").jsonObject.getValue("equalizer")).isEqualTo(expected)
        assertThat(store.undo(applied.undo)).isInstanceOf(ConfigurationWriteResult.Restored::class.java)
        assertThat(file.data.first()).isEqualTo(before)
    }

    @Test
    fun `omitting the equalizer preserves its active settings in every supported version`() = runBlocking<Unit> {
        store.apply(ready(document(7)))
        val configured = file.data.first()[key]
        assertThat(configured).isNotNull()
        for (version in 1..8) {
            val value = """{"version":$version,"library":{"showRecordings":${version % 2 == 0}}}"""
            store.apply(ready(value))
            assertThat(file.data.first()[key]).isEqualTo(configured)
        }
    }

    @Test
    fun `landscape and equalizer round trip together in a full configuration`() = runBlocking<Unit> {
        val document = """{
            "version":8,
            "appearance":{"builtInOverrides":{"system":{"landscape":{"presentation":"expanded"}}}},
            "playback":{"equalizer":$EQ}
        }"""
        val before = file.data.first()
        val applied = store.apply(ready(document)) as ConfigurationWriteResult.Applied
        val configured = file.data.first()
        val exported = store.export()
        val json = Json.parseToJsonElement(exported.decodeToString()).jsonObject
        assertThat(json.getValue("version").toString()).isEqualTo("8")
        assertThat(json.getValue("appearance").jsonObject.getValue("builtInOverrides").jsonObject
            .getValue("system").jsonObject.getValue("landscape"))
            .isEqualTo(Json.parseToJsonElement("""{"presentation":"expanded"}"""))
        assertThat(json.getValue("playback").jsonObject.getValue("equalizer")).isEqualTo(Json.parseToJsonElement(EQ))
        assertThat(store.undo(applied.undo)).isInstanceOf(ConfigurationWriteResult.Restored::class.java)
        assertThat(file.data.first()).isEqualTo(before)
        assertThat(store.apply(ready(exported.decodeToString()))).isInstanceOf(ConfigurationWriteResult.Applied::class.java)
        assertThat(file.data.first()[key]).isEqualTo(configured[key])
        assertThat(store.export().decodeToString()).isEqualTo(exported.decodeToString())
    }

    @Test
    fun `invalid equalizers other fields and old versions cannot change settings`() = runBlocking<Unit> {
        val before = file.data.first()
        val invalid = listOf(EQ.replace("1000", "100"), EQ.replace("-4.5", "\"-4.5\""), EQ.replace("1.5", "1e90"),
            EQ.replace("\"enabled\":true,", ""), EQ.replace("\"bassDb\":1.5", "\"bassDb\":1.5,\"bassDb\":2"))
        for (snapshot in invalid) {
            val input = """{"version":7,"library":{"showRecordings":true},"playback":{"equalizer":$snapshot}}"""
            assertThat(store.preview(input.byteInputStream())).describedAs(snapshot).isEqualTo(ConfigurationPreviewResult.Invalid)
            assertThat(file.data.first()).isEqualTo(before)
        }
        assertThat(store.preview(document(6).byteInputStream())).isEqualTo(ConfigurationPreviewResult.Invalid)
    }

    @Test
    fun `version seven round trips a mixed legacy Q and octave bandwidth parametric snapshot`() = runBlocking<Unit> {
        val document = """{"version":7,"playback":{"equalizer":$PARAMETRIC}}"""
        val before = file.data.first()
        val preview = ready(document)
        assertThat(preview.changes.map { it.path }).containsExactly("playback.equalizer")
        assertThat(file.data.first()).isEqualTo(before)
        val applied = store.apply(preview) as ConfigurationWriteResult.Applied
        val exported = Json.parseToJsonElement(store.export().decodeToString()).jsonObject
        assertThat(exported.getValue("playback").jsonObject.getValue("equalizer"))
            .isEqualTo(Json.parseToJsonElement(PARAMETRIC))

        val configured = file.data.first()
        val ambiguous = document.replace(""""bandwidthOctaves":1.25""", """"q":0.8,"bandwidthOctaves":1.25""")
        assertThat(store.preview(ambiguous.byteInputStream())).isEqualTo(ConfigurationPreviewResult.Invalid)
        assertThat(file.data.first()).isEqualTo(configured)
        assertThat(store.undo(applied.undo)).isInstanceOf(ConfigurationWriteResult.Restored::class.java)
        assertThat(file.data.first()).isEqualTo(before)
    }

    @Test
    fun `a newer equalizer edit makes preview and undo stale`() = runBlocking<Unit> {
        val preview = ready(document(7))
        file.edit { it[key] = EQ.replace("1.5", "2.0") }
        val newer = file.data.first()
        assertThat(store.apply(preview)).isEqualTo(ConfigurationWriteResult.Stale)
        assertThat(file.data.first()).isEqualTo(newer)
        val applied = store.apply(ready(document(7))) as ConfigurationWriteResult.Applied
        file.edit { it[key] = EQ.replace("1.5", "3.0") }
        assertThat(store.undo(applied.undo)).isEqualTo(ConfigurationWriteResult.Stale)
    }

    private suspend fun ready(value: String): ConfigurationPreview {
        val result = store.preview(value.byteInputStream())
        assertThat(result).isInstanceOf(ConfigurationPreviewResult.Ready::class.java)
        return (result as ConfigurationPreviewResult.Ready).preview
    }

    private fun document(version: Int) = """{"version":$version,"playback":{"equalizer":$EQ}}"""

    private companion object {
        const val PARAMETRIC = """{"enabled":true,"bassDb":0.0,"trebleDb":0.0,"preampDb":-4.5,"limiterEnabled":true,
            "curve":{"type":"parametric","filters":[
                {"type":"HSC","frequencyHz":1000.0,"gainDb":-4.5,"q":0.8,"enabled":false},
                {"type":"LS","frequencyHz":100.0,"gainDb":6.0,"q":0.8,"enabled":true},
                {"type":"PK","frequencyHz":12000.0,"gainDb":5.0,"bandwidthOctaves":1.25,"enabled":true}
            ]}}"""

        const val EQ = """{"enabled":true,"bassDb":1.5,"trebleDb":0.0,"preampDb":-4.5,"limiterEnabled":false,"curve":{"type":"graphicResponse","points":[{"frequencyHz":100.0,"gainDb":1.25},{"frequencyHz":1000.0,"gainDb":-3.5}]}}"""
    }
}

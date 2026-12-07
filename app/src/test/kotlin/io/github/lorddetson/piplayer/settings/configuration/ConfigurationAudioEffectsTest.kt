package io.github.lorddetson.piplayer.settings.configuration

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import io.github.lorddetson.piplayer.settings.MemoryDataStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class ConfigurationAudioEffectsTest {
    private val file = MemoryDataStore()
    private val locale = object : ConfigurationLocale {
        override val backend = "platform"
        override fun read(): String = "en"
        override fun write(value: String?): Boolean = error("The locale must remain untouched")
    }
    private val store = ConfigurationStore(file, locale, { "installation" })
    private val unrelated = booleanPreferencesKey("user_device_choice")

    @Test
    fun `audio effects round trip together with atomic preview and undo`() = runBlocking<Unit> {
        file.edit { it[unrelated] = true }
        val before = file.data.first()
        val preview = ready(document(5, EFFECTS))
        assertThat(preview.changes.map { it.path }).containsExactlyInAnyOrder(
            "playback.replayGain.mode", "playback.replayGain.preampDb", "playback.replayGain.preventClipping",
            "playback.transportFades",
        )
        assertThat(file.data.first()).isEqualTo(before)
        val applied = store.apply(preview) as ConfigurationWriteResult.Applied
        val encoded = Json.parseToJsonElement(store.export().decodeToString()).jsonObject
        assertThat(encoded.getValue("version").toString()).isEqualTo("8")
        assertThat(encoded.getValue("playback").jsonObject).containsAllEntriesOf(Json.parseToJsonElement("{$EFFECTS}").jsonObject)
        assertThat(file.data.first()[unrelated]).isTrue()
        assertThat(store.undo(applied.undo)).isInstanceOf(ConfigurationWriteResult.Restored::class.java)
        assertThat(file.data.first()).isEqualTo(before)
    }

    @Test
    fun `historical and partial files retain the audio effects other keys`() = runBlocking<Unit> {
        assertThat(store.apply(ready(document(5, EFFECTS)))).isInstanceOf(ConfigurationWriteResult.Applied::class.java)
        val configured = "\"replayGain\":{\"mode\":\"album\",\"preampDb\":-7,\"preventClipping\":false},\"transportFades\":true"
        for ((version, seconds) in listOf(5, 15, 30).withIndex()) {
            val value = """{"version":${version + 1},"library":{"minLengthSeconds":$seconds}}"""
            assertThat(store.apply(ready(value))).isInstanceOf(ConfigurationWriteResult.Applied::class.java)
            assertEffects(configured)
        }
        assertThat(store.apply(ready(document(4, """"speedPercent":123,"pitchSemitones":2,"skipSilence":true"""))))
            .isInstanceOf(ConfigurationWriteResult.Applied::class.java)
        assertEffects(configured)

        val change = ready(document(5, """"replayGain":{"preampDb":4}"""))
        assertThat(change.changes.map { it.path }).containsExactly("playback.replayGain.preampDb")
        assertThat(store.apply(change)).isInstanceOf(ConfigurationWriteResult.Applied::class.java)
        assertEffects(configured.replace("-7", "4"))
    }

    @Test
    fun `malformed mixed documents and obsolete versions cannot write audio effects`() = runBlocking<Unit> {
        file.edit { it[unrelated] = true }
        val before = file.data.first()
        for (options in listOf(
            """"replayGain":{"mode":"shuffle"}""",
            """"replayGain":{"preampDb":-13}""",
            """"replayGain":{"preampDb":13}""",
            """"replayGain":{"preampDb":1.5}""",
            """"replayGain":{"preventClipping":"false"}""",
            """"replayGain":{"mode":"track","mode":"album"}""",
            """"replayGain":null""",
            """"transportFades":1""",
            """"transportFades":true,"transportFades":false""",
        )) {
            val value = """{"version":5,"language":"ru","library":{"showRecordings":true},"playback":{$options}}"""
            assertThat(store.preview(value.byteInputStream())).describedAs(options).isEqualTo(ConfigurationPreviewResult.Invalid)
            assertThat(file.data.first()).isEqualTo(before)
        }
        for (version in 1..4) {
            assertThat(store.preview(document(version, EFFECTS).byteInputStream())).isEqualTo(ConfigurationPreviewResult.Invalid)
            assertThat(file.data.first()).isEqualTo(before)
        }
    }

    private suspend fun ready(value: String): ConfigurationPreview {
        val preview = store.preview(value.byteInputStream())
        assertThat(preview).isInstanceOf(ConfigurationPreviewResult.Ready::class.java)
        return (preview as ConfigurationPreviewResult.Ready).preview
    }

    private suspend fun assertEffects(fields: String) {
        val encoded = Json.parseToJsonElement(store.export().decodeToString()).jsonObject
        assertThat(encoded.getValue("playback").jsonObject).containsAllEntriesOf(Json.parseToJsonElement("{$fields}").jsonObject)
    }

    private fun document(version: Int, fields: String) = """{"version":$version,"playback":{$fields}}"""

    private companion object {
        const val EFFECTS = """"replayGain":{"mode":"album","preampDb":-7,"preventClipping":false},"transportFades":true"""
    }
}

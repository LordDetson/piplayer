package io.github.lorddetson.piplayer.settings.configuration

import io.github.lorddetson.piplayer.settings.MemoryDataStore
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class ConfigurationFoldersModeTest {
    private val store = ConfigurationStore(MemoryDataStore(), FixedLocale, { "installation" })

    @Test
    fun `version three previews applies and undoes the portable folders mode independently of grid`() = runBlocking<Unit> {
        val patch = """{"version":3,"library":{"foldersMode":"tree","lists":{"folders":{"grid":true}}}}"""
        val preview = store.preview(patch.byteInputStream())
        assertThat(preview).isInstanceOf(ConfigurationPreviewResult.Ready::class.java)
        val prepared = (preview as ConfigurationPreviewResult.Ready).preview
        assertThat(prepared.changes.map { it.path }).contains("library.foldersMode", "library.lists.folders.grid")
        assertThat(prepared.changes.single { it.path == "library.foldersMode" }).isEqualTo(
            ConfigurationChange(ConfigurationSection.LIBRARY, "library.foldersMode", JsonPrimitive("levels"), JsonPrimitive("tree")),
        )
        assertThat(store.export().decodeToString()).contains("\"foldersMode\": \"levels\"")

        val applied = store.apply(prepared) as ConfigurationWriteResult.Applied
        val exported = store.export().decodeToString()
        assertThat(exported).contains("\"version\": 8", "\"foldersMode\": \"tree\"", "\"grid\": true")
            .doesNotContain("expandedFolders", "external_primary")

        val omitted = store.preview("""{"version":1,"library":{"showRecordings":true}}""".byteInputStream())
            as ConfigurationPreviewResult.Ready
        assertThat(store.apply(omitted.preview)).isInstanceOf(ConfigurationWriteResult.Applied::class.java)
        assertThat(store.export().decodeToString()).contains("\"foldersMode\": \"tree\"")

        assertThat(store.undo(applied.undo)).isInstanceOf(ConfigurationWriteResult.Restored::class.java)
        assertThat(store.export().decodeToString()).contains("\"foldersMode\": \"levels\"", "\"showRecordings\": true")
    }

    @Test
    fun `a version three omission retains tree and explicit levels restores the default`() = runBlocking<Unit> {
        suspend fun apply(library: String): ConfigurationWriteResult {
            val prepared = store.preview("""{"version":3,"library":$library}""".byteInputStream())
                as ConfigurationPreviewResult.Ready
            return store.apply(prepared.preview)
        }
        assertThat(apply("""{"foldersMode":"tree"}""")).isInstanceOf(ConfigurationWriteResult.Applied::class.java)
        assertThat(apply("""{"showRecordings":true}""")).isInstanceOf(ConfigurationWriteResult.Applied::class.java)
        assertThat(store.export().decodeToString()).contains("\"foldersMode\": \"tree\"")
        assertThat(apply("""{"foldersMode":"levels"}""")).isInstanceOf(ConfigurationWriteResult.Applied::class.java)
        assertThat(store.export().decodeToString()).contains("\"foldersMode\": \"levels\"", "\"showRecordings\": true")
    }

    @Test
    fun `invalid folder modes and future fields in earlier versions are rejected`() = runBlocking<Unit> {
        for ((version, value) in listOf(1 to "\"tree\"", 2 to "\"levels\"", 3 to "\"other\"", 3 to "true", 3 to "null")) {
            val patch = """{"version":$version,"library":{"foldersMode":$value}}"""
            assertThat(store.preview(patch.byteInputStream())).describedAs(patch).isEqualTo(ConfigurationPreviewResult.Invalid)
        }
    }

    @Test
    fun `version three still accepts custom tabs alongside the folder mode`() = runBlocking<Unit> {
        val id = "custom-00000000-0000-4000-8000-000000000001"
        val patch = """{"version":3,"library":{"foldersMode":"tree","customTabs":{"$id":{
            "name":"Bach","source":{"type":"rules","match":"any","rules":[{"field":"composer","comparison":"contains","text":"Bach"}]}
        }}}}"""
        assertThat(store.preview(patch.byteInputStream())).isInstanceOf(ConfigurationPreviewResult.Ready::class.java)
    }

    private object FixedLocale : ConfigurationLocale {
        override val backend = "platform"
        override fun read() = ""
        override fun write(value: String?) = false
    }
}

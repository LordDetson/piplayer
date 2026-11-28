package io.github.lorddetson.piplayer.settings

import java.io.File
import java.io.IOException
import java.io.InputStream
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ThemeFontStoreTest {
    @TempDir
    lateinit var directory: File

    private val trueType = byteArrayOf(0, 1, 0, 0, 1, 2, 3, 4)
    private val openType = "OTTOtest".toByteArray(Charsets.US_ASCII)

    @Test
    fun `validated font data is copied into app storage and found after reopening`() {
        val store = ThemeFontStore(directory, supportsFont = { it.readBytes().contentEquals(trueType) })

        val imported = store.importFrom(trueType.inputStream()) as ThemeFontImport.Saved
        val saved = ThemeFontStore(directory, supportsFont = { true }).resolve(imported.fileName)

        assertThat(saved).isNotNull()
        assertThat(requireNotNull(saved).extension).isEqualTo("ttf")
        assertThat(saved.readBytes()).containsExactly(*trueType)
        assertThat(directory.list()).containsExactlyInAnyOrder(imported.fileName, "${imported.fileName}.pending")
    }

    @Test
    fun `OpenType gets its own extension`() {
        val store = ThemeFontStore(directory, supportsFont = { true })
        val imported = store.importFrom(openType.inputStream()) as ThemeFontImport.Saved

        assertThat(store.resolve(imported.fileName)?.extension).isEqualTo("otf")
    }

    @Test
    fun `an unsupported or truncated file leaves saved data intact`() {
        val store = ThemeFontStore(directory, supportsFont = { it.length() == trueType.size.toLong() })
        val original = store.importFrom(trueType.inputStream()) as ThemeFontImport.Saved

        assertThat(store.importFrom(byteArrayOf(0, 1).inputStream())).isEqualTo(ThemeFontImport.InvalidFont)
        assertThat(store.importFrom("image".byteInputStream())).isEqualTo(ThemeFontImport.InvalidFont)
        assertThat(store.importFrom(openType.copyOf(5).inputStream())).isEqualTo(ThemeFontImport.InvalidFont)
        assertThat(directory.list()).containsExactlyInAnyOrder(original.fileName, "${original.fileName}.pending")
        assertThat(store.resolve(original.fileName)?.readBytes()).containsExactly(*trueType)
    }

    @Test
    fun `copying beyond the limit removes its temporary file`() {
        val store = ThemeFontStore(directory, supportsFont = { error("Do not decode an oversized file") }, sizeLimit = 7)

        assertThat(store.importFrom(trueType.inputStream())).isEqualTo(ThemeFontImport.TooLarge)
        assertThat(directory.list()).isEmpty()
    }

    @Test
    fun `the native parser can reject a well formed signature by throwing either kind of font error`() {
        val parserFailures = listOf(IllegalArgumentException("Invalid font"), IOException("Invalid font tables"))
        for (failure in parserFailures) {
            val store = ThemeFontStore(directory, supportsFont = { throw failure })

            assertThat(store.importFrom(trueType.inputStream())).isEqualTo(ThemeFontImport.InvalidFont)
            assertThat(directory.list()).isEmpty()
        }
    }

    @Test
    fun `a read failure removes its temporary file`() {
        val store = ThemeFontStore(directory, supportsFont = { error("Do not decode a partially copied file") })
        val source = object : InputStream() {
            private var offset = 0
            override fun read(): Int {
                if (offset == 4) throw IOException("Source removed")
                return trueType[offset++].toInt()
            }
        }

        assertThat(store.importFrom(source)).isEqualTo(ThemeFontImport.Unreadable)
        assertThat(directory.list()).isEmpty()
    }

    @Test
    fun `restored preferences can only reference managed font file names`() {
        File(directory, "unexpected.ttf").writeBytes(trueType)
        val store = ThemeFontStore(directory, supportsFont = { true })

        assertThat(store.resolve("unexpected.ttf")).isNull()
        assertThat(store.resolve("../unexpected.ttf")).isNull()
        assertThat(store.resolve("25deb538-28b5-43cf-ace2-5eca7d291db6.ttf")).isNull()
    }

    @Test
    fun `discard removes only the supplied managed copy`() {
        val store = ThemeFontStore(directory, supportsFont = { true })
        val abandoned = store.importFrom(trueType.inputStream()) as ThemeFontImport.Saved
        val kept = store.importFrom(openType.inputStream()) as ThemeFontImport.Saved
        File(directory, "unexpected.ttf").writeBytes(trueType)
        store.adopt(kept.fileName)

        store.discard("unexpected.ttf")
        store.discard("../${directory.name}/${kept.fileName}")
        store.discard(kept.fileName)
        store.discard(abandoned.fileName)
        store.discard(abandoned.fileName)

        assertThat(directory.list()).containsExactlyInAnyOrder(kept.fileName, "unexpected.ttf")
    }

    @Test
    fun `startup recovers abandoned copies and preserves saved or unmarked fonts`() {
        val store = ThemeFontStore(directory, supportsFont = { true })
        val abandoned = store.importFrom(trueType.inputStream()) as ThemeFontImport.Saved
        val savedBeforeAdoption = store.importFrom(openType.inputStream()) as ThemeFontImport.Saved
        val previouslyAdopted = store.importFrom(trueType.inputStream()) as ThemeFontImport.Saved
        store.adopt(previouslyAdopted.fileName)
        val incomplete = "8ecf551c-5a91-4219-95ec-199ead6b5cf3.otf.pending"
        val temporary = "font-845421.otf"
        val unrelated = listOf("font-not-temporary.ttf", "unexpected.ttf.pending")
        (listOf(incomplete, temporary) + unrelated).forEach { File(directory, it).createNewFile() }

        val reopened = ThemeFontStore(directory, supportsFont = { true })
        reopened.recoverDrafts(setOf(savedBeforeAdoption.fileName))

        assertThat(reopened.resolve(abandoned.fileName)).isNull()
        assertThat(directory.list()).containsExactlyInAnyOrderElementsOf(
            listOf(savedBeforeAdoption.fileName, previouslyAdopted.fileName) + unrelated,
        )
    }
}

package io.github.lorddetson.piplayer.settings

import android.graphics.fonts.Font
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lorddetson.piplayer.TestFiles
import io.github.lorddetson.piplayer.identification.fingerprint.PipeTestProvider
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ThemeFontStoreAndroidTest {

    @Test
    fun acceptsAGenuineTrueTypeFontWithAnUnrelatedDisplayExtension() {
        storesRealFont("fonts/IBMPlexMono-Regular.ttf", "ttf")
    }

    @Test
    fun acceptsAGenuineOpenTypeCffFontWithAnUnrelatedDisplayExtension() {
        storesRealFont("fonts/IBMPlexMono-Regular.otf", "otf")
    }

    @Test
    fun aCopiedDraftFontHasADurableMarkerBeforeItCanBeSaved() {
        val context = TestFiles.targetContext
        val source = TestFiles.copy("fonts/IBMPlexMono-Regular.ttf")
        val fontFiles = ThemeFontFiles(context)
        try {
            val result = runBlocking { fontFiles.import(Uri.fromFile(source)) } as ThemeFontFileImport.Saved
            try {
                val privateDirectory = File(context.noBackupFilesDir, "theme-fonts")
                val copy = File(privateDirectory, result.font.fileName)
                val marker = File(privateDirectory, "${result.font.fileName}.pending")
                assertThat(marker).isFile()
                assertThat(runBlocking { fontFiles.load(result.font.fileName) }?.weight).isEqualTo(400)
                runBlocking { fontFiles.discard(result.font.fileName) }
                assertThat(marker).doesNotExist()
                assertThat(copy).doesNotExist()
                assertThat(runBlocking { fontFiles.load(result.font.fileName) }).isNull()
            } finally {
                runBlocking { fontFiles.discard(result.font.fileName) }
            }
        } finally {
            source.delete()
        }
    }

    @Test
    fun malformedTrueTypeAndOpenTypeReportInvalidFontAndLeaveNoTemporaryCopy() {
        val directory = Files.createTempDirectory(TestFiles.targetContext.cacheDir.toPath(), "font-test").toFile()
        try {
            val store = store(directory)
            val invalidTableDirectory = ByteArray(28)
            val trueType = byteArrayOf(0, 1, 0, 0) + invalidTableDirectory
            val openType = "OTTO".toByteArray(Charsets.US_ASCII) + invalidTableDirectory
            for (malformedFont in listOf(trueType, openType)) {
                assertThat(store.importFrom(malformedFont.inputStream())).isEqualTo(ThemeFontImport.InvalidFont)
                assertThat(directory.list()).isEmpty()
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun resolvesTheProviderDisplayNameBeforeOpeningFontBytes() {
        val context = TestFiles.targetContext
        val bytes = TestFiles.assets.open("fonts/IBMPlexMono-Regular.ttf").use { it.readBytes() }
        val (uri, source) = PipeTestProvider.metadataFirstFont(context, bytes)
        val fontFiles = ThemeFontFiles(context)
        try {
            val imported = runBlocking { fontFiles.import(uri) }
            assertThat(imported).isInstanceOf(ThemeFontFileImport.Saved::class.java)
            val font = (imported as ThemeFontFileImport.Saved).font
            try {
                assertThat(font.displayName).isEqualTo(PipeTestProvider.FONT_NAME)
            } finally {
                runBlocking { fontFiles.discard(font.fileName) }
            }
        } finally {
            source.delete()
        }
    }

    private fun store(directory: File) = ThemeFontStore(directory, supportsFont = { file ->
        Font.Builder(file).build()
        true
    })

    private fun storesRealFont(asset: String, expectedExtension: String) {
        val context = TestFiles.targetContext
        val directory = Files.createTempDirectory(context.cacheDir.toPath(), "font-test").toFile()
        val original = File(directory, "ambiguous.bin")
        val relocated = File(directory, "renamed.bin")
        try {
            val bytes = TestFiles.assets.open(asset).use { it.readBytes() }
            original.writeBytes(bytes)
            val fontFiles = File(directory, "fonts")
            val source = checkNotNull(context.contentResolver.openInputStream(Uri.fromFile(original)))
            val imported = source.use(store(fontFiles)::importFrom) as ThemeFontImport.Saved
            Files.move(original.toPath(), relocated.toPath())

            val saved = checkNotNull(store(fontFiles).resolve(imported.fileName))
            assertThat(saved.extension).isEqualTo(expectedExtension)
            assertThat(saved.readBytes()).containsExactly(*bytes)
            assertThat(Font.Builder(saved).build().style.weight).isEqualTo(400)
            assertThat(fontFiles.list()).containsExactlyInAnyOrder(imported.fileName, "${imported.fileName}.pending")
        } finally {
            directory.deleteRecursively()
        }
    }
}

package io.github.lorddetson.piplayer.settings

import androidx.datastore.preferences.core.edit
import io.github.lorddetson.piplayer.settings.configuration.AppearancePatch
import io.github.lorddetson.piplayer.settings.configuration.ConfigurationCodec
import io.github.lorddetson.piplayer.settings.configuration.ConfigurationPatch
import io.github.lorddetson.piplayer.settings.configuration.ConfigurationRead
import io.github.lorddetson.piplayer.settings.configuration.ConfigurationThemes
import io.github.lorddetson.piplayer.settings.configuration.Explicit
import io.github.lorddetson.piplayer.settings.configuration.ThemeLayoutPatch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class ThemeOptionsPersistenceTest {
    private val file = MemoryDataStore()
    private val settings = AppearanceSettings(file)

    @Test
    fun `historical packages use stock appearance and keep inherited layouts`() = runBlocking<Unit> {
        val shapes = ThemeShapes(SurfaceShapePreset.SQUARE, ArtworkShapePreset.CIRCLE)
        val rows = LibraryRowOptions(setOf(LibraryRowRole.ARTIST))
        file.edit {
            ThemeOptionsSettings.storeShapes(it, ThemeMode.SYSTEM.stored, shapes)
            ThemeOptionsSettings.storeLibraryRows(it, ThemeMode.SYSTEM.stored, rows)
        }
        settings.setNowPlayingLayout(NowPlayingLayout.MINIMAL)
        val bytes = """{"version":1,"name":"Historical","base":"system"}""".byteInputStream()
        val imported = (ThemePackageCodec.decode(bytes) as ThemePackageRead.Loaded).theme

        val applied = settings.applyCustomTheme(CustomTheme(imported.name, imported.base)) as ThemeApplyResult.Applied
        assertThat(settings.read().shapes).isEqualTo(ThemeShapes())
        assertThat(settings.read().libraryRows).isEqualTo(LibraryRowOptions())
        assertThat(settings.read().nowPlayingLayout).isEqualTo(NowPlayingLayout.MINIMAL)

        assertThat(settings.undoCustomTheme(applied.undo)).isEqualTo(ThemeUndoResult.RESTORED)
        assertThat(settings.read().shapes).isEqualTo(shapes)
        assertThat(settings.read().libraryRows).isEqualTo(rows)
    }

    @Test
    fun `variant saves preserve independent edits and reject overlapping changes`() = runBlocking<Unit> {
        val base = ThemeMode.SYSTEM
        val source = settings.read()
        val currentRows = LibraryRowOptions(setOf(LibraryRowRole.ALBUM_COUNT))
        file.edit {
            ThemeOptionsSettings.storeShapes(it, base.stored, ThemeShapes(artwork = ArtworkShapePreset.CIRCLE))
            ThemeOptionsSettings.storeLibraryRows(it, base.stored, currentRows)
        }
        val newer = file.data.first()
        val theme = CustomTheme("Variant", base)
        assertThat(settings.saveThemeVariant(source, theme, shapes = ThemeShapes(artwork = ArtworkShapePreset.SQUARE)))
            .isEqualTo(ThemeVariantSave.SOURCE_CHANGED)
        assertThat(file.data.first()).isEqualTo(newer)
        assertThat(settings.saveThemeVariant(
            source, theme, ThemeShapes(surface = SurfaceShapePreset.ROUNDED),
            LibraryRowOptions(setOf(LibraryRowRole.YEAR)),
        )).isEqualTo(ThemeVariantSave.SAVED)
        assertThat(settings.read().shapes).isEqualTo(ThemeShapes(SurfaceShapePreset.ROUNDED, ArtworkShapePreset.CIRCLE))
        assertThat(settings.read().libraryRows.hidden).containsExactlyInAnyOrder(LibraryRowRole.ALBUM_COUNT, LibraryRowRole.YEAR)
        settings.setTheme(base)
        assertThat(settings.read().shapes).isEqualTo(ThemeShapes(artwork = ArtworkShapePreset.CIRCLE))
        assertThat(settings.read().libraryRows).isEqualTo(currentRows)
    }

    @Test
    fun `full configuration preserves omitted units and resets only explicit units`() = runBlocking<Unit> {
        val mode = ThemeMode.SYSTEM
        val shapes = ThemeShapes(SurfaceShapePreset.SQUARE, ArtworkShapePreset.ROUNDED)
        val rows = LibraryRowOptions(setOf(LibraryRowRole.ARTIST, LibraryRowRole.TRACK_COUNT))
        val withOptions = AppearancePatch(builtInOverrides = mapOf(mode to ThemeLayoutPatch(
            shapes = Explicit(shapes), libraryRows = Explicit(rows),
        )))
        file.edit { assertThat(ConfigurationThemes.apply(withOptions, it)).isTrue() }
        val snapshot = ConfigurationThemes.snapshot(file.data.first())
        val exported = ConfigurationCodec.encode(ConfigurationPatch(appearance = snapshot))
        assertThat(exported.decodeToString()).contains("\"version\": 4")
        val decoded = (ConfigurationCodec.decode(exported.inputStream()) as ConfigurationRead.Loaded).patch
        assertThat(decoded.appearance).isEqualTo(snapshot)

        val prior = """{"version":3,"appearance":{"builtInOverrides":{"system":{"presentation":"expanded"}}}}"""
        val previousPatch = (ConfigurationCodec.decode(prior.byteInputStream()) as ConfigurationRead.Loaded).patch
        file.edit { assertThat(ConfigurationThemes.apply(previousPatch.appearance, it)).isTrue() }
        assertThat(settings.read().shapes).isEqualTo(shapes)
        assertThat(settings.read().libraryRows).isEqualTo(rows)
        assertThat(settings.read().nowPlayingLayout).isEqualTo(NowPlayingLayout.EXPANDED)

        val reset = AppearancePatch(builtInOverrides = mapOf(mode to ThemeLayoutPatch(shapes = Explicit(null))))
        file.edit { assertThat(ConfigurationThemes.apply(reset, it)).isTrue() }
        assertThat(settings.read().shapes).isEqualTo(ThemeShapes())
        assertThat(settings.read().libraryRows).isEqualTo(rows)
    }
}

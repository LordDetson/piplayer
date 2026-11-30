package io.github.lorddetson.piplayer.ui.settings

import io.github.lorddetson.piplayer.settings.Appearance
import io.github.lorddetson.piplayer.settings.LibraryRowOptions
import io.github.lorddetson.piplayer.settings.ThemeFontSelection
import io.github.lorddetson.piplayer.settings.ThemePackageCodec
import io.github.lorddetson.piplayer.settings.ThemePalette
import io.github.lorddetson.piplayer.settings.ThemeShapes

internal enum class ThemeColorRole { ACCENT, BACKGROUND, SURFACE, TEXT }

private val hexColor = Regex("#?[0-9A-Fa-f]{6}")

internal data class ThemeColorDraft(val rgb: Int?, val input: String? = rgb?.let(::hexColorLabel)) {
    val isValid: Boolean get() = input == null || hexColor.matches(input)

    fun edit(value: String?): ThemeColorDraft = when {
        value == null -> ThemeColorDraft(null)
        hexColor.matches(value) -> ThemeColorDraft(value.removePrefix("#").toInt(radix = 16), value)
        else -> copy(input = value)
    }
}

internal fun hexColorLabel(rgb: Int): String = "#" + rgb.toString(16).uppercase().padStart(6, '0')

internal enum class ThemeFontOperation { PICKING, COPYING }

internal data class ThemeEditorDraft(
    val source: Appearance,
    val name: String = "",
    val colors: Map<ThemeColorRole, ThemeColorDraft> = (source.customTheme?.palette ?: ThemePalette()).draftColors(),
    val automaticText: Boolean = source.customTheme?.palette?.automaticText ?: true,
    val font: ThemeFontSelection = source.customTheme?.font ?: ThemeFontSelection.System,
    val shapes: ThemeShapes = source.shapes,
    val libraryRows: LibraryRowOptions = source.libraryRows,
    val ownedFontFile: String? = null,
    val fontOperation: ThemeFontOperation? = null,
    val fontError: Int? = null,
    val saving: Boolean = false,
    val saveError: Int? = null,
    val identity: Any = Any(),
) {
    val validName: Boolean get() = ThemePackageCodec.validName(name)
    val canSave: Boolean get() = !saving && fontOperation == null && validName && colors.all { (role, color) ->
        color.isValid || (role == ThemeColorRole.TEXT && automaticText)
    }

    val palette: ThemePalette get() = ThemePalette(
        accentRgb = colors.getValue(ThemeColorRole.ACCENT).rgb,
        backgroundRgb = colors.getValue(ThemeColorRole.BACKGROUND).rgb,
        surfaceRgb = colors.getValue(ThemeColorRole.SURFACE).rgb,
        textRgb = colors.getValue(ThemeColorRole.TEXT).rgb,
        automaticText = automaticText,
    )
}

private fun ThemePalette.draftColors() = mapOf(
    ThemeColorRole.ACCENT to ThemeColorDraft(accentRgb),
    ThemeColorRole.BACKGROUND to ThemeColorDraft(backgroundRgb),
    ThemeColorRole.SURFACE to ThemeColorDraft(surfaceRgb),
    ThemeColorRole.TEXT to ThemeColorDraft(textRgb),
)

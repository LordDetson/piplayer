package io.github.lorddetson.piplayer.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.lorddetson.piplayer.R
import io.github.lorddetson.piplayer.ui.theme.PiPlayerTheme
import io.github.lorddetson.piplayer.ui.theme.paletteContrast

@Composable
internal fun ThemePalettePreview(draft: ThemeEditorDraft) {
    val warningColor = MaterialTheme.colorScheme.error
    val warningStyle = MaterialTheme.typography.bodyMedium
    PiPlayerTheme(mode = draft.source.theme, palette = draft.palette, font = draft.font, shapes = draft.shapes) {
        val colors = MaterialTheme.colorScheme
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium,
            color = colors.background,
            contentColor = colors.onBackground,
            border = BorderStroke(1.dp, colors.outline),
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PreviewRow("background", R.string.theme_editor_background, colors.background, colors.onBackground)
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.small,
                    color = colors.surface,
                    contentColor = colors.onSurface,
                ) {
                    Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        PreviewRow("surface", R.string.theme_editor_surface, colors.surface, colors.onSurface)
                        Surface(
                            shape = MaterialTheme.shapes.small,
                            color = colors.primary,
                            contentColor = colors.onPrimary,
                        ) {
                            Row(
                                Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                ColorSample("preview_accent", colors.primary, colors.onPrimary)
                                Text(stringResource(R.string.theme_editor_accent))
                            }
                        }
                    }
                }
            }
        }
        if (!draft.automaticText && colors.paletteContrast().hasLowTextContrast) {
            ThemeEditorNotice(
                R.string.theme_editor_low_contrast,
                "theme_editor_contrast_warning",
                color = warningColor,
                style = warningStyle,
            )
        }
    }
}

@Composable
private fun PreviewRow(tag: String, label: Int, background: Color, textColor: Color) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            stringResource(label),
            modifier = Modifier.weight(1f).testTag("theme_editor_preview_${tag}_label"),
            style = MaterialTheme.typography.bodyMedium,
        )
        ColorSample("preview_$tag", background, textColor)
        ColorSample("preview_${tag}_text", textColor, background)
    }
}

@Composable
private fun ColorSample(tag: String, color: Color, outline: Color) {
    Box(Modifier.size(18.dp).testTag("theme_editor_$tag").background(color, CircleShape).border(1.dp, outline, CircleShape))
}

@Composable
internal fun ThemePaletteControls(draft: ThemeEditorDraft, viewModel: SettingsViewModel) {
    for (role in ThemeColorRole.entries) {
        if (role == ThemeColorRole.TEXT) {
            val toggle = viewModel::setThemeAutomaticText
            Row(
                Modifier.fillMaxWidth()
                    .testTag("theme_editor_automatic_text")
                    .toggleable(draft.automaticText, enabled = !draft.saving, role = Role.Switch, onValueChange = toggle)
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(stringResource(R.string.theme_editor_automatic_text), Modifier.weight(1f))
                Switch(checked = draft.automaticText, onCheckedChange = null, enabled = !draft.saving)
            }
            if (draft.automaticText) break
        }
        ThemeColorControl(role, draft.colors.getValue(role), enabled = !draft.saving) {
            viewModel.setThemeColor(role, it)
        }
    }
}

@Composable
private fun ThemeColorControl(role: ThemeColorRole, value: ThemeColorDraft, enabled: Boolean, change: (String?) -> Unit) {
    val tag = "theme_editor_${role.name.lowercase()}"
    val label = stringResource(role.label)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedTextField(
            value = value.input.orEmpty(),
            onValueChange = change,
            modifier = Modifier.fillMaxWidth().testTag(tag),
            enabled = enabled,
            singleLine = true,
            label = { Text(label) },
            placeholder = { Text(stringResource(R.string.theme_editor_inherit)) },
            isError = !value.isValid,
            supportingText = { if (!value.isValid) Text(stringResource(R.string.theme_editor_invalid_hex)) },
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii),
        )
        FlowRow(
            Modifier.fillMaxWidth().selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            for (swatch in role.swatches) {
                val color = Color(0xFF000000 or swatch.toLong())
                val hex = hexColorLabel(swatch)
                val description = stringResource(R.string.theme_editor_choose_swatch, label, hex)
                val selected = value.rgb == swatch
                Box(
                    Modifier.size(48.dp)
                        .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = { change(hex) })
                        .semantics { contentDescription = description }
                        .testTag("${tag}_swatch_$hex"),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(Modifier.size(28.dp).background(color, CircleShape)
                        .border(if (selected) 3.dp else 1.dp, MaterialTheme.colorScheme.onSurface, CircleShape))
                }
            }
            val inheritDescription = stringResource(R.string.theme_editor_inherit_role, label)
            TextButton(
                onClick = { change(null) },
                enabled = enabled && value.input != null,
                modifier = Modifier.testTag("${tag}_inherit").semantics { contentDescription = inheritDescription },
            ) { Text(stringResource(R.string.theme_editor_inherit)) }
        }
    }
}

private val ThemeColorRole.label: Int
    get() = when (this) {
        ThemeColorRole.ACCENT -> R.string.theme_editor_accent
        ThemeColorRole.BACKGROUND -> R.string.theme_editor_background
        ThemeColorRole.SURFACE -> R.string.theme_editor_surface
        ThemeColorRole.TEXT -> R.string.theme_editor_text
    }

private val ThemeColorRole.swatches: List<Int>
    get() = when (this) {
        ThemeColorRole.ACCENT -> listOf(0x6559B5, 0x177A75, 0xC45836, 0x2768A9)
        ThemeColorRole.BACKGROUND -> listOf(0x11121A, 0x1B2C36, 0xFAF6EF, 0xFFFFFF)
        ThemeColorRole.SURFACE -> listOf(0x282A35, 0x273C45, 0xF2E6D7, 0xFFFFFF)
        ThemeColorRole.TEXT -> listOf(0x101015, 0x293B47, 0xF6F2EB, 0xFFFFFF)
    }

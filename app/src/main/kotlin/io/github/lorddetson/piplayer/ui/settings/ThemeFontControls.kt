package io.github.lorddetson.piplayer.ui.settings

import android.content.ActivityNotFoundException
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.lorddetson.piplayer.R
import io.github.lorddetson.piplayer.settings.ThemeFontSelection
import io.github.lorddetson.piplayer.ui.theme.themeTypography

private val builtInChoices = listOf(
    ThemeFontSelection.BuiltIn("inter") to R.string.theme_font_inter,
    ThemeFontSelection.BuiltIn("pt_serif") to R.string.theme_font_pt_serif,
    ThemeFontSelection.BuiltIn("ibm_plex_mono") to R.string.theme_font_ibm_plex_mono,
)

@Composable
internal fun ThemeFontControls(
    selected: ThemeFontSelection,
    busy: Boolean,
    onSelect: (ThemeFontSelection) -> Unit,
    beginImport: () -> Boolean,
    onImport: (Uri?) -> Unit,
    onPickerUnavailable: () -> Unit,
) {
    val contract = remember { ActivityResultContracts.OpenDocument() }
    val picker = rememberLauncherForActivityResult(contract, onImport)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.theme_font), style = MaterialTheme.typography.titleMedium)
        Column(Modifier.selectableGroup()) {
            ThemeFontChoice(stringResource(R.string.theme_font_system), "theme_font_system", selected == ThemeFontSelection.System, !busy) {
                onSelect(ThemeFontSelection.System)
            }
            for ((font, label) in builtInChoices) {
                ThemeFontChoice(stringResource(label), "theme_font_${font.id}", selected == font, !busy) { onSelect(font) }
            }
            if (selected is ThemeFontSelection.Imported) {
                ThemeFontChoice(selected.displayName, "theme_font_imported", selected = true, enabled = !busy) {
                    onSelect(selected)
                }
            }
        }
        OutlinedButton(
            enabled = !busy,
            modifier = Modifier.testTag("theme_font_import"),
            onClick = {
                if (beginImport()) {
                    try {
                        // Some providers give valid fonts a generic or unrelated MIME type. Import checks the bytes.
                        picker.launch(arrayOf("*/*"))
                    } catch (_: ActivityNotFoundException) {
                        onPickerUnavailable()
                    } catch (_: SecurityException) {
                        onPickerUnavailable()
                    }
                }
            },
        ) { Text(stringResource(R.string.theme_font_import)) }
        Text(
            text = stringResource(R.string.theme_font_specimen),
            style = themeTypography(selected).bodyLarge,
            modifier = Modifier.testTag("theme_font_preview"),
        )
    }
}

@Composable
private fun ThemeFontChoice(label: String, tag: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioButton(selected = selected, enabled = enabled, onClick = null)
        Text(label)
    }
}

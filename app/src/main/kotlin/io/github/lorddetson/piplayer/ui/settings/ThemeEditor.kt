package io.github.lorddetson.piplayer.ui.settings

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import io.github.lorddetson.piplayer.R
import io.github.lorddetson.piplayer.ui.theme.PiPlayerTheme

@Composable
internal fun ThemeEditor(draft: ThemeEditorDraft, viewModel: SettingsViewModel) {
    BackHandler(onBack = viewModel::dismissThemeEditor)
    PiPlayerTheme(mode = draft.source.theme) {
        SettingsScaffold(stringResource(R.string.theme_editor_title), viewModel::dismissThemeEditor, announcePane = true) { padding ->
            Column(Modifier.padding(padding).fillMaxSize().imePadding()) {
                Column(
                    Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    ThemePalettePreview(draft)
                    OutlinedTextField(
                        value = draft.name,
                        onValueChange = viewModel::nameTheme,
                        modifier = Modifier.fillMaxWidth().testTag("theme_editor_name"),
                        enabled = !draft.saving,
                        singleLine = true,
                        label = { Text(stringResource(R.string.theme_editor_name)) },
                        isError = draft.name.isNotEmpty() && !draft.validName,
                        supportingText = {
                            if (draft.name.isNotEmpty() && !draft.validName) {
                                Text(stringResource(R.string.theme_editor_invalid_name))
                            }
                        },
                    )
                    ThemePaletteControls(draft, viewModel)
                    ThemeOptionsControls(draft, viewModel)
                    ThemeFontControls(
                        selected = draft.font,
                        busy = draft.saving || draft.fontOperation != null,
                        onSelect = viewModel::selectThemeFont,
                        beginImport = { viewModel.beginThemeFontImport(draft.identity) },
                        onImport = { viewModel.finishThemeFontImport(draft.identity, it) },
                        onPickerUnavailable = { viewModel.themeFontPickerUnavailable(draft.identity) },
                    )
                    draft.fontError?.let { ThemeEditorNotice(it, "theme_font_error") }
                }
                draft.saveError?.let {
                    ThemeEditorNotice(it, "theme_editor_error", modifier = Modifier.padding(horizontal = 16.dp))
                }
                FlowRow(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                ) {
                    TextButton(
                        onClick = viewModel::dismissThemeEditor,
                        modifier = Modifier.testTag("theme_editor_cancel"),
                        enabled = !draft.saving,
                    ) { Text(stringResource(R.string.settings_dialog_cancel)) }
                    Button(
                        onClick = viewModel::saveThemeEditor,
                        modifier = Modifier.testTag("theme_editor_save"),
                        enabled = draft.canSave,
                    ) { Text(stringResource(R.string.theme_editor_save)) }
                }
            }
        }
    }
}

@Composable
internal fun ThemeEditorNotice(
    @StringRes message: Int,
    testTag: String,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.error,
    style: TextStyle = MaterialTheme.typography.bodyMedium,
) {
    Text(
        text = stringResource(message),
        modifier = modifier.testTag(testTag).semantics { liveRegion = LiveRegionMode.Polite },
        color = color,
        style = style,
    )
}

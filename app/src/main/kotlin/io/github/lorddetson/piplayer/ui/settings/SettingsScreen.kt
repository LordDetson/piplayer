package io.github.lorddetson.piplayer.ui.settings

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.lorddetson.piplayer.BuildConfig
import io.github.lorddetson.piplayer.R
import io.github.lorddetson.piplayer.nativelib.taglib.Id3v1WritePolicy
import io.github.lorddetson.piplayer.settings.AppLanguage
import io.github.lorddetson.piplayer.settings.HiddenFiles
import io.github.lorddetson.piplayer.settings.NowPlayingLayout
import io.github.lorddetson.piplayer.settings.ThemeMode
import io.github.lorddetson.piplayer.tagging.write.TagCoverPreset
import io.github.lorddetson.piplayer.ui.customization.currentThemeLayoutOrientation
import io.github.lorddetson.piplayer.ui.diagnostics.ProblemReportDialog
import io.github.lorddetson.piplayer.ui.theme.builtInColorScheme
import io.github.lorddetson.piplayer.ui.theme.paletteContrast

internal object SettingsTags {
    const val CONTENT = "settings_content"
    const val TITLE = "settings_title"
}

/**
 * The Settings screen (docs/library.md §3.6, §14.3): sections fill in as their milestones land; M2a has Library,
 * Appearance and About, M3 adds Identification and privacy (TI §9).
 */
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onOpenFolders: () -> Unit,
    onOpenLicenses: () -> Unit = {},
    viewModel: SettingsViewModel = viewModel(),
    onOpenDemo: (() -> Unit)? = null,
) {
    val orientation = currentThemeLayoutOrientation()
    val appearance by key(orientation) { viewModel.appearanceChoice(orientation).collectAsStateWithLifecycle() }
    val hidden by viewModel.hiddenFiles.collectAsStateWithLifecycle()
    val legacyEncoding by viewModel.legacyEncoding.collectAsStateWithLifecycle()
    val identificationPrivacy by viewModel.identificationPrivacy.collectAsStateWithLifecycle()
    val tagWriting by viewModel.tagWritingOptions.collectAsStateWithLifecycle()
    val language by viewModel.languageChoice.collectAsStateWithLifecycle()
    val activity = LocalActivity.current
    val snackbar = remember { SnackbarHostState() }
    val languageSaveFailed = stringResource(R.string.app_language_save_failed)
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refreshLanguage() }
    val scroll = rememberScrollState()
    val editor by viewModel.themeEditorDraft.collectAsStateWithLifecycle()
    val draft = editor
    if (draft != null) {
        ThemeEditor(draft, viewModel)
        return
    }
    SettingsScaffold(stringResource(R.string.settings_title), onBack, snackbarHost = { SnackbarHost(snackbar) }) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize()
                .testTag(SettingsTags.CONTENT)
                .verticalScroll(scroll),
        ) {
            ChoiceSetting(R.string.app_language, language, AppLanguage.entries, AppLanguage::label) { chosen ->
                viewModel.setLanguage(chosen, recreate = { activity?.recreate() }) { snackbar.showSnackbar(languageSaveFailed) }
            }
            SectionTitle(stringResource(R.string.settings_library))
            SwitchRow(
                stringResource(R.string.settings_show_system_sounds),
                stringResource(R.string.settings_show_system_sounds_summary),
                hidden.showSystemSounds,
                viewModel::setShowSystemSounds,
            )
            SwitchRow(
                stringResource(R.string.settings_show_recordings),
                stringResource(R.string.settings_show_recordings_summary),
                hidden.showRecordings,
                viewModel::setShowRecordings,
            )
            MinLengthChoice(hidden.minLengthSeconds, viewModel::setMinLengthSeconds)
            LegacyEncodingChoice(legacyEncoding, viewModel.availableLegacyEncodings, onChoose = viewModel::setLegacyEncoding)
            TextRow(
                stringResource(R.string.settings_library_folders),
                stringResource(R.string.settings_library_folders_summary),
                onOpenFolders,
            )
            RadioInstallSetting()
            TrackVisibilitySetting(hidden)
            TextRow(
                stringResource(R.string.settings_refresh_library),
                stringResource(R.string.settings_refresh_library_summary),
                viewModel::refreshLibrary,
            )
            TextRow(
                stringResource(R.string.settings_reread_tags),
                stringResource(R.string.settings_reread_tags_summary),
                viewModel::readAllTagsAgain,
            )
            var confirmRebuild by rememberSaveable { mutableStateOf(false) }
            TextRow(
                stringResource(R.string.settings_rebuild_library),
                stringResource(R.string.settings_rebuild_library_summary),
            ) { confirmRebuild = true }
            if (confirmRebuild) {
                AlertDialog(
                    onDismissRequest = { confirmRebuild = false },
                    title = { Text(stringResource(R.string.settings_rebuild_library_question)) },
                    text = { Text(stringResource(R.string.settings_rebuild_library_explained)) },
                    confirmButton = {
                        TextButton(onClick = {
                            confirmRebuild = false
                            viewModel.rebuildLibrary()
                        }) { Text(stringResource(R.string.settings_rebuild_library_confirm)) }
                    },
                    dismissButton = {
                        TextButton(onClick = { confirmRebuild = false }) { Text(stringResource(R.string.settings_dialog_cancel)) }
                    },
                )
            }
            IdentificationSection(
                state = identificationPrivacy,
                onEnable = viewModel::enableOnlineLookups,
                onNotNow = viewModel::notNow,
                onTurnOff = viewModel::turnOffOnlineLookups,
                onProtect = viewModel::setProtected,
            )
            SectionTitle(stringResource(R.string.tag_writing_settings))
            ChoiceSetting(
                R.string.tag_writing_id3v1, tagWriting.id3v1, Id3v1WritePolicy.entries,
                Id3v1WritePolicy::label, viewModel::setId3v1Policy,
            )
            ChoiceSetting(
                R.string.tag_writing_cover, tagWriting.cover, TagCoverPreset.entries,
                TagCoverPreset::label, viewModel::setCoverPreset,
            )
            SectionTitle(stringResource(R.string.settings_appearance))
            TextRow(
                stringResource(R.string.theme_editor_title),
                stringResource(R.string.theme_editor_summary),
                Modifier.testTag("theme_editor_open"),
                { viewModel.openThemeEditor(appearance) },
            )
            ThemeChoice(appearance.theme.takeIf { appearance.customTheme == null }, viewModel::setTheme)
            ChoiceSetting(
                R.string.settings_now_playing_layout, appearance.nowPlayingLayout, NowPlayingLayout.entries,
                NowPlayingLayout::label, { viewModel.setNowPlayingLayout(it, appearance) },
            )
            SwitchRow(
                stringResource(R.string.settings_now_playing_mood_background),
                stringResource(R.string.settings_now_playing_mood_background_summary),
                appearance.nowPlayingMoodBackground,
                viewModel::setNowPlayingMoodBackground,
                Modifier.testTag("now_playing_mood_background"),
            )
            ThemePackageSettings(appearance.customTheme, viewModel)
            ConfigurationSettings(viewModel)
            SectionTitle(stringResource(R.string.settings_about))
            onOpenDemo?.let {
                TextRow(stringResource(R.string.demo_start), stringResource(R.string.demo_start_summary), it)
            }
            Text(
                text = stringResource(R.string.settings_version, BuildConfig.VERSION_NAME),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
            )
            TextRow(
                stringResource(R.string.settings_licenses),
                stringResource(R.string.settings_licenses_summary),
                onOpenLicenses,
            )
            var showingProblemReport by rememberSaveable { mutableStateOf(false) }
            TextRow(
                stringResource(R.string.problem_report_title),
                stringResource(R.string.problem_report_summary),
            ) { showingProblemReport = true }
            if (showingProblemReport) {
                ProblemReportDialog(onClose = { showingProblemReport = false })
            }
        }
    }
}

private fun AppLanguage.label(): Int = when (this) {
    AppLanguage.SYSTEM -> R.string.app_language_system
    AppLanguage.RUSSIAN -> R.string.app_language_russian
    AppLanguage.ENGLISH -> R.string.app_language_english
}

@Composable
private fun <T> ChoiceSetting(
    title: Int,
    selected: T,
    choices: List<T>,
    label: (T) -> Int,
    select: (T) -> Unit,
) {
    var choosing by rememberSaveable { mutableStateOf(false) }
    val heading = stringResource(title)
    TextRow(heading, stringResource(label(selected))) { choosing = true }
    if (choosing) AlertDialog(
        onDismissRequest = { choosing = false },
        title = { Text(heading) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                for (choice in choices) {
                    val checked = choice == selected
                    Row(
                        Modifier.fillMaxWidth().selectable(checked, role = Role.RadioButton, onClick = {
                            select(choice)
                            choosing = false
                        }).padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(checked, onClick = null)
                        Text(stringResource(label(choice)), modifier = Modifier.padding(start = 12.dp))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { choosing = false }) { Text(stringResource(R.string.settings_dialog_cancel)) }
        },
    )
}

internal fun Id3v1WritePolicy.label(): Int = when (this) {
    Id3v1WritePolicy.UPDATE_IF_PRESENT -> R.string.tag_writing_id3v1_update
    Id3v1WritePolicy.REMOVE -> R.string.tag_writing_id3v1_remove
    Id3v1WritePolicy.LEAVE_UNTOUCHED -> R.string.tag_writing_id3v1_keep
}

internal fun TagCoverPreset.label(): Int = when (this) {
    TagCoverPreset.COMPATIBLE -> R.string.tag_writing_cover_compatible
    TagCoverPreset.CAR_STEREO -> R.string.tag_writing_cover_car_stereo
    TagCoverPreset.ORIGINAL -> R.string.tag_writing_cover_original
}

/** A settings page: a top bar with the title and a way back, over [content]. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsScaffold(
    title: String,
    onBack: () -> Unit,
    snackbarHost: @Composable () -> Unit = {},
    announcePane: Boolean = false,
    content: @Composable (PaddingValues) -> Unit,
) {
    val pane = if (announcePane) Modifier.semantics { paneTitle = title } else Modifier
    val titleSemantics = if (announcePane) Modifier.semantics { heading() } else Modifier
    Scaffold(
        modifier = pane,
        contentColor = MaterialTheme.colorScheme.onBackground,
        snackbarHost = snackbarHost,
        topBar = {
            TopAppBar(
                title = { Text(title, modifier = titleSemantics.testTag(SettingsTags.TITLE)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(painterResource(R.drawable.ic_back), stringResource(R.string.settings_back))
                    }
                },
            )
        },
        content = content,
    )
}

@Composable
internal fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val headingColor = if (colors.paletteContrast().accentOnBackground >= 4.5f) colors.primary else colors.onBackground
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmall,
        color = headingColor,
        modifier = modifier.padding(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 8.dp),
    )
}

@Composable
internal fun TextRow(title: String, summary: String, onClick: () -> Unit) {
    TextRow(title, summary, Modifier, onClick)
}

@Composable
private fun TextRow(title: String, summary: String, modifier: Modifier, onClick: () -> Unit) {
    Column(
        modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 24.dp, vertical = 12.dp),
    ) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Text(summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onBackground)
    }
}

@Composable
private fun SwitchRow(title: String, summary: String, checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = 24.dp, vertical = 12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onBackground)
        }
        Switch(checked = checked, onCheckedChange = null, modifier = Modifier.padding(start = 16.dp))
    }
}

/** The length under which files are hidden, chosen in a dialog. */
@Composable
private fun MinLengthChoice(seconds: Int, onChoose: (Int) -> Unit) {
    var choosing by rememberSaveable { mutableStateOf(false) }
    TextRow(stringResource(R.string.settings_min_length), minLengthLabel(seconds)) { choosing = true }
    if (!choosing) return
    AlertDialog(
        onDismissRequest = { choosing = false },
        title = { Text(stringResource(R.string.settings_min_length)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                for (length in HiddenFiles.LENGTHS) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectable(selected = length == seconds, role = Role.RadioButton, onClick = {
                                choosing = false
                                onChoose(length)
                            })
                            .padding(vertical = 12.dp),
                    ) {
                        RadioButton(selected = length == seconds, onClick = null)
                        Text(
                            text = minLengthLabel(length),
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.padding(start = 16.dp),
                        )
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = { choosing = false }) { Text(stringResource(R.string.settings_dialog_cancel)) }
        },
    )
}

@Composable
private fun minLengthLabel(seconds: Int) =
    if (seconds == 0) stringResource(R.string.settings_min_length_off) else stringResource(R.string.settings_min_length_value, seconds)

@Composable
private fun ThemeChoice(theme: ThemeMode?, onChoose: (ThemeMode) -> Unit) {
    Text(
        text = stringResource(R.string.settings_theme),
        style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
    )
    Column(Modifier.selectableGroup()) {
        for (mode in ThemeMode.entries) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("theme-${mode.stored}")
                    .selectable(selected = mode == theme, role = Role.RadioButton, onClick = { onChoose(mode) })
                    .padding(horizontal = 24.dp, vertical = 12.dp),
            ) {
                RadioButton(selected = mode == theme, onClick = null)
                Column(Modifier.weight(1f).padding(start = 16.dp, end = 8.dp)) {
                    Text(text = stringResource(mode.label), style = MaterialTheme.typography.bodyLarge)
                    val description = when (mode) {
                        ThemeMode.COVER_FOCUS -> R.string.theme_cover_focus_description
                        ThemeMode.CONTROL_DECK -> R.string.theme_control_deck_description
                        else -> null
                    }
                    if (description != null) Text(
                        stringResource(description), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                }
                builtInColorScheme(mode)?.let { ThemePreview(mode, it) }
            }
        }
    }
}

@Composable
private fun ThemePreview(mode: ThemeMode, colors: ColorScheme) {
    val shape = RoundedCornerShape(8.dp)
    Row(
        modifier = Modifier
            .testTag("theme-preview-${mode.stored}")
            .size(46.dp, 26.dp)
            .background(colors.surface, shape)
            .border(1.dp, colors.outline, shape),
        horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(10.dp).background(colors.primary, CircleShape))
        Box(Modifier.size(10.dp).background(colors.onSurface, CircleShape))
    }
}

internal val ThemeMode.label: Int
    get() = when (this) {
        ThemeMode.SYSTEM -> R.string.theme_system
        ThemeMode.LIGHT -> R.string.theme_light
        ThemeMode.DARK -> R.string.theme_dark
        ThemeMode.AMOLED -> R.string.theme_amoled
        ThemeMode.GRAPHITE -> R.string.theme_graphite
        ThemeMode.WARM_LIGHT -> R.string.theme_warm_light
        ThemeMode.COVER_FOCUS -> R.string.theme_cover_focus
        ThemeMode.CONTROL_DECK -> R.string.theme_control_deck
    }

internal fun NowPlayingLayout.label(): Int = when (this) {
    NowPlayingLayout.STANDARD -> R.string.now_playing_layout_standard
    NowPlayingLayout.MINIMAL -> R.string.now_playing_layout_minimal
    NowPlayingLayout.EXPANDED -> R.string.now_playing_layout_expanded
}

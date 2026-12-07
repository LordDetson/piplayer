package io.github.lorddetson.piplayer.ui.settings

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.lorddetson.piplayer.PiPlayerApplication
import io.github.lorddetson.piplayer.R
import io.github.lorddetson.piplayer.identification.FingerprintStage
import io.github.lorddetson.piplayer.identification.IdentificationServices
import io.github.lorddetson.piplayer.identification.provider.ProviderId
import io.github.lorddetson.piplayer.identification.provider.ProviderStatus
import io.github.lorddetson.piplayer.library.Library
import io.github.lorddetson.piplayer.library.values.LegacyEncoding
import io.github.lorddetson.piplayer.library.values.LegacyEncodings
import io.github.lorddetson.piplayer.nativelib.taglib.Id3v1WritePolicy
import io.github.lorddetson.piplayer.settings.AppLanguage
import io.github.lorddetson.piplayer.settings.AppLanguageChange
import io.github.lorddetson.piplayer.settings.AppLanguageSettings
import io.github.lorddetson.piplayer.settings.Appearance
import io.github.lorddetson.piplayer.settings.AppearanceSettings
import io.github.lorddetson.piplayer.settings.ArtworkShapePreset
import io.github.lorddetson.piplayer.settings.CustomTheme
import io.github.lorddetson.piplayer.settings.CustomThemesSettings
import io.github.lorddetson.piplayer.settings.CustomThemeWrite
import io.github.lorddetson.piplayer.settings.HiddenFiles
import io.github.lorddetson.piplayer.settings.LibraryRowRole
import io.github.lorddetson.piplayer.settings.LibrarySettings
import io.github.lorddetson.piplayer.settings.NowPlayingLayout
import io.github.lorddetson.piplayer.settings.ProtectedField
import io.github.lorddetson.piplayer.settings.SurfaceShapePreset
import io.github.lorddetson.piplayer.settings.TagWritingOptions
import io.github.lorddetson.piplayer.settings.TagWritingSettings
import io.github.lorddetson.piplayer.settings.ThemeMode
import io.github.lorddetson.piplayer.settings.ThemeLayoutOrientation
import io.github.lorddetson.piplayer.settings.ThemeApplyResult
import io.github.lorddetson.piplayer.settings.ThemeApplyUndo
import io.github.lorddetson.piplayer.settings.ThemeFontFileImport
import io.github.lorddetson.piplayer.settings.ThemeFontFiles
import io.github.lorddetson.piplayer.settings.ThemeFontSelection
import io.github.lorddetson.piplayer.settings.ThemePackageCodec
import io.github.lorddetson.piplayer.settings.ThemePackageRead
import io.github.lorddetson.piplayer.settings.ThemePackageShare
import io.github.lorddetson.piplayer.settings.ThemeUndoResult
import io.github.lorddetson.piplayer.settings.ThemeVariantSave
import io.github.lorddetson.piplayer.settings.configuration.ConfigurationPreviewResult
import io.github.lorddetson.piplayer.settings.configuration.ConfigurationStore
import io.github.lorddetson.piplayer.settings.configuration.ConfigurationTooLargeException
import io.github.lorddetson.piplayer.settings.configuration.ConfigurationUndo
import io.github.lorddetson.piplayer.settings.configuration.ConfigurationWriteResult
import io.github.lorddetson.piplayer.tagging.write.TagCoverPreset
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** The Settings screen's state (docs/library.md §3.6). */
class SettingsViewModel(application: Application) : AndroidViewModel(application) {

    private val appearance = AppearanceSettings(application)
    private val customThemes = CustomThemesSettings(application)
    private val library = LibrarySettings(application)
    private val tagWriting = TagWritingSettings(application)

    private val languageUpdates = Mutex()
    private val selectedLanguage = MutableStateFlow(AppLanguageSettings.read(application))
    internal val languageChoice: StateFlow<AppLanguage> = selectedLanguage

    internal fun refreshLanguage() {
        selectedLanguage.value = AppLanguageSettings.read(getApplication<Application>())
    }

    internal fun setLanguage(language: AppLanguage, recreate: () -> Unit, onSaveFailed: suspend () -> Unit) {
        viewModelScope.launch {
            val application = getApplication<PiPlayerApplication>()
            val change = languageUpdates.withLock {
                AppLanguageSettings.set(application, language).also {
                    if (it != AppLanguageChange.FAILED) refreshLanguage()
                }
            }
            when (change) {
                AppLanguageChange.RECREATE -> {
                    application.applyLegacyLanguage()
                    recreate()
                }
                AppLanguageChange.FAILED -> onSaveFailed()
                AppLanguageChange.UNCHANGED, AppLanguageChange.APPLIED -> Unit
            }
        }
    }

    internal val tagWritingOptions: StateFlow<TagWritingOptions> =
        tagWriting.options.stateIn(viewModelScope, SharingStarted.Eagerly, TagWritingOptions())

    internal fun setId3v1Policy(policy: Id3v1WritePolicy) {
        viewModelScope.launch { tagWriting.setId3v1(policy) }
    }

    internal fun setCoverPreset(preset: TagCoverPreset) {
        viewModelScope.launch { tagWriting.setCover(preset) }
    }

    private val appearanceChoices = ThemeLayoutOrientation.entries.associateWith { orientation ->
        lazy {
            appearance.appearance(orientation).stateIn(viewModelScope, SharingStarted.Eagerly, appearance.read(orientation))
        }
    }

    internal fun appearanceChoice(orientation: ThemeLayoutOrientation): StateFlow<Appearance> =
        appearanceChoices.getValue(orientation).value

    private val themeFontFiles = ThemeFontFiles(application)
    private val themeEditor = MutableStateFlow<ThemeEditorDraft?>(null)
    private var themeFontRead: Job? = null
    internal val themeEditorDraft: StateFlow<ThemeEditorDraft?> = themeEditor

    internal fun openThemeEditor(source: Appearance) {
        if (themeEditor.value == null) themeEditor.value = ThemeEditorDraft(source)
    }

    internal fun dismissThemeEditor() {
        val draft = themeEditor.value ?: return
        if (draft.saving) return
        themeEditor.value = null
        themeFontRead?.cancel()
        themeFontRead = null
        discardDraftFont(draft.ownedFontFile)
    }

    internal fun nameTheme(name: String) = editTheme { it.copy(name = name) }

    internal fun setThemeColor(role: ThemeColorRole, input: String?) = editTheme { draft ->
        draft.copy(colors = draft.colors + (role to draft.colors.getValue(role).edit(input)))
    }

    internal fun setThemeAutomaticText(enabled: Boolean) = editTheme { it.copy(automaticText = enabled) }

    internal fun selectSurfaceShape(shape: SurfaceShapePreset) = editTheme { it.copy(shapes = it.shapes.copy(surface = shape)) }

    internal fun selectArtworkShape(shape: ArtworkShapePreset) = editTheme { it.copy(shapes = it.shapes.copy(artwork = shape)) }

    internal fun setLibraryRowRoleVisible(role: LibraryRowRole, visible: Boolean) = editTheme {
        it.copy(libraryRows = it.libraryRows.withVisibility(role, visible))
    }

    private fun editTheme(change: (ThemeEditorDraft) -> ThemeEditorDraft) {
        val draft = themeEditor.value?.takeUnless(ThemeEditorDraft::saving) ?: return
        themeEditor.value = change(draft).copy(saveError = null)
    }

    internal fun selectThemeFont(font: ThemeFontSelection) {
        val draft = themeEditor.value ?: return
        if (draft.saving || draft.fontOperation != null || draft.font == font || font is ThemeFontSelection.Imported) return
        themeEditor.value = draft.copy(font = font, ownedFontFile = null, fontError = null, saveError = null)
        discardDraftFont(draft.ownedFontFile)
    }

    internal fun beginThemeFontImport(identity: Any): Boolean {
        val draft = themeEditor.value ?: return false
        if (draft.identity !== identity || draft.saving || draft.fontOperation != null) return false
        themeEditor.value = draft.copy(fontOperation = ThemeFontOperation.PICKING, fontError = null)
        return true
    }

    internal fun themeFontPickerUnavailable(identity: Any) {
        val draft = currentFontOperation(identity, ThemeFontOperation.PICKING) ?: return
        themeEditor.value = draft.copy(fontOperation = null, fontError = R.string.theme_font_unreadable)
    }

    internal fun finishThemeFontImport(identity: Any, uri: Uri?) {
        val draft = currentFontOperation(identity, ThemeFontOperation.PICKING) ?: return
        if (uri == null) {
            themeEditor.value = draft.copy(fontOperation = null)
            return
        }
        themeEditor.value = draft.copy(fontOperation = ThemeFontOperation.COPYING)
        themeFontRead = viewModelScope.launch {
            val result = themeFontFiles.import(uri)
            val current = currentFontOperation(identity, ThemeFontOperation.COPYING)
            if (result is ThemeFontFileImport.Saved) {
                if (current == null) {
                    discardDraftFont(result.font.fileName)
                    return@launch
                }
                themeEditor.value = current.copy(
                    font = result.font, ownedFontFile = result.font.fileName, fontOperation = null, saveError = null,
                )
                discardDraftFont(current.ownedFontFile)
            } else if (current != null) {
                val error = when (result) {
                    ThemeFontFileImport.InvalidFont -> R.string.theme_font_invalid
                    ThemeFontFileImport.TooLarge -> R.string.theme_font_too_large
                    else -> R.string.theme_font_unreadable
                }
                themeEditor.value = current.copy(fontOperation = null, fontError = error)
            }
        }
    }

    private fun currentFontOperation(identity: Any, operation: ThemeFontOperation): ThemeEditorDraft? =
        themeEditor.value?.takeIf { it.identity === identity && it.fontOperation == operation }

    internal fun saveThemeEditor() {
        val draft = themeEditor.value?.takeIf(ThemeEditorDraft::canSave) ?: return
        themeEditor.value = draft.copy(saving = true, saveError = null)
        val theme = CustomTheme(draft.name, draft.source.theme, draft.palette, draft.font)
        // An accepted write owns the file even if Settings was removed while DataStore was committing.
        themeEditorWrites.launch {
            val result = appearance.saveThemeVariant(draft.source, theme, draft.shapes, draft.libraryRows)
            if (result == ThemeVariantSave.SAVED) draft.ownedFontFile?.let { themeFontFiles.adopt(it) }
            val current = themeEditor.value
            if (current == null || current.identity !== draft.identity) {
                if (result != ThemeVariantSave.SAVED) draft.ownedFontFile?.let { themeFontFiles.discard(it) }
                return@launch
            }
            if (result == ThemeVariantSave.SAVED) {
                themeEditor.value = null
            } else {
                val error = if (result == ThemeVariantSave.SOURCE_CHANGED) R.string.theme_editor_source_changed
                    else R.string.theme_editor_save_failed
                themeEditor.value = current.copy(saving = false, saveError = error)
            }
        }
    }

    private fun discardDraftFont(fileName: String?) {
        if (fileName != null) themeEditorWrites.launch { themeFontFiles.discard(fileName) }
    }

    private val themeDocuments = application.contentResolver
    private val themePackage = MutableStateFlow<ThemePackageState>(ThemePackageState.Idle)
    private val lastThemeImport = MutableStateFlow<ThemeApplyUndo?>(null)
    internal val themePackageState: StateFlow<ThemePackageState> = themePackage
    internal val themePackageUndo: StateFlow<ThemeApplyUndo?> = lastThemeImport
    internal val savedThemes: Flow<List<CustomTheme>> = customThemes.state.map { it.themes }

    internal fun selectSavedTheme(id: String) = workWithThemePackage {
        if (customThemes.select(id) == CustomThemeWrite.STORED) ThemePackageState.Idle
        else ThemePackageState.Notice(R.string.theme_package_apply_failed)
    }

    internal fun openThemePackage(uri: Uri) = workWithThemePackage {
        val result = withContext(Dispatchers.IO) {
            try {
                val decoded = themeDocuments.openInputStream(uri)?.use(ThemePackageCodec::decode) ?: ThemePackageRead.Unreadable
                if (decoded is ThemePackageRead.Loaded && !appearance.canPreviewThemePackage(decoded.theme)) {
                    ThemePackageRead.Invalid
                } else decoded
            } catch (_: IOException) {
                ThemePackageRead.Unreadable
            } catch (_: SecurityException) {
                ThemePackageRead.Unreadable
            }
        }
        when (result) {
            is ThemePackageRead.Loaded -> ThemePackageState.Preview(result.theme)
            ThemePackageRead.Invalid -> ThemePackageState.Notice(R.string.theme_package_invalid)
            ThemePackageRead.UnsupportedVersion -> ThemePackageState.Notice(R.string.theme_package_version)
            ThemePackageRead.TooLarge -> ThemePackageState.Notice(R.string.theme_package_too_large)
            ThemePackageRead.Unreadable -> ThemePackageState.Notice(R.string.theme_package_open_failed)
        }
    }

    internal fun exportThemePackage(uri: Uri) = workWithThemePackage {
        val export = appearance.exportThemePackage { getApplication<Application>().getString(it.label) }
        val written = withContext(Dispatchers.IO) {
            try {
                val bytes = ThemePackageCodec.encode(export)
                themeDocuments.openOutputStream(uri, "wt")?.use { it.write(bytes) } != null
            } catch (_: IOException) {
                false
            } catch (_: SecurityException) {
                false
            } catch (_: IllegalArgumentException) {
                false
            }
        }
        if (written) ThemePackageState.Notice(R.string.theme_package_exported, error = false)
        else ThemePackageState.Notice(R.string.theme_package_export_failed)
    }

    internal suspend fun shareThemePackage(
        whenResumed: suspend (() -> Unit) -> Unit,
        launchChooser: (Intent) -> Unit,
    ) {
        if (themePackage.value == ThemePackageState.Working) return
        themePackage.value = ThemePackageState.Working
        var prepared: ThemePackageShare.Prepared? = null
        var launched = false
        var result: ThemePackageState = ThemePackageState.Idle
        try {
            withContext(Dispatchers.IO) {
                val application = getApplication<Application>()
                val snapshot = appearance.exportThemePackage { application.getString(it.label) }
                prepared = ThemePackageShare.prepare(application, ThemePackageCodec.encode(snapshot))
            }
            val share = checkNotNull(prepared)
            whenResumed {
                launchChooser(share.chooser)
                launched = true
            }
        } catch (failure: Exception) {
            when (failure) {
                is IOException, is SecurityException, is IllegalArgumentException, is ActivityNotFoundException ->
                    result = ThemePackageState.Notice(R.string.theme_package_share_failed)
                else -> throw failure
            }
        } finally {
            try {
                prepared?.let { share ->
                    withContext(NonCancellable + Dispatchers.IO) { ThemePackageShare.finish(share, launched) }
                }
            } finally {
                themePackage.value = result
            }
        }
    }

    internal fun cancelThemePackagePreview() {
        if (themePackage.value is ThemePackageState.Preview) themePackage.value = ThemePackageState.Idle
    }

    internal fun applyThemePackage() {
        val (theme) = themePackage.value as? ThemePackageState.Preview ?: return
        workWithThemePackage {
            when (val result = appearance.applyCustomTheme(
                theme = CustomTheme(theme.name, theme.base, theme.palette),
                layout = theme.layout,
                panel = theme.panel,
                player = theme.player,
                miniPlayer = theme.miniPlayer,
                navigation = theme.navigation,
                canvases = theme.canvases,
                shapes = theme.shapes,
                libraryRows = theme.libraryRows,
                landscape = theme.landscape,
            )) {
                is ThemeApplyResult.Applied -> {
                    lastThemeImport.value = result.undo
                    ThemePackageState.Idle
                }
                ThemeApplyResult.InvalidTheme -> ThemePackageState.Notice(R.string.theme_package_invalid)
                ThemeApplyResult.WriteFailed -> ThemePackageState.Notice(R.string.theme_package_apply_failed)
            }
        }
    }

    internal fun undoThemePackage() {
        val undo = lastThemeImport.value ?: return
        workWithThemePackage {
            val result = appearance.undoCustomTheme(undo)
            if (result != ThemeUndoResult.WRITE_FAILED) lastThemeImport.value = null
            when (result) {
                ThemeUndoResult.RESTORED -> ThemePackageState.Idle
                ThemeUndoResult.STALE -> ThemePackageState.Notice(R.string.theme_package_changed)
                ThemeUndoResult.WRITE_FAILED -> ThemePackageState.Notice(R.string.theme_package_apply_failed)
            }
        }
    }

    private fun workWithThemePackage(work: suspend () -> ThemePackageState) {
        if (themePackage.value == ThemePackageState.Working) return
        themePackage.value = ThemePackageState.Working
        viewModelScope.launch { themePackage.value = work() }
    }

    private val configurationStore = ConfigurationStore(application)
    private val configurationDocuments = application.contentResolver
    private val configuration = MutableStateFlow<ConfigurationSettingsState>(ConfigurationSettingsState.Idle)
    private var stagedConfigurationExport: ByteArray? = null
    private val lastConfigurationImport = MutableStateFlow<ConfigurationUndo?>(null)
    private val recreateForConfiguration = MutableStateFlow(false)
    internal val configurationRecreation: StateFlow<Boolean> = recreateForConfiguration
    internal val configurationState: StateFlow<ConfigurationSettingsState> = configuration
    internal val configurationUndo: StateFlow<ConfigurationUndo?> = lastConfigurationImport

    internal fun configurationPickerUnavailable() {
        stagedConfigurationExport = null
        configuration.value = ConfigurationSettingsState.Notice(R.string.configuration_picker_unavailable)
    }

    internal fun beginConfigurationImportPicker(): Boolean {
        if (!configuration.value.canStart) return false
        configuration.value = ConfigurationSettingsState.PickingImport
        return true
    }

    internal fun openConfiguration(uri: Uri?) {
        val state = configuration.value
        // The Activity Result registry can restore a pending picker result into a fresh ViewModel.
        if (state != ConfigurationSettingsState.PickingImport && state != ConfigurationSettingsState.Idle) return
        if (uri == null) {
            configuration.value = ConfigurationSettingsState.Idle
            return
        }
        workWithConfiguration {
            val result = withConfigurationDocument<ConfigurationPreviewResult>(ConfigurationPreviewResult.Unreadable) {
                configurationDocuments.openInputStream(uri)?.use { configurationStore.preview(it) }
                    ?: ConfigurationPreviewResult.Unreadable
            }
            configuration.value = when (result) {
                is ConfigurationPreviewResult.Ready -> ConfigurationSettingsState.Preview(result.preview)
                ConfigurationPreviewResult.Invalid -> ConfigurationSettingsState.Notice(R.string.configuration_invalid)
                ConfigurationPreviewResult.UnsupportedVersion -> ConfigurationSettingsState.Notice(R.string.configuration_version)
                ConfigurationPreviewResult.TooLarge -> ConfigurationSettingsState.Notice(R.string.configuration_too_large)
                ConfigurationPreviewResult.Unreadable -> ConfigurationSettingsState.Notice(R.string.configuration_unreadable)
            }
        }
    }

    internal fun prepareConfigurationExport() {
        if (!configuration.value.canStart) return
        workWithConfiguration {
            try {
                stagedConfigurationExport = withConfigurationDocument<ByteArray?>(null, configurationStore::export)
                configuration.value = if (stagedConfigurationExport != null) ConfigurationSettingsState.ExportReady
                else ConfigurationSettingsState.Notice(R.string.configuration_export_failed)
            } catch (_: ConfigurationTooLargeException) {
                configuration.value = ConfigurationSettingsState.Notice(R.string.configuration_export_too_large)
            }
        }
    }

    internal fun beginConfigurationExportPicker(): Boolean {
        if (configuration.value != ConfigurationSettingsState.ExportReady) return false
        configuration.value = ConfigurationSettingsState.PickingExport
        return true
    }

    internal fun finishConfigurationExport(uri: Uri?) {
        val state = configuration.value
        if (state != ConfigurationSettingsState.PickingExport && state != ConfigurationSettingsState.Idle) return
        val bytes = stagedConfigurationExport
        stagedConfigurationExport = null
        if (uri == null) {
            configuration.value = ConfigurationSettingsState.Idle
            return
        }
        if (bytes == null) {
            configuration.value = ConfigurationSettingsState.Notice(R.string.configuration_export_interrupted)
            return
        }
        workWithConfiguration {
            val written = withConfigurationDocument(false) {
                configurationDocuments.openOutputStream(uri, "wt")?.use { it.write(bytes) } != null
            }
            configuration.value = if (written) {
                ConfigurationSettingsState.Notice(R.string.configuration_exported, error = false)
            } else {
                ConfigurationSettingsState.Notice(R.string.configuration_export_failed)
            }
        }
    }

    internal fun cancelConfigurationPreview() {
        if (configuration.value is ConfigurationSettingsState.Preview) configuration.value = ConfigurationSettingsState.Idle
    }

    internal fun applyConfiguration() {
        val preview = (configuration.value as? ConfigurationSettingsState.Preview)?.configuration ?: return
        workWithConfiguration {
            publishConfigurationResult(configurationStore.apply(preview))
        }
    }

    internal fun undoConfiguration() {
        if (!configuration.value.canStart) return
        val undo = lastConfigurationImport.value ?: return
        workWithConfiguration {
            val result = configurationStore.undo(undo)
            if (result != ConfigurationWriteResult.WriteFailed) lastConfigurationImport.value = null
            publishConfigurationResult(result)
        }
    }

    private fun workWithConfiguration(work: suspend () -> Unit) {
        if (configuration.value == ConfigurationSettingsState.Working) return
        configuration.value = ConfigurationSettingsState.Working
        viewModelScope.launch { work() }
    }

    private fun publishConfigurationResult(result: ConfigurationWriteResult) {
        when (result) {
            is ConfigurationWriteResult.Applied -> {
                lastConfigurationImport.value = result.undo
                configuration.value = ConfigurationSettingsState.Notice(R.string.configuration_applied, error = false)
                refreshConfigurationLanguage(result.languageChange)
            }
            is ConfigurationWriteResult.Restored -> {
                configuration.value = ConfigurationSettingsState.Notice(R.string.configuration_restored, error = false)
                refreshConfigurationLanguage(result.languageChange)
            }
            ConfigurationWriteResult.NoChanges -> {
                configuration.value = ConfigurationSettingsState.Notice(R.string.configuration_no_changes, error = false)
            }
            ConfigurationWriteResult.Stale -> configuration.value = ConfigurationSettingsState.Notice(R.string.configuration_stale)
            ConfigurationWriteResult.Invalid -> configuration.value = ConfigurationSettingsState.Notice(R.string.configuration_invalid)
            ConfigurationWriteResult.WriteFailed -> {
                configuration.value = ConfigurationSettingsState.Notice(R.string.configuration_write_failed)
            }
        }
    }

    private fun refreshConfigurationLanguage(change: AppLanguageChange) {
        refreshLanguage()
        if (change == AppLanguageChange.RECREATE) {
            getApplication<PiPlayerApplication>().applyLegacyLanguage()
            recreateForConfiguration.value = true
        }
    }

    internal fun takeConfigurationRecreation(): Boolean = recreateForConfiguration.compareAndSet(true, false)

    private suspend fun <T> withConfigurationDocument(fallback: T, work: suspend () -> T): T = withContext(Dispatchers.IO) {
        try {
            work()
        } catch (_: IOException) {
            fallback
        } catch (_: SecurityException) {
            fallback
        } catch (size: ConfigurationTooLargeException) {
            throw size
        } catch (_: IllegalArgumentException) {
            fallback
        } catch (_: UnsupportedOperationException) {
            fallback
        }
    }

    override fun onCleared() {
        stagedConfigurationExport = null
        val draft = themeEditor.value
        themeEditor.value = null
        themeFontRead?.cancel()
        themeFontRead = null
        if (draft?.saving == false) discardDraftFont(draft.ownedFontFile)
        super.onCleared()
    }

    fun setTheme(mode: ThemeMode) {
        viewModelScope.launch { appearance.setTheme(mode) }
    }

    internal fun setNowPlayingLayout(layout: NowPlayingLayout, source: Appearance) {
        viewModelScope.launch { appearance.setNowPlayingLayout(layout, source.themeId, source.orientation) }
    }

    fun setNowPlayingMoodBackground(enabled: Boolean) {
        viewModelScope.launch { appearance.setNowPlayingMoodBackground(enabled) }
    }

    val hiddenFiles: StateFlow<HiddenFiles> =
        library.hiddenFiles.stateIn(viewModelScope, SharingStarted.Eagerly, library.readHiddenFiles())

    fun setShowSystemSounds(show: Boolean) {
        viewModelScope.launch { library.setShowSystemSounds(show) }
    }

    fun setShowRecordings(show: Boolean) {
        viewModelScope.launch { library.setShowRecordings(show) }
    }

    fun setMinLengthSeconds(seconds: Int) {
        viewModelScope.launch { library.setMinLengthSeconds(seconds) }
    }

    /** The manual choice of the legacy encoding, null for Automatic (docs/library.md §5.7). */
    val legacyEncoding: StateFlow<LegacyEncoding?> =
        library.legacyEncoding.stateIn(viewModelScope, SharingStarted.Eagerly, runBlocking { library.readLegacyEncoding() })

    /** The code pages this device can decode. */
    val availableLegacyEncodings: List<LegacyEncoding> = LegacyEncodings.available()

    /** Stores the choice; the library follows it without a read of any file (docs/library.md §5.7). */
    fun setLegacyEncoding(encoding: LegacyEncoding?) {
        viewModelScope.launch { library.setLegacyEncoding(encoding) }
    }

    private val onlineGate = (application as PiPlayerApplication).onlineGate
    private val identification = onlineGate.settings

    /**
     * The choices: the switch shows the gate itself, which closes at once on off and stays closed after a failed off,
     * and shows it again once the answers have ended. The gate is read when any of them changes, so that the end of an
     * Enable never arrives with the gate as it was before.
     */
    private val choices: Flow<IdentificationPrivacyState> = combine(
        onlineGate.open,
        identification.needsDisclosure,
        identification.protectedFields,
        onlineGate.settled,
    ) { _, needsDisclosure, protectedFields, settled ->
        IdentificationPrivacyState(
            lookupsOn = onlineGate.isOpen(),
            needsDisclosure = needsDisclosure,
            protectedFields = protectedFields,
            answersSettled = settled,
        )
    }

    /** The providers' status, off the main thread: the first use of the services builds their HTTP client. */
    private val providers: Flow<List<ProviderState>> = flow {
        val services = IdentificationServices.of(application)
        val noKey = services.fingerprintStage is FingerprintStage.Unavailable
        emitAll(
            combine(
                services.status(ProviderId.ACOUSTID),
                services.status(ProviderId.MUSICBRAINZ),
                services.status(ProviderId.COVER_ART_ARCHIVE),
            ) { acoustId, musicBrainz, coverArtArchive ->
                listOf(if (noKey) ProviderState.NoKey else acoustId.shown, musicBrainz.shown, coverArtArchive.shown)
            },
        )
    }.flowOn(Dispatchers.Default)

    /** Settings, "Identification and privacy" (TI §9); the choices are read at once, as the other settings are. */
    val identificationPrivacy: StateFlow<IdentificationPrivacyState> =
        combine(choices, providers.onStart { emit(List(3) { ProviderState.Ready }) }) { state, (acoustId, musicBrainz, caa) ->
            state.copy(acoustId = acoustId, musicBrainz = musicBrainz, coverArtArchive = caa)
        }.stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            runBlocking {
                onlineGate.awaitLoaded()
                choices.first()
            },
        )

    /**
     * The answers to the disclosure and the setting, through the app's gate, which closes at once on Not now and off.
     * They outlive the screen, so that leaving it at once cannot cut a write short.
     */
    fun enableOnlineLookups() {
        consentWrites.launch { onlineGate.enable() }
    }

    fun notNow() {
        consentWrites.launch { onlineGate.notNow() }
    }

    fun turnOffOnlineLookups() {
        consentWrites.launch { onlineGate.turnOff() }
    }

    fun setProtected(field: ProtectedField, protected: Boolean) {
        viewModelScope.launch { identification.setProtected(field, protected) }
    }

    /** Looks for new and changed files now (docs/library.md §5.6). */
    fun refreshLibrary() = Library.refresh(getApplication())

    /** Has the tag pass read every file again; lists keep what they show meanwhile (docs/library.md §5.6). */
    fun readAllTagsAgain() {
        viewModelScope.launch { Library.readAllTagsAgain(getApplication()) }
    }

    /** Builds the library database anew, keeping user data (docs/library.md §8.5); it outlives the screen. */
    fun rebuildLibrary() {
        val app = getApplication<Application>()
        rebuilds.launch { Library.rebuild(app) }
    }

    private companion object {
        val rebuilds = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        /** Immediate: a turn-off closes the gate within the tap that asked for it. */
        val consentWrites = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val themeEditorWrites = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

        val ProviderStatus.shown: ProviderState
            get() = when (this) {
                ProviderStatus.Active -> ProviderState.Ready
                is ProviderStatus.Stopped -> ProviderState.Stopped(reason)
            }
    }
}

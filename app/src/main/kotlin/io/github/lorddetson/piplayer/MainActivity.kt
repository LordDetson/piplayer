package io.github.lorddetson.piplayer

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.rememberNavBackStack
import io.github.lorddetson.piplayer.settings.Appearance
import io.github.lorddetson.piplayer.settings.AppearanceSettings
import io.github.lorddetson.piplayer.settings.AppLanguageSettings
import io.github.lorddetson.piplayer.settings.ThemeFontSelection
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import io.github.lorddetson.piplayer.playback.OpenWith
import io.github.lorddetson.piplayer.ui.PiPlayerApp
import io.github.lorddetson.piplayer.ui.Places
import io.github.lorddetson.piplayer.ui.SongsRoute
import io.github.lorddetson.piplayer.ui.customization.LocalUiEditorDrafts
import io.github.lorddetson.piplayer.ui.customization.UiEditorDrafts
import io.github.lorddetson.piplayer.ui.customization.currentThemeLayoutOrientation
import io.github.lorddetson.piplayer.ui.customization.themeLayoutOrientation
import io.github.lorddetson.piplayer.ui.player.PlayerViewModel
import io.github.lorddetson.piplayer.ui.theme.PiPlayerTheme
import io.github.lorddetson.piplayer.ui.theme.ThemeWindow

class MainActivity : ComponentActivity() {

    private val playerViewModel: PlayerViewModel by viewModels()
    private val uiEditorDrafts by viewModels<UiEditorDrafts>()
    private val identification by viewModels<IdentificationRequestViewModel>()
    private var pickerState = IdentificationPickerState.IDLE
    private var readyForIdentificationPicker = false
    private val identificationPicker = activityResultRegistry.register(
        IDENTIFICATION_PICKER_KEY,
        this,
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        pickerState = pickerState.completed(selected = uri != null)
        if (uri != null) identification.submit(uri)
        launchPendingIdentificationPicker()
    }

    private lateinit var initialAppearance: Appearance

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase)
        // Read before the first frame, so that the app never starts in the other theme (docs/library.md §3.6).
        initialAppearance = AppearanceSettings(newBase).read(newBase.resources.configuration.themeLayoutOrientation())
        AppLanguageSettings.configurationOverride(newBase, ThemeWindow.override(initialAppearance.theme))
            ?.let(::applyOverrideConfiguration)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeWindow.remember(this, initialAppearance.theme)
        // The configuration's night mode follows the choice, so the bars' automatic style does too.
        enableEdgeToEdge()
        pickerState = IdentificationPickerState.restore(savedInstanceState?.getString(IDENTIFICATION_PICKER_STATE))
        super.onCreate(savedInstanceState)
        LauncherShortcuts.publish(this)
        val appearanceSettings = AppearanceSettings(this)
        setContent {
            val backStack = rememberNavBackStack(SongsRoute)
            val orientation = currentThemeLayoutOrientation()
            val appearanceFlow = remember(orientation) { appearanceSettings.appearance(orientation) }
            val appearance by appearanceFlow.collectAsStateWithLifecycle(initialAppearance)
            LaunchedEffect(appearance.themeId) { uiEditorDrafts.retainTheme(appearance.themeId) }
            LaunchedEffect(appearance.theme) {
                ThemeWindow.follow(this@MainActivity, appearance.theme, initialAppearance.theme)
            }
            PiPlayerTheme(
                mode = appearance.theme,
                palette = appearance.customTheme?.palette,
                font = appearance.customTheme?.font ?: ThemeFontSelection.System,
                shapes = appearance.shapes,
                libraryRows = appearance.libraryRows,
            ) {
                // Test tags double as resource IDs, so that the checks of the release build find elements by them
                // (docs/library.md §2.2).
                Box(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
                    CompositionLocalProvider(LocalUiEditorDrafts provides uiEditorDrafts) {
                        PiPlayerApp(
                            playerViewModel,
                            nowPlayingLayout = appearance.nowPlayingLayout,
                            backStack = backStack,
                            nowPlayingMoodBackground = appearance.nowPlayingMoodBackground,
                            identificationRequests = identification.results,
                        )
                    }
                }
            }
        }
        if (savedInstanceState == null) openFrom(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(IDENTIFICATION_PICKER_STATE, pickerState.name)
    }

    override fun onPostResume() {
        super.onPostResume()
        readyForIdentificationPicker = true
        launchPendingIdentificationPicker()
    }

    override fun onPause() {
        readyForIdentificationPicker = false
        super.onPause()
    }

    /** The activity is singleTop, so the next file or shortcut can arrive in the same activity. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openFrom(intent)
    }

    private fun openFrom(intent: Intent?) {
        if (intent == null) return
        when (intent.action) {
            Intent.ACTION_SEND -> {
                identification.submit(SharedAudio.uri(intent))
                return
            }
            Intent.ACTION_MAIN -> {
                if (intent.hasCategory(Intent.CATEGORY_LAUNCHER) &&
                    intent.getBooleanExtra(LauncherShortcuts.EXTRA_IDENTIFY_FILE, false)
                ) {
                    pickerState = pickerState.requested()
                    launchPendingIdentificationPicker()
                    return
                }
            }
        }
        val uris = OpenWith.uris(intent)
        if (uris.isNotEmpty()) playerViewModel.open(uris)
        Places.of(intent)?.let(Places::request)
    }

    private fun launchPendingIdentificationPicker() {
        if (!readyForIdentificationPicker || pickerState != IdentificationPickerState.PENDING) return
        pickerState = pickerState.opened()
        try {
            identificationPicker.launch(SharedAudio.mimeTypes)
        } catch (_: ActivityNotFoundException) {
            pickerState = IdentificationPickerState.IDLE
            identification.submit(null)
        }
    }

    private companion object {
        const val IDENTIFICATION_PICKER_KEY = "piplayer.identificationPicker"
        const val IDENTIFICATION_PICKER_STATE = "identificationPickerState"
    }
}

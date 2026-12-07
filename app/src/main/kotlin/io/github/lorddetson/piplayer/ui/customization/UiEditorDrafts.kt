package io.github.lorddetson.piplayer.ui.customization

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.lorddetson.piplayer.settings.ThemeLayoutOrientation
import io.github.lorddetson.piplayer.settings.UiCanvasLayout
import io.github.lorddetson.piplayer.settings.UiGestureProfile
import io.github.lorddetson.piplayer.settings.UiSurface

@Composable
internal fun currentThemeLayoutOrientation(): ThemeLayoutOrientation =
    LocalConfiguration.current.themeLayoutOrientation()

internal fun Configuration.themeLayoutOrientation(): ThemeLayoutOrientation =
    if (orientation == Configuration.ORIENTATION_LANDSCAPE) {
        ThemeLayoutOrientation.LANDSCAPE
    } else ThemeLayoutOrientation.PORTRAIT

internal val LocalUiEditorDrafts = staticCompositionLocalOf<UiEditorDrafts?> { null }

/** Drafts live with the activity's ViewModel, including while the other orientation is on screen. */
internal class UiEditorDrafts : ViewModel() {
    private val drafts = mutableMapOf<Triple<String, UiSurface, ThemeLayoutOrientation>, UiEditorDraft>()
    val scope get() = viewModelScope

    fun draft(themeId: String, surface: UiSurface, orientation: ThemeLayoutOrientation): UiEditorDraft =
        drafts.getOrPut(Triple(themeId, surface, orientation), ::UiEditorDraft)

    fun retainTheme(themeId: String) { drafts.keys.removeAll { it.first != themeId } }
}

internal class UiEditorDraft {
    val session = mutableStateOf<EditSession?>(null)
    val selected = mutableStateOf<String?>(null)
    val saving = mutableStateOf(false)
    val inspector = mutableStateOf<UiComponentInspectorDraft?>(null)
    val picked = mutableStateOf<Set<String>?>(null)
    val gestureEditor = mutableStateOf<UiGestureEditorDraft?>(null)
    val gestureDraft = mutableStateOf<UiGestureProfile?>(null)

    fun clear() {
        session.value = null
        selected.value = null
        inspector.value = null
        picked.value = null
        gestureEditor.value = null
        gestureDraft.value = null
    }
}

internal data class EditSession(
    val initial: UiCanvasLayout,
    val draft: UiCanvasLayout,
    val anchored: Boolean,
    val previousOverrides: UiCanvasLayout?,
    val storedLayout: UiCanvasLayout?,
    val storedProfile: UiGestureProfile,
    val reset: Boolean = false,
)

package io.github.lorddetson.piplayer.settings

import androidx.datastore.preferences.core.Preferences

/** Identifies the visible layout when an edit starts. */
enum class ThemeLayoutOrientation {
    PORTRAIT,
    LANDSCAPE;

    internal fun storageId(themeId: String): String = when (this) {
        PORTRAIT -> themeId
        LANDSCAPE -> "$themeId$LANDSCAPE_SUFFIX"
    }

    internal fun stockPanelThemeId(preferences: Preferences, themeId: String): String =
        if (this == LANDSCAPE && CustomThemesSettings.isValidId(themeId)) {
            CustomThemesSettings.themeForId(preferences, themeId)?.base?.stored ?: themeId
        } else themeId

    internal companion object {
        private const val LANDSCAPE_SUFFIX = "_landscape"

        fun themeId(storageId: String): String = storageId.removeSuffix(LANDSCAPE_SUFFIX)
    }
}

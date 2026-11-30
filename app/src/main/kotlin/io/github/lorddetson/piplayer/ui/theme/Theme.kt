package io.github.lorddetson.piplayer.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.lorddetson.piplayer.settings.ArtworkShapePreset
import io.github.lorddetson.piplayer.settings.LibraryRowOptions
import io.github.lorddetson.piplayer.settings.SurfaceShapePreset
import io.github.lorddetson.piplayer.settings.ThemeFontSelection
import io.github.lorddetson.piplayer.settings.ThemeMode
import io.github.lorddetson.piplayer.settings.ThemePalette
import io.github.lorddetson.piplayer.settings.ThemeShapes

internal val LocalLibraryRowOptions = staticCompositionLocalOf { LibraryRowOptions() }
private val LocalArtworkShape = staticCompositionLocalOf { ArtworkShapePreset.STOCK }

private val squareCorner = RoundedCornerShape(0.dp)
private val squareSurfaces = Shapes(squareCorner, squareCorner, squareCorner, squareCorner, squareCorner)
private val roundedSurfaces = Shapes(
    RoundedCornerShape(10.dp),
    RoundedCornerShape(16.dp),
    RoundedCornerShape(24.dp),
    RoundedCornerShape(32.dp),
    RoundedCornerShape(40.dp),
)
private val stockSurfaces = Shapes()
private val roundedArtwork = RoundedCornerShape(percent = 25)

@Composable
internal fun artworkShape(stock: Shape): Shape = when (LocalArtworkShape.current) {
    ArtworkShapePreset.STOCK -> stock
    ArtworkShapePreset.SQUARE -> RectangleShape
    ArtworkShapePreset.ROUNDED -> roundedArtwork
    ArtworkShapePreset.CIRCLE -> CircleShape
}

/** Applies the appearance settings to Material 3 and the app's artwork and library rows. */
@Composable
fun PiPlayerTheme(
    mode: ThemeMode = ThemeMode.SYSTEM,
    palette: ThemePalette? = null,
    font: ThemeFontSelection? = null,
    shapes: ThemeShapes = ThemeShapes(),
    libraryRows: LibraryRowOptions = LibraryRowOptions(),
    content: @Composable () -> Unit,
) {
    val darkTheme = mode.isDark(isSystemInDarkTheme())
    val context = LocalContext.current
    val colorScheme = builtInColorScheme(mode) ?: when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> darkColorScheme()
        else -> lightColorScheme()
    }
    CompositionLocalProvider(
        LocalArtworkShape provides shapes.artwork,
        LocalLibraryRowOptions provides libraryRows,
    ) {
        MaterialTheme(
            colorScheme = palette?.applyTo(colorScheme) ?: colorScheme,
            typography = if (font == null) MaterialTheme.typography else themeTypography(font),
            shapes = when (shapes.surface) {
                SurfaceShapePreset.STOCK -> stockSurfaces
                SurfaceShapePreset.SQUARE -> squareSurfaces
                SurfaceShapePreset.ROUNDED -> roundedSurfaces
            },
            content = content,
        )
    }
}

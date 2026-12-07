package io.github.lorddetson.piplayer.settings

import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import io.github.lorddetson.piplayer.settings.configuration.documentObject
import io.github.lorddetson.piplayer.settings.configuration.documentString
import io.github.lorddetson.piplayer.settings.configuration.errorShape
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

enum class SurfaceShapePreset(val id: String) {
    STOCK("stock"), SQUARE("square"), ROUNDED("rounded");
}

enum class ArtworkShapePreset(val id: String) {
    STOCK("stock"), SQUARE("square"), ROUNDED("rounded"), CIRCLE("circle");
}

enum class LibraryRowRole(val id: String) {
    ARTWORK("artwork"), ARTIST("artist"), DURATION("duration"), YEAR("year"),
    ALBUM_COUNT("album_count"), TRACK_COUNT("track_count");
}

data class ThemeShapes(
    val surface: SurfaceShapePreset = SurfaceShapePreset.STOCK,
    val artwork: ArtworkShapePreset = ArtworkShapePreset.STOCK,
) {
    internal val isStock: Boolean get() = surface == SurfaceShapePreset.STOCK && artwork == ArtworkShapePreset.STOCK
}

data class LibraryRowOptions(val hidden: Set<LibraryRowRole> = emptySet()) {
    internal fun withVisibility(role: LibraryRowRole, visible: Boolean): LibraryRowOptions =
        copy(hidden = if (visible) hidden - role else hidden + role)
}

internal object ThemeOptionsJson {
    fun writeShapes(shapes: ThemeShapes): JsonObject = buildJsonObject {
        if (shapes.surface != SurfaceShapePreset.STOCK) put("surface", shapes.surface.id)
        if (shapes.artwork != ArtworkShapePreset.STOCK) put("artwork", shapes.artwork.id)
    }

    fun readShapes(json: JsonElement): ThemeShapes {
        val fields = json.documentObject("surface", "artwork")
        return ThemeShapes(
            surface = fields["surface"]?.let { field ->
                val id = field.documentString()
                SurfaceShapePreset.entries.firstOrNull { it.id == id } ?: errorShape()
            } ?: SurfaceShapePreset.STOCK,
            artwork = fields["artwork"]?.let { field ->
                val id = field.documentString()
                ArtworkShapePreset.entries.firstOrNull { it.id == id } ?: errorShape()
            } ?: ArtworkShapePreset.STOCK,
        )
    }

    fun writeLibraryRows(rows: LibraryRowOptions): JsonObject = buildJsonObject {
        put("hidden", JsonArray(LibraryRowRole.entries.filter { it in rows.hidden }.map { JsonPrimitive(it.id) }))
    }

    fun readLibraryRows(json: JsonElement): LibraryRowOptions {
        val fields = json.documentObject("hidden")
        val ids = fields["hidden"] ?: return LibraryRowOptions()
        require(ids is JsonArray && ids.size <= LibraryRowRole.entries.size)
        val roles = ids.map { field ->
            val id = field.documentString()
            LibraryRowRole.entries.firstOrNull { it.id == id } ?: errorShape()
        }
        val hidden = roles.toSet()
        require(hidden.size == roles.size)
        return LibraryRowOptions(hidden)
    }
}

internal object ThemeOptionsSettings {
    fun shapesKey(themeId: String, orientation: ThemeLayoutOrientation = ThemeLayoutOrientation.PORTRAIT) =
        stringPreferencesKey("theme_shapes_${orientation.storageId(themeId)}")
    fun libraryRowsKey(themeId: String, orientation: ThemeLayoutOrientation = ThemeLayoutOrientation.PORTRAIT) =
        stringPreferencesKey("theme_library_rows_${orientation.storageId(themeId)}")

    fun savedShapes(preferences: Preferences, themeId: String, orientation: ThemeLayoutOrientation = ThemeLayoutOrientation.PORTRAIT): ThemeShapes? =
        read(preferences[shapesKey(themeId, orientation)], ThemeOptionsJson::readShapes)

    fun savedLibraryRows(preferences: Preferences, themeId: String, orientation: ThemeLayoutOrientation = ThemeLayoutOrientation.PORTRAIT): LibraryRowOptions? =
        read(preferences[libraryRowsKey(themeId, orientation)], ThemeOptionsJson::readLibraryRows)

    fun storeShapes(preferences: MutablePreferences, themeId: String, shapes: ThemeShapes?, orientation: ThemeLayoutOrientation = ThemeLayoutOrientation.PORTRAIT) {
        val key = shapesKey(themeId, orientation)
        if (shapes == null || shapes.isStock) preferences.remove(key)
        else preferences[key] = ThemeOptionsJson.writeShapes(shapes).toString()
    }

    fun storeLibraryRows(preferences: MutablePreferences, themeId: String, rows: LibraryRowOptions?, orientation: ThemeLayoutOrientation = ThemeLayoutOrientation.PORTRAIT) {
        val key = libraryRowsKey(themeId, orientation)
        if (rows == null || rows.hidden.isEmpty()) preferences.remove(key)
        else preferences[key] = ThemeOptionsJson.writeLibraryRows(rows).toString()
    }

    private fun <T> read(value: String?, decode: (JsonElement) -> T): T? = try {
        value?.let { decode(Json.parseToJsonElement(it)) }
    } catch (_: IllegalArgumentException) {
        null
    }
}

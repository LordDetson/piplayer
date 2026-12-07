package io.github.lorddetson.piplayer.settings.equalizer

import io.github.lorddetson.piplayer.settings.configuration.documentBoolean
import io.github.lorddetson.piplayer.settings.configuration.documentObject
import io.github.lorddetson.piplayer.settings.configuration.documentString
import io.github.lorddetson.piplayer.settings.configuration.errorShape
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal fun equalizerJson(options: EqualizerOptions): JsonObject {
    require(options.isValid)
    return buildJsonObject {
        put("enabled", options.enabled)
        put("bassDb", options.bassDb)
        put("trebleDb", options.trebleDb)
        put("preampDb", options.preampDb)
        put("limiterEnabled", options.limiterEnabled)
        put("curve", buildJsonObject {
            when (val curve = options.curve) {
                is EqualizerCurve.GraphicBands -> {
                    put("type", "graphicBands")
                    put("gainsDb", JsonArray(curve.gainsDb.map(::JsonPrimitive)))
                }
                is EqualizerCurve.Parametric -> {
                    put("type", "parametric")
                    put("filters", JsonArray(curve.filters.map { filter ->
                        buildJsonObject {
                            put("type", filter.type.name)
                            put("frequencyHz", filter.frequencyHz)
                            put("gainDb", filter.gainDb)
                            filter.q?.let { put("q", it) }
                            filter.bandwidthOctaves?.let { put("bandwidthOctaves", it) }
                            put("enabled", filter.enabled)
                        }
                    }))
                }
                is EqualizerCurve.GraphicResponse -> {
                    put("type", "graphicResponse")
                    put("points", JsonArray(curve.points.map { point ->
                        buildJsonObject {
                            put("frequencyHz", point.frequencyHz)
                            put("gainDb", point.gainDb)
                        }
                    }))
                }
            }
        })
    }
}

internal fun readEqualizer(value: JsonElement): EqualizerOptions {
    val fields = value.documentObject("enabled", "bassDb", "trebleDb", "preampDb", "limiterEnabled", "curve")
    val curve = fields.required("curve").documentObject("type", "gainsDb", "filters", "points")
    return EqualizerOptions(
        enabled = fields.required("enabled").documentBoolean(),
        bassDb = fields.required("bassDb").documentFloat(),
        trebleDb = fields.required("trebleDb").documentFloat(),
        preampDb = fields.required("preampDb").documentFloat(),
        limiterEnabled = fields.required("limiterEnabled").documentBoolean(),
        curve = when (curve.required("type").documentString()) {
            "graphicBands" -> {
                require(curve.keys == setOf("type", "gainsDb"))
                EqualizerCurve.GraphicBands(curve.array("gainsDb").map(JsonElement::documentFloat))
            }
            "parametric" -> {
                require(curve.keys == setOf("type", "filters"))
                EqualizerCurve.Parametric(curve.array("filters").map { item ->
                    val filter = item.documentObject("type", "frequencyHz", "gainDb", "q", "enabled", "bandwidthOctaves")
                    EqualizerFilter(
                        EqualizerFilterType.valueOf(filter.required("type").documentString()),
                        filter.required("frequencyHz").documentFloat(),
                        filter.required("gainDb").documentFloat(),
                        q = filter["q"]?.documentFloat(),
                        enabled = filter.required("enabled").documentBoolean(),
                        bandwidthOctaves = filter["bandwidthOctaves"]?.documentFloat(),
                    )
                })
            }
            "graphicResponse" -> {
                require(curve.keys == setOf("type", "points"))
                EqualizerCurve.GraphicResponse(curve.array("points").map { item ->
                    val point = item.documentObject("frequencyHz", "gainDb")
                    EqualizerPoint(point.required("frequencyHz").documentFloat(), point.required("gainDb").documentFloat())
                })
            }
            else -> errorShape()
        },
    ).also { require(it.isValid) }
}

internal fun equalizerPresetJson(preset: EqualizerPreset): JsonObject {
    require(preset.isValid)
    return buildJsonObject {
        put("id", preset.id)
        put("name", preset.name)
        put("equalizer", equalizerJson(preset.options))
    }
}

internal fun readEqualizerPreset(value: JsonElement): EqualizerPreset {
    val fields = value.documentObject("id", "name", "equalizer")
    return EqualizerPreset(
        fields.required("id").documentString(),
        fields.required("name").documentString(),
        readEqualizer(fields.required("equalizer")),
    ).also { require(it.isValid) }
}

private fun JsonObject.required(key: String) = this[key] ?: errorShape()
private fun JsonObject.array(key: String) = required(key) as? JsonArray ?: errorShape()

private fun JsonElement.documentFloat(): Float {
    val value = this as? JsonPrimitive ?: errorShape()
    require(!value.isString)
    return value.content.toFloatOrNull()?.takeIf(Float::isFinite) ?: errorShape()
}

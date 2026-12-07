package io.github.lorddetson.piplayer.settings.equalizer

import io.github.lorddetson.piplayer.settings.configuration.ConfigurationJsonReader
import io.github.lorddetson.piplayer.settings.configuration.documentInt
import io.github.lorddetson.piplayer.settings.configuration.documentObject
import io.github.lorddetson.piplayer.settings.configuration.documentString
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import kotlin.math.pow
import kotlin.math.sqrt
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal sealed interface EqualizerFileResult {
    data class Loaded(val options: EqualizerOptions, val preset: EqualizerPreset? = null) : EqualizerFileResult
    data object Invalid : EqualizerFileResult
    data object UnsupportedVersion : EqualizerFileResult
    data object TooLarge : EqualizerFileResult
    data object Unreadable : EqualizerFileResult
}

internal object EqualizerPresetFiles {
    const val MAX_BYTES = 128 * 1024
    private const val FORMAT = "piplayer-equalizer"
    private const val VERSION = 1

    fun export(preset: EqualizerPreset): ByteArray = (buildJsonObject {
        put("format", FORMAT)
        put("version", VERSION)
        put("preset", equalizerPresetJson(preset))
    }.toString() + "\n").encodeToByteArray()

    /** Reads one opaque document. The caller owns the stream. */
    fun read(source: InputStream): EqualizerFileResult = try {
        val bytes = ByteArray(MAX_BYTES + 1)
        var length = 0
        while (length < bytes.size) {
            val count = source.read(bytes, length, bytes.size - length)
            if (count < 0) break
            if (count > 0) {
                length += count
            } else {
                val byte = source.read()
                if (byte < 0) break
                bytes[length++] = byte.toByte()
            }
        }
        if (length > MAX_BYTES) {
            EqualizerFileResult.TooLarge
        } else {
            val text = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes, 0, length))
                .toString().removePrefix("\uFEFF").trim()
            if (text.startsWith('{')) readPreset(text) else readApo(text)
        }
    } catch (_: CharacterCodingException) {
        EqualizerFileResult.Invalid
    } catch (_: IllegalArgumentException) {
        EqualizerFileResult.Invalid
    } catch (_: IOException) {
        EqualizerFileResult.Unreadable
    } catch (_: SecurityException) {
        EqualizerFileResult.Unreadable
    }

    private fun readPreset(text: String): EqualizerFileResult {
        val document = ConfigurationJsonReader(text).read()
        require(document["format"]?.documentString() == FORMAT)
        if (requireNotNull(document["version"]).documentInt() != VERSION) return EqualizerFileResult.UnsupportedVersion
        val root = document.documentObject("format", "version", "preset")
        val preset = readEqualizerPreset(requireNotNull(root["preset"]))
        return EqualizerFileResult.Loaded(preset.options, preset)
    }

    private fun readApo(text: String): EqualizerFileResult.Loaded {
        val filters = mutableListOf<EqualizerFilter>()
        var graphic: EqualizerCurve.GraphicResponse? = null
        var preamp = 0.0
        var hasPreamp = false
        var filterCount = 0
        for (line in text.lineSequence().map { it.substringBefore('#').trim() }.filter(String::isNotEmpty)) {
            val separator = line.indexOf(':')
            require(separator >= 0)
            val key = line.substring(0, separator).trim()
            val arguments = line.substring(separator + 1).trim().replace(',', '.')
            when {
                key.equals("Preamp", ignoreCase = true) -> {
                    val value = requireNotNull(PREAMP.matchEntire(arguments)).groupValues[1].toDouble()
                    require(value.isFinite())
                    preamp += value
                    require(preamp.isFinite())
                    hasPreamp = true
                }
                key.equals("GraphicEQ", ignoreCase = true) -> {
                    require(graphic == null && filters.isEmpty())
                    val parts = arguments.removeSuffix(";").split(';', limit = EqualizerOptions.MAX_POINTS + 1)
                    require(parts.size <= EqualizerOptions.MAX_POINTS)
                    graphic = EqualizerCurve.GraphicResponse(parts.map { part ->
                        val (frequency, gain) = requireNotNull(POINT.matchEntire(part.trim())).destructured
                        EqualizerPoint(frequency.toFloat(), gain.toFloat())
                    }.sortedBy(EqualizerPoint::frequencyHz))
                }
                FILTER_KEY.matches(key) -> {
                    require(++filterCount <= EqualizerOptions.MAX_FILTERS)
                    if (!OFF_NONE.matches(arguments)) {
                        require(graphic == null)
                        filters += readFilter(arguments)
                    }
                }
                else -> throw IllegalArgumentException("Unsupported EQ statement")
            }
        }
        require(graphic != null || filters.isNotEmpty() || hasPreamp)
        val curve = graphic ?: EqualizerCurve.Parametric(filters.toList())
        val options = EqualizerOptions(enabled = true, preampDb = preamp.toFloat(), curve = curve)
        require(options.isValid)
        return EqualizerFileResult.Loaded(options)
    }

    private fun readFilter(arguments: String): EqualizerFilter {
        val (state, code, slope, frequency, gain, q, bandwidth, decay) =
            requireNotNull(FILTER.matchEntire(arguments)).destructured
        val suppliedType = when (code.uppercase()) {
            "PEQ", "MODAL" -> EqualizerFilterType.PK
            "LPQ" -> EqualizerFilterType.LP
            "HPQ" -> EqualizerFilterType.HP
            else -> EqualizerFilterType.valueOf(code.uppercase())
        }
        // REW's Modal export supplies the actual filter Q separately from this design annotation.
        require(decay.isEmpty() || code.equals("Modal", ignoreCase = true) &&
            decay.toDouble().let { it.isFinite() && it > 0 })
        require(suppliedType.usesGain == gain.isNotEmpty())
        require(slope.isEmpty() || suppliedType.isShelf && q.isEmpty() && bandwidth.isEmpty())
        require(bandwidth.isEmpty() || !suppliedType.isShelf)
        val gainDb = gain.toFloatOrNull() ?: 0f
        val quality = when {
            bandwidth.isNotEmpty() -> null
            q.isNotEmpty() -> q.toFloat()
            suppliedType.isShelf -> shelfQuality(gainDb, if (slope.isEmpty()) 0.9 else slope.toDouble() / 12)
            suppliedType == EqualizerFilterType.NO -> 30f
            suppliedType == EqualizerFilterType.PK || suppliedType == EqualizerFilterType.AP ->
                throw IllegalArgumentException("Filter requires Q or bandwidth")
            else -> sqrt(0.5).toFloat()
        }
        val type = when {
            slope.isNotEmpty() || q.isNotEmpty() -> suppliedType
            // APO only treats LS/HS as corner shelves when their shape is explicit.
            suppliedType == EqualizerFilterType.LS -> EqualizerFilterType.LSC
            suppliedType == EqualizerFilterType.HS -> EqualizerFilterType.HSC
            else -> suppliedType
        }
        return EqualizerFilter(
            type, frequency.replace("\u00A0", "").toFloat(), gainDb, quality, state.equals("ON", ignoreCase = true),
            bandwidthOctaves = bandwidth.toFloatOrNull(),
        )
    }

    /** The Audio EQ Cookbook's conversion from the shelf slope parameter S to Q. */
    private fun shelfQuality(gain: Float, slope: Double): Float {
        require(slope.isFinite() && slope > 0)
        val amplitude = 10.0.pow(gain / 40.0)
        return (1 / sqrt((amplitude + 1 / amplitude) * (1 / slope - 1) + 2)).toFloat()
    }

    private const val NUMBER = """[+-]?(?:[0-9]+(?:\.[0-9]*)?|\.[0-9]+)(?:[eE][+-]?[0-9]+)?"""
    private const val GROUPED_FREQUENCY = """[+-]?[0-9]{1,3}(?:\u00A0[0-9]{3})++(?:\.[0-9]+)?"""
    private val PREAMP = Regex("""($NUMBER)\s*dB""", RegexOption.IGNORE_CASE)
    private val POINT = Regex("""($NUMBER)\s+($NUMBER)""")
    private val FILTER_KEY = Regex("""Filter(?:\s+[0-9]+)?""", RegexOption.IGNORE_CASE)
    private val OFF_NONE = Regex("""OFF\s+None""", RegexOption.IGNORE_CASE)
    private val FILTER = Regex(
        """(ON|OFF)\s+([A-Za-z]+)(?:\s+($NUMBER)\s*dB)?\s+Fc\s+($NUMBER|$GROUPED_FREQUENCY)\s*H\s*z""" +
            """(?:\s+Gain\s+($NUMBER)\s*dB)?(?:\s+(?:Q\s+($NUMBER)|BW\s+Oct\s+($NUMBER)))?""" +
            """(?:\s+T60\s+target\s+($NUMBER)\s*ms)?""",
        RegexOption.IGNORE_CASE,
    )
}

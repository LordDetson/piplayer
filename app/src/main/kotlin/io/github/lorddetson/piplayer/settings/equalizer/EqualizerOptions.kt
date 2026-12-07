package io.github.lorddetson.piplayer.settings.equalizer

internal data class EqualizerOptions(
    val enabled: Boolean = false,
    val bassDb: Float = 0f,
    val trebleDb: Float = 0f,
    val preampDb: Float = 0f,
    val limiterEnabled: Boolean = true,
    val curve: EqualizerCurve = EqualizerCurve.GraphicBands(List(BAND_FREQUENCIES_HZ.size) { 0f }),
) {
    val isValid: Boolean
        get() = bassDb in TONE_RANGE && trebleDb in TONE_RANGE && preampDb in PREAMP_RANGE &&
            when (val shape = curve) {
                is EqualizerCurve.GraphicBands -> shape.gainsDb.size == BAND_FREQUENCIES_HZ.size &&
                    shape.gainsDb.all { it in GAIN_RANGE }
                is EqualizerCurve.Parametric -> shape.filters.size <= MAX_FILTERS && shape.filters.all { it.isValid }
                is EqualizerCurve.GraphicResponse ->
                    shape.points.size in 1..MAX_POINTS && shape.points.all { it.isValid } &&
                        shape.points.zipWithNext().all { (left, right) -> left.frequencyHz < right.frequencyHz }
            }

    companion object {
        val BAND_FREQUENCIES_HZ = listOf(31.25f, 62.5f, 125f, 250f, 500f, 1_000f, 2_000f, 4_000f, 8_000f, 16_000f)
        val FREQUENCY_RANGE = 10f..24_000f
        val TONE_RANGE = -15f..15f
        val GAIN_RANGE = -24f..24f
        val PREAMP_RANGE = -60f..24f
        val Q_RANGE = 0.1f..20f
        val BANDWIDTH_RANGE = 0.05f..6f
        const val MAX_FILTERS = 128
        const val MAX_POINTS = 512
    }
}

internal sealed interface EqualizerCurve {
    data class GraphicBands(val gainsDb: List<Float>) : EqualizerCurve
    data class Parametric(val filters: List<EqualizerFilter>) : EqualizerCurve
    data class GraphicResponse(val points: List<EqualizerPoint>) : EqualizerCurve
}

internal data class EqualizerFilter(
    val type: EqualizerFilterType,
    val frequencyHz: Float,
    val gainDb: Float,
    val q: Float? = null,
    val enabled: Boolean = true,
    val bandwidthOctaves: Float? = null,
) {
    val isValid: Boolean
        get() = frequencyHz in EqualizerOptions.FREQUENCY_RANGE && gainDb in EqualizerOptions.GAIN_RANGE &&
            (type.usesGain || gainDb == 0f) &&
            if (bandwidthOctaves == null) {
                q != null && q in type.qRange
            } else {
                q == null && !type.isShelf && bandwidthOctaves in EqualizerOptions.BANDWIDTH_RANGE
            }
}

internal enum class EqualizerFilterType {
    PK, LSC, HSC, LS, HS, LP, HP, BP, NO, AP;

    val isCornerShelf: Boolean get() = this == LS || this == HS
    val isShelf: Boolean get() = isCornerShelf || this == LSC || this == HSC
    val usesGain: Boolean get() = this == PK || isShelf
    val qRange: ClosedFloatingPointRange<Float>
        get() = if (this == NO) EqualizerOptions.Q_RANGE.start..30f else EqualizerOptions.Q_RANGE
}

internal data class EqualizerPoint(val frequencyHz: Float, val gainDb: Float) {
    val isValid: Boolean
        get() = frequencyHz in EqualizerOptions.FREQUENCY_RANGE && gainDb in EqualizerOptions.GAIN_RANGE
}

internal data class EqualizerPreset(val id: String, val name: String, val options: EqualizerOptions) {
    val isValid: Boolean
        get() = idPattern.matches(id) && isValidName(name) && options.isValid

    companion object {
        private val idPattern = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")

        fun isValidName(name: String): Boolean =
            name.length in 1..80 && name == name.trim() && name.none(Char::isISOControl) &&
                Charsets.UTF_8.newEncoder().canEncode(name)
    }
}

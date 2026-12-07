package io.github.lorddetson.piplayer.playback

import io.github.lorddetson.piplayer.settings.equalizer.EqualizerCurve
import io.github.lorddetson.piplayer.settings.equalizer.EqualizerFilter
import io.github.lorddetson.piplayer.settings.equalizer.EqualizerFilterType
import io.github.lorddetson.piplayer.settings.equalizer.EqualizerOptions
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sinh
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Rate-specific recipes are immutable and can be prepared before the render thread sees new settings. */
internal class PreparedEqualizer(
    val options: EqualizerOptions = EqualizerOptions(),
    private val programs: EqualizerPrograms = EqualizerPrograms(options.curve),
) {
    suspend fun updated(next: EqualizerOptions, activeRate: Int): PreparedEqualizer {
        if (next == options) return this
        val prepared = PreparedEqualizer(next, if (next.curve == options.curve) programs else EqualizerPrograms(next.curve))
        if (next.enabled && prepared.programs.hasGraphicResponse) {
            withContext(Dispatchers.Default) {
                prepared.programs.response(44_100)
                prepared.programs.response(48_000)
                if (activeRate > 0) prepared.programs.response(activeRate)
            }
        }
        return prepared
    }

    fun prepareRate(sampleRate: Int) {
        if (options.enabled) programs.response(sampleRate)
    }

    fun program(sampleRate: Int): EqualizerProgram = EqualizerProgram.compile(options, sampleRate, programs.response(sampleRate))
}

internal class EqualizerPrograms(curve: EqualizerCurve) {
    private val graphic = (curve as? EqualizerCurve.GraphicResponse)?.takeUnless { it.isFlat() }
    private val commonRates = ConcurrentHashMap<Int, GraphicResponseFir>()
    @Volatile private var otherRate: Pair<Int, GraphicResponseFir>? = null

    val hasGraphicResponse: Boolean get() = graphic != null

    fun response(sampleRate: Int): GraphicResponseFir? {
        val points = graphic?.points ?: return null
        return if (sampleRate == 44_100 || sampleRate == 48_000) {
            commonRates.computeIfAbsent(sampleRate) { GraphicResponseFir.design(points, it) }
        } else {
            otherRate?.takeIf { it.first == sampleRate }?.second ?: GraphicResponseFir.design(points, sampleRate).also {
                // Limit the cache when a queue contains files with arbitrary sample rates.
                otherRate = sampleRate to it
            }
        }
    }
}

internal class EqualizerProgram private constructor(
    private val sections: List<Biquad>,
    private val response: GraphicResponseFir?,
    private val preamp: Double,
    private val limiterRelease: Double,
) {
    fun stream(channels: Int): Stream = Stream(channels)

    inner class Stream(channels: Int) {
        private val biquads = sections.map { it.stream(channels) }.toTypedArray()
        private val fir = response?.stream(channels)
        private var limiterGain = 1.0

        /** One full frame in PCM16 units, with floating-point headroom until the sink quantizes it. */
        fun process(frame: DoubleArray, replayGain: Double) {
            val gain = replayGain * preamp
            for (channel in frame.indices) frame[channel] *= gain
            for (section in biquads) section.process(frame)
            silenceNonFiniteSamples(frame)
            if (fir != null) {
                fir.process(frame)
                silenceNonFiniteSamples(frame)
            }
            if (limiterRelease == 0.0) return

            var peak = 1.0
            for (sample in frame) {
                val magnitude = if (sample >= 0.0) sample / Short.MAX_VALUE else sample / Short.MIN_VALUE
                peak = maxOf(peak, magnitude)
            }
            // Immediate attack needs no look-ahead. A shared release preserves the stereo image.
            limiterGain = minOf(1.0 / peak, limiterGain + (1.0 - limiterGain) * limiterRelease)
            if (limiterGain < 1.0) {
                for (channel in frame.indices) frame[channel] *= limiterGain
            }
        }
    }

    companion object {
        fun compile(
            options: EqualizerOptions,
            sampleRate: Int,
            response: GraphicResponseFir? = EqualizerPrograms(options.curve).response(sampleRate),
        ): EqualizerProgram {
            val filters = buildList {
                add(EqualizerFilter(EqualizerFilterType.LSC, 120f, options.bassDb, 0.70710677f))
                add(EqualizerFilter(EqualizerFilterType.HSC, 4_000f, options.trebleDb, 0.70710677f))
                when (val curve = options.curve) {
                    is EqualizerCurve.GraphicBands -> EqualizerOptions.BAND_FREQUENCIES_HZ.zip(curve.gainsDb).forEach { (hz, gain) ->
                        add(EqualizerFilter(EqualizerFilterType.PK, hz, gain, 1.4142135f))
                    }
                    is EqualizerCurve.Parametric -> addAll(curve.filters)
                    is EqualizerCurve.GraphicResponse -> Unit
                }
            }
            val flatResponse = (options.curve as? EqualizerCurve.GraphicResponse)?.takeIf { it.isFlat() }
            val preampDb = options.preampDb.toDouble() + (flatResponse?.points?.first()?.gainDb ?: 0f)
            val release = if (options.limiterEnabled) 1.0 - exp(-1.0 / (0.05 * sampleRate)) else 0.0
            return EqualizerProgram(filters.mapNotNull { Biquad.coefficients(it, sampleRate) }, response, 10.0.pow(preampDb / 20), release)
        }
    }
}

private fun EqualizerCurve.GraphicResponse.isFlat(): Boolean = points.all { it.gainDb == points.first().gainDb }

private fun silenceNonFiniteSamples(frame: DoubleArray) {
    for (channel in frame.indices) if (!frame[channel].isFinite()) frame[channel] = 0.0
}

internal fun Double.pcm16(): Short = when {
    isNaN() -> 0
    this >= Short.MAX_VALUE -> Short.MAX_VALUE
    this <= Short.MIN_VALUE -> Short.MIN_VALUE
    else -> roundToInt().toShort()
}

private class Biquad(
    b0: Double, b1: Double, b2: Double, a0: Double, a1: Double, a2: Double,
) {
    private val b0 = b0 / a0
    private val b1 = b1 / a0
    private val b2 = b2 / a0
    private val a1 = a1 / a0
    private val a2 = a2 / a0

    fun stream(channels: Int): Stream = Stream(channels)

    inner class Stream(channels: Int) {
        private val memory1 = DoubleArray(channels)
        private val memory2 = DoubleArray(channels)

        fun process(frame: DoubleArray) {
            for (channel in frame.indices) {
                val input = frame[channel]
                val rawOutput = b0 * input + memory1[channel]
                val output = rawOutput.withSectionHeadroom()
                val next1 = b1 * input - a1 * output + memory2[channel]
                val next2 = b2 * input - a2 * output
                if (rawOutput.isFinite() && next1.isFinite() && next2.isFinite()) {
                    memory1[channel] = next1.withSectionHeadroom()
                    memory2[channel] = next2.withSectionHeadroom()
                    frame[channel] = output
                } else {
                    memory1[channel] = 0.0
                    memory2[channel] = 0.0
                    frame[channel] = 0.0
                }
            }
        }
    }

    companion object {
        // Resonant stages can multiply exceptionally large transients. Bound the signal and feedback
        // far above PCM full scale while leaving headroom for coefficient multiplication.
        private const val SECTION_CEILING = 1e150

        private fun Double.withSectionHeadroom(): Double = coerceIn(-SECTION_CEILING, SECTION_CEILING)

        fun coefficients(filter: EqualizerFilter, sampleRate: Int): Biquad? {
            if (!filter.enabled || filter.type.usesGain && filter.gainDb == 0f) return null
            val amplitude = 10.0.pow(filter.gainDb / 40.0)
            val frequency = if (filter.type.isCornerShelf) {
                val quality = requireNotNull(filter.q).toDouble()
                val inverseSlope = 1 + (1 / (quality * quality) - 2) / (amplitude + 1 / amplitude)
                val centerFactor = 10.0.pow(abs(filter.gainDb) * inverseSlope / 80)
                if (filter.type == EqualizerFilterType.LS) filter.frequencyHz * centerFactor
                else filter.frequencyHz / centerFactor
            } else {
                filter.frequencyHz.toDouble()
            }
            if (frequency >= sampleRate / 2.0) return null
            val angle = 2 * PI * frequency / sampleRate
            val cosine = cos(angle)
            val sine = sin(angle)
            val alpha = filter.bandwidthOctaves?.let { sine * sinh((ln(2.0) / 2) * it * angle / sine) }
                ?: (sine / (2 * requireNotNull(filter.q)))
            val plus = amplitude + 1
            val minus = amplitude - 1
            val shelfSlope = 2 * sqrt(amplitude) * alpha

            // Bandwidth warping near Nyquist can make alpha arbitrarily large. Scale the
            // polynomials by alpha in that case, before normalization by a0.
            val base = if (alpha > 1) 1 / alpha else 1.0
            val damping = minOf(alpha, 1.0)
            val middle = -2 * cosine * base
            val a0 = base + damping
            val a2 = base - damping
            return when (filter.type) {
                EqualizerFilterType.PK -> Biquad(
                    base + damping * amplitude, middle, base - damping * amplitude,
                    base + damping / amplitude, middle, base - damping / amplitude,
                )
                EqualizerFilterType.LP -> {
                    val edge = base * (1 - cosine) / 2
                    Biquad(edge, 2 * edge, edge, a0, middle, a2)
                }
                EqualizerFilterType.HP -> {
                    val edge = base * (1 + cosine) / 2
                    Biquad(edge, -2 * edge, edge, a0, middle, a2)
                }
                EqualizerFilterType.BP -> Biquad(damping, 0.0, -damping, a0, middle, a2)
                EqualizerFilterType.NO -> Biquad(base, middle, base, a0, middle, a2)
                EqualizerFilterType.AP -> Biquad(a2, middle, a0, a0, middle, a2)
                EqualizerFilterType.LSC, EqualizerFilterType.LS -> Biquad(
                    amplitude * (plus - minus * cosine + shelfSlope),
                    2 * amplitude * (minus - plus * cosine),
                    amplitude * (plus - minus * cosine - shelfSlope),
                    plus + minus * cosine + shelfSlope, -2 * (minus + plus * cosine), plus + minus * cosine - shelfSlope,
                )
                EqualizerFilterType.HSC, EqualizerFilterType.HS -> Biquad(
                    amplitude * (plus + minus * cosine + shelfSlope),
                    -2 * amplitude * (minus + plus * cosine),
                    amplitude * (plus + minus * cosine - shelfSlope),
                    plus - minus * cosine + shelfSlope, 2 * (minus - plus * cosine), plus - minus * cosine - shelfSlope,
                )
            }
        }
    }
}

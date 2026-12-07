package io.github.lorddetson.piplayer.playback

import io.github.lorddetson.piplayer.settings.equalizer.EqualizerCurve
import io.github.lorddetson.piplayer.settings.equalizer.EqualizerFileResult
import io.github.lorddetson.piplayer.settings.equalizer.EqualizerFilter
import io.github.lorddetson.piplayer.settings.equalizer.EqualizerFilterType
import io.github.lorddetson.piplayer.settings.equalizer.EqualizerOptions
import io.github.lorddetson.piplayer.settings.equalizer.EqualizerPoint
import io.github.lorddetson.piplayer.settings.equalizer.EqualizerPresetFiles
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.data.Offset.offset
import org.junit.jupiter.api.Test

class EqualizerProgramTest {
    @Test
    fun signedPreampAndReplayGainAreMultipliedBeforeTheOutputIsLimited() {
        val program = program(preampDb = -6f)
        val stream = program.stream(2)
        val frame = doubleArrayOf(24_000.0, -9_000.0)
        stream.process(frame, replayGain = 2.0)
        assertThat(frame[0]).isCloseTo(48_000 * db(-6.0), offset(1e-8))
        assertThat(frame[1]).isCloseTo(-18_000 * db(-6.0), offset(1e-8))
    }

    @Test
    fun limiterSharesAttenuationAcrossChannelsAndReleasesWithoutOvershooting() {
        val stream = program(preampDb = 12f).stream(2)
        val loud = doubleArrayOf(25_000.0, 5_000.0)
        stream.process(loud, replayGain = 1.0)
        assertThat(loud[0]).isCloseTo(32_767.0, offset(1e-8))
        assertThat(loud[1]).isCloseTo(loud[0] / 5.0, offset(1e-8))

        val quiet = doubleArrayOf(1_000.0, -500.0)
        stream.process(quiet, replayGain = 1.0)
        assertThat(quiet[0]).isBetween(1_310.0, 1_330.0)
        assertThat(quiet[1]).isCloseTo(-quiet[0] / 2.0, offset(1e-8))
        repeat(RATE) {
            quiet[0] = 1_000.0
            quiet[1] = -500.0
            stream.process(quiet, replayGain = 1.0)
        }
        assertThat(quiet[0]).isCloseTo(1_000 * db(12.0), offset(0.1))
    }

    @Test
    fun disablingTheLimiterLeavesHeadroomInTheFloatingPointMix() {
        val options = EqualizerOptions(enabled = true, preampDb = 12f, limiterEnabled = false)
        val frame = doubleArrayOf(20_000.0, -20_000.0)
        EqualizerProgram.compile(options, RATE).stream(2).process(frame, replayGain = 1.0)
        assertThat(frame[0]).isCloseTo(20_000 * db(12.0), offset(1e-8))
        assertThat(frame[1]).isCloseTo(-frame[0], offset(1e-8))
    }

    @Test
    fun maximumResonantShelfCascadeKeepsTheLimiterFiniteAndWithinPcmCeiling() {
        assertResonantShelfCascade(limiterEnabled = true)
    }

    @Test
    fun maximumResonantShelfCascadeKeepsFloatingPointHeadroomWithoutTheLimiter() {
        assertResonantShelfCascade(limiterEnabled = false)
    }

    @Test
    fun unexpectedNonFiniteInputRecoversAndLeavesTheOtherChannelIntact() {
        val options = EqualizerOptions(
            enabled = true,
            curve = EqualizerCurve.Parametric(listOf(EqualizerFilter(EqualizerFilterType.HSC, 100f, 6f, 1f))),
        )
        val program = EqualizerProgram.compile(options, RATE)
        val stereo = program.stream(2)
        val mono = program.stream(1)
        val frame = doubleArrayOf(Double.NaN, 1_000.0)
        val reference = doubleArrayOf(1_000.0)
        mono.process(reference, replayGain = 1.0)
        stereo.process(frame, replayGain = 1.0)
        assertThat(frame).containsExactly(0.0, reference[0])

        reference[0] = 125.0
        frame[0] = 300.0
        frame[1] = reference[0]
        mono.process(reference, replayGain = 1.0)
        stereo.process(frame, replayGain = 1.0)
        assertThat(frame[0]).isFinite().isGreaterThan(0.0)
        assertThat(frame[1]).isEqualTo(reference[0])
    }

    @Test
    fun pcmQuantizationSafelyBoundsExtremeSamplesAndKeepsOrdinaryRounding() {
        assertThat((0.6).pcm16()).isEqualTo(1.toShort())
        assertThat((-0.6).pcm16()).isEqualTo((-1).toShort())
        assertThat(Double.NaN.pcm16()).isEqualTo(0.toShort())
        assertThat(Double.POSITIVE_INFINITY.pcm16()).isEqualTo(Short.MAX_VALUE)
        assertThat(Double.NEGATIVE_INFINITY.pcm16()).isEqualTo(Short.MIN_VALUE)
    }

    @Test
    fun separateShelvesAndGraphicBandsAreAppliedWithoutAnIntermediateClip() {
        val gains = MutableList(10) { 0f }.apply { this[5] = 9f }
        val bands = program(EqualizerCurve.GraphicBands(gains), preampDb = -4f)
        assertThat(response(bands, 1_000)).isCloseTo(5.0, offset(0.06))
        val tone = EqualizerProgram.compile(EqualizerOptions(enabled = true, bassDb = 8f, trebleDb = -8f), RATE)
        assertThat(response(tone, 30)).isCloseTo(8.0, offset(0.15))
        assertThat(response(tone, 16_000)).isCloseTo(-8.0, offset(0.15))
    }

    @Test
    fun parametricFiltersRespectEnabledStateAndSkipFrequenciesBeyondNyquist() {
        val curve = EqualizerCurve.Parametric(listOf(
            EqualizerFilter(EqualizerFilterType.PK, 1_000f, 9f, 3f),
            EqualizerFilter(EqualizerFilterType.PK, 1_000f, -18f, 1f, enabled = false),
            EqualizerFilter(EqualizerFilterType.HSC, 7_000f, 24f, 0.707f),
        ))
        val filtered = program(curve, sampleRate = 8_000)
        assertThat(response(filtered, 1_000, 8_000)).isCloseTo(9.0, offset(0.06))
        assertThat(response(filtered, 3_900, 8_000)).isCloseTo(0.0, offset(0.06))
    }

    @Test
    fun graphicResponseFollowsTheFullLogInterpolatedCurveAtMultipleRates() {
        val points = listOf(20 to 3, 73 to -4, 150 to 2, 650 to 3, 900 to -8, 1180 to 4, 2500 to 1, 15000 to -3)
            .map { (hz, gain) -> EqualizerPoint(hz.toFloat(), gain.toFloat()) }
        val curve = EqualizerCurve.GraphicResponse(points)
        for (rate in listOf(32_000, 48_000, 96_000)) {
            val filter = program(curve, sampleRate = rate)
            for (hz in listOf(44, 120, 650, 900, 1000, 1180, 1800, 6300, 15000)) {
                val upper = points.indexOfFirst { it.frequencyHz >= hz }
                val right = points[upper]
                val left = points[upper - 1]
                val position = ln(hz / left.frequencyHz.toDouble()) / ln(right.frequencyHz / left.frequencyHz.toDouble())
                val expected = left.gainDb + (right.gainDb - left.gainDb) * position
                assertThat(response(filter, hz, rate)).describedAs("${rate} Hz PCM at ${hz} Hz")
                    .isCloseTo(expected, offset(0.45))
            }
        }
    }

    @Test
    fun causalGraphicResponseProducesTheFirstFrameImmediatelyAndAResetDiscardsItsHistory() {
        val program = program(EqualizerCurve.GraphicResponse(
            listOf(EqualizerPoint(80f, 1f), EqualizerPoint(240f, 10f), EqualizerPoint(8_000f, -3f)),
        ))
        val stream = program.stream(2)
        val frame = doubleArrayOf(1_000.0, 0.0)
        stream.process(frame, replayGain = 1.0)
        assertThat(abs(frame[0])).isGreaterThan(100.0)
        assertThat(frame[1]).isEqualTo(0.0)
        frame[0] = 0.0
        stream.process(frame, replayGain = 1.0)
        assertThat(abs(frame[0])).isGreaterThan(0.1)
        assertThat(frame[1]).isEqualTo(0.0)
        frame[0] = 0.0
        program.stream(2).process(frame, replayGain = 1.0)
        assertThat(frame).containsExactly(0.0, 0.0)
    }

    @Test
    fun stereoConvolutionKeepsIndependentChannelsAcrossItsPartitionBoundaries() {
        val curve = EqualizerCurve.GraphicResponse(
            listOf(EqualizerPoint(80f, 1f), EqualizerPoint(240f, 10f), EqualizerPoint(8_000f, -3f)),
        )
        val program = program(curve)
        val stereo = program.stream(2)
        val left = program.stream(1)
        val right = program.stream(1)
        val leftFrame = DoubleArray(1)
        val rightFrame = DoubleArray(1)
        val stereoFrame = DoubleArray(2)
        var maximumError = 0.0
        repeat(10_000) { position ->
            leftFrame[0] = 1000 * sin(2 * PI * 120 * position / RATE)
            rightFrame[0] = if (position == 4_090) 1_000.0 else 0.0
            stereoFrame[0] = leftFrame[0]
            stereoFrame[1] = rightFrame[0]
            left.process(leftFrame, replayGain = 1.0)
            right.process(rightFrame, replayGain = 1.0)
            stereo.process(stereoFrame, replayGain = 1.0)
            maximumError = maxOf(maximumError, abs(stereoFrame[0] - leftFrame[0]), abs(stereoFrame[1] - rightFrame[0]))
        }
        assertThat(maximumError).isLessThan(1e-8)
    }

    @Test
    fun apoOctaveBandwidthWarpsWithThePlaybackRate() {
        val filter = "ON PEQ Fc 12000 Hz Gain 9 dB BW Oct 1.3"
        // Independent complex-frequency evaluation of the Cookbook transfer function.
        assertThat(response(apoProgram(filter, 44_100), 5_000, 44_100)).isCloseTo(2.63712, offset(0.001))
        assertThat(response(apoProgram(filter, RATE), 5_000)).isCloseTo(2.46058, offset(0.001))
    }

    @Test
    fun apoOctaveBandwidthNearNyquistKeepsCoefficientsFinite() {
        val filter = "ON PK Fc 23999 Hz Gain 9 dB BW Oct 3"
        assertThat(response(apoProgram(filter, RATE), 5_000)).isCloseTo(9.0, offset(0.001))
    }

    @Test
    fun apoPassNotchAndAllPassFiltersApplyEvenAtZeroGain() {
        for (rate in listOf(44_100, RATE)) {
            assertThat(response(apoProgram("ON LP Fc 2000 Hz", rate), 2_000, rate)).isCloseTo(-3.0103, offset(0.001))
            assertThat(response(apoProgram("ON HPQ Fc 2000 Hz Q 0.5", rate), 2_000, rate)).isCloseTo(-6.0206, offset(0.001))
            val bandPass = apoProgram("ON BP Fc 2000 Hz Q 4", rate)
            assertThat(response(bandPass, 2_000, rate)).isCloseTo(0.0, offset(0.001))
            assertThat(response(bandPass, 500, rate)).isLessThan(-23.0)
            assertThat(response(apoProgram("ON NO Fc 2000 Hz", rate), 2_000, rate)).isLessThan(-100.0)
            val allPass = apoProgram("ON AP Fc 2000 Hz Q 0.707", rate)
            assertThat(response(allPass, 2_000, rate)).isCloseTo(0.0, offset(0.001))
            val impulse = doubleArrayOf(1.0)
            allPass.stream(1).process(impulse, replayGain = 1.0)
            assertThat(impulse[0]).isCloseTo(if (rate == RATE) 0.690559 else 0.668327, offset(0.00001))
        }
    }

    @Test
    fun apoShelvesDistinguishDefaultMidpointFromExplicitCornerAtBothRates() {
        for (rate in listOf(44_100, RATE)) {
            val centerShelf = apoProgram("ON LS Fc 2000 Hz Gain 12 dB", rate)
            assertThat(response(centerShelf, 2_000, rate)).isCloseTo(6.0, offset(0.001))
            val explicitMidpoint = apoProgram("ON LSC 6 dB Fc 2000 Hz Gain 12 dB", rate)
            assertThat(response(explicitMidpoint, 2_000, rate)).isCloseTo(6.0, offset(0.001))
            val lowCorner = apoProgram("ON LS 6dB Fc 2000 Hz Gain 12 dB", rate)
            assertThat(response(lowCorner, 2_000, rate))
                .isCloseTo(if (rate == RATE) 9.321406 else 9.333772, offset(0.001))
            val highCorner = apoProgram("ON HS 12dB Fc 2000 Hz Gain -12 dB", rate)
            assertThat(response(highCorner, 2_000, rate))
                .isCloseTo(if (rate == RATE) -9.277309 else -9.281367, offset(0.001))
            val highCornerWithQ = apoProgram("ON HS Fc 2000 Hz Gain -12 dB Q 0.70710677", rate)
            assertThat(response(highCornerWithQ, 2_000, rate))
                .isCloseTo(response(highCorner, 2_000, rate), offset(0.001))
        }
    }

    private fun apoProgram(filter: String, sampleRate: Int): EqualizerProgram {
        val result = EqualizerPresetFiles.read("Filter: $filter".byteInputStream()) as EqualizerFileResult.Loaded
        return EqualizerProgram.compile(result.options, sampleRate)
    }

    private fun program(
        curve: EqualizerCurve = EqualizerOptions().curve,
        preampDb: Float = 0f,
        sampleRate: Int = RATE,
    ): EqualizerProgram = EqualizerProgram.compile(EqualizerOptions(enabled = true, preampDb = preampDb, curve = curve), sampleRate)

    private fun assertResonantShelfCascade(limiterEnabled: Boolean) {
        val options = EqualizerOptions(
            enabled = true,
            limiterEnabled = limiterEnabled,
            curve = EqualizerCurve.Parametric(List(128) {
                EqualizerFilter(EqualizerFilterType.HSC, 100f, 24f, 20f)
            }),
        )
        assertThat(options.isValid).isTrue()
        val stream = EqualizerProgram.compile(options, RATE).stream(2)
        val frame = DoubleArray(2)
        var maximum = 0.0
        var minimum = 0.0
        repeat(140_000) { position ->
            frame[0] = 1_000 * sin(2 * PI * 200 * position / RATE)
            frame[1] = 0.0
            stream.process(frame, replayGain = 1.0)
            check(frame[0].isFinite()) { "Limiter enabled=$limiterEnabled: frame $position produced ${frame[0]}" }
            check(frame[1] == 0.0) { "Frame $position changed the silent channel to ${frame[1]}" }
            maximum = maxOf(maximum, frame[0])
            minimum = minOf(minimum, frame[0])
        }
        if (limiterEnabled) {
            assertThat(maximum).isCloseTo(32_767.0, offset(1e-8))
            assertThat(minimum).isCloseTo(-32_768.0, offset(1e-8))
        } else {
            assertThat(maximum).isGreaterThan(32_767.0)
            assertThat(minimum).isLessThan(-32_768.0)
        }
    }

    private fun response(program: EqualizerProgram, hz: Int, sampleRate: Int = RATE): Double {
        val stream = program.stream(1)
        val frame = DoubleArray(1)
        var inputPower = 0.0
        var outputPower = 0.0
        for (index in 0 until sampleRate / 2) {
            val input = 1_000 * sin(2 * PI * hz * index / sampleRate)
            frame[0] = input
            stream.process(frame, replayGain = 1.0)
            if (index >= sampleRate / 4) {
                inputPower += input * input
                outputPower += frame[0] * frame[0]
            }
        }
        return 10 * log10(outputPower / inputPower)
    }

    private fun db(value: Double) = 10.0.pow(value / 20)

    private companion object {
        const val RATE = 48_000
    }
}

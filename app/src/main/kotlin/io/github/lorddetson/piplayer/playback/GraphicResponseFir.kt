package io.github.lorddetson.piplayer.playback

import io.github.lorddetson.piplayer.settings.equalizer.EqualizerPoint
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sin

/** Causal, minimum-phase FIR. The direct head emits every frame before any FFT block fills. */
internal class GraphicResponseFir private constructor(taps: DoubleArray) {
    private val head = taps.copyOf(HEAD_SIZE)
    private val ringMask = taps.lastIndex
    // At offset B, a B-frame input block is ready one frame before its earliest contribution is due.
    private val tail = generateSequence(HEAD_SIZE) { it * 2 }.takeWhile { it < taps.size }
        .map { Partition(taps, it) }.toList()

    fun stream(channels: Int): Stream = Stream(channels)

    inner class Stream(private val channels: Int) {
        // The impulse response is real. Packing two channels as real and imaginary applies it independently to both.
        private val pairs = Array((channels + 1) / 2) { ChannelPair() }

        fun process(frame: DoubleArray) {
            for (index in pairs.indices) {
                val left = index * 2
                val right = left + 1
                pairs[index].process(frame, left, if (right < channels) right else -1)
            }
        }
    }

    private inner class ChannelPair {
        private val recentLeft = DoubleArray(HEAD_SIZE)
        private val recentRight = DoubleArray(HEAD_SIZE)
        private val dueLeft = DoubleArray(ringMask + 1)
        private val dueRight = DoubleArray(ringMask + 1)
        private val blocks = tail.map(::Block).toTypedArray()
        private var position = 0

        fun process(frame: DoubleArray, leftIndex: Int, rightIndex: Int) {
            val left = frame[leftIndex]
            val right = if (rightIndex < 0) 0.0 else frame[rightIndex]
            var history = position and (HEAD_SIZE - 1)
            recentLeft[history] = left
            recentRight[history] = right
            var outputLeft = dueLeft[position]
            var outputRight = dueRight[position]
            dueLeft[position] = 0.0
            dueRight[position] = 0.0
            for (coefficient in head) {
                outputLeft += coefficient * recentLeft[history]
                outputRight += coefficient * recentRight[history]
                history = (history - 1) and (HEAD_SIZE - 1)
            }
            val next = (position + 1) and ringMask
            for (block in blocks) block.push(left, right, next, dueLeft, dueRight, ringMask)
            frame[leftIndex] = outputLeft
            if (rightIndex >= 0) frame[rightIndex] = outputRight
            position = next
        }
    }

    private class Partition(taps: DoubleArray, val size: Int) {
        val transform = FourierTransform.of(2 * size)
        val real = DoubleArray(2 * size)
        val imaginary = DoubleArray(2 * size)

        init {
            taps.copyInto(real, startIndex = size, endIndex = 2 * size)
            transform.apply(real, imaginary)
        }
    }

    private class Block(private val partition: Partition) {
        private val real = DoubleArray(2 * partition.size)
        private val imaginary = DoubleArray(real.size)
        private var filled = 0

        fun push(left: Double, right: Double, next: Int, dueLeft: DoubleArray, dueRight: DoubleArray, mask: Int) {
            real[filled] = left
            imaginary[filled] = right
            if (++filled != partition.size) return
            real.fill(0.0, fromIndex = filled)
            imaginary.fill(0.0, fromIndex = filled)
            partition.transform.apply(real, imaginary)
            for (index in real.indices) {
                val a = real[index]
                val b = imaginary[index]
                val c = partition.real[index]
                val d = partition.imaginary[index]
                real[index] = a * c - b * d
                imaginary[index] = a * d + b * c
            }
            partition.transform.apply(real, imaginary, inverse = true)
            // A B-by-B linear convolution occupies 2B-1 samples.
            for (index in 0 until real.lastIndex) {
                val position = (next + index) and mask
                dueLeft[position] += real[index]
                dueRight[position] += imaginary[index]
            }
            filled = 0
        }
    }

    companion object {
        private const val HEAD_SIZE = 64

        fun design(points: List<EqualizerPoint>, sampleRate: Int): GraphicResponseFir {
            val requiredTaps = (sampleRate / 12).coerceIn(512, 16_384)
            val taps = Integer.highestOneBit(requiredTaps - 1) * 2
            val transformSize = 4 * taps
            val transform = FourierTransform.of(transformSize)
            val real = logSpectrum(points, sampleRate, transformSize)
            val imaginary = DoubleArray(transformSize)
            transform.apply(real, imaginary, inverse = true)
            // Keep the causal real cepstrum so the reconstructed phase is minimum phase.
            for (index in 1 until transformSize / 2) real[index] *= 2
            real.fill(0.0, fromIndex = transformSize / 2 + 1)
            imaginary.fill(0.0)
            transform.apply(real, imaginary)
            for (index in real.indices) {
                val amplitude = exp(real[index])
                val phase = imaginary[index]
                real[index] = amplitude * cos(phase)
                imaginary[index] = amplitude * sin(phase)
            }
            transform.apply(real, imaginary, inverse = true)
            val impulse = real.copyOf(taps)
            val taper = taps * 3 / 4
            for (index in taper until taps) {
                impulse[index] *= (1 + cos(PI * (index - taper) / (taps - 1 - taper))) / 2
            }
            return GraphicResponseFir(impulse)
        }

        private fun logSpectrum(points: List<EqualizerPoint>, sampleRate: Int, size: Int): DoubleArray {
            val gains = DoubleArray(points.size) { points[it].gainDb * ln(10.0) / 20 }
            val frequencies = DoubleArray(points.size) { points[it].frequencyHz.toDouble() }
            val slopes = DoubleArray(points.lastIndex) { index ->
                (gains[index + 1] - gains[index]) / ln(frequencies[index + 1] / frequencies[index])
            }
            val result = DoubleArray(size)
            val width = sampleRate.toDouble() / size
            var upper = 0
            for (bin in 0..size / 2) {
                val from = maxOf(0.0, (bin - 0.5) * width)
                val until = minOf(sampleRate / 2.0, (bin + 0.5) * width)
                var start = from
                var area = 0.0
                // Integrate the log-frequency interpolation over each bin. Even knots between bins contribute.
                while (start < until) {
                    while (upper < frequencies.size && frequencies[upper] <= start) upper++
                    val end = if (upper < frequencies.size) minOf(frequencies[upper], until) else until
                    area += when (upper) {
                        0 -> gains.first() * (end - start)
                        frequencies.size -> gains.last() * (end - start)
                        else -> {
                            val lower = upper - 1
                            val anchor = frequencies[lower]
                            val leftIntegral = start * (ln(start / anchor) - 1)
                            val rightIntegral = end * (ln(end / anchor) - 1)
                            gains[lower] * (end - start) + slopes[lower] * (rightIntegral - leftIntegral)
                        }
                    }
                    start = end
                }
                result[bin] = area / (until - from)
                if (bin != 0) result[size - bin] = result[bin]
            }
            return result
        }
    }
}

private class FourierTransform(private val size: Int) {
    private val reversed = IntArray(size) { Integer.reverse(it) ushr (32 - Integer.numberOfTrailingZeros(size)) }
    private val cosine = DoubleArray(size / 2) { cos(2 * PI * it / size) }
    private val sine = DoubleArray(size / 2) { sin(2 * PI * it / size) }

    fun apply(real: DoubleArray, imaginary: DoubleArray, inverse: Boolean = false) {
        for (index in 0 until size) {
            val swap = reversed[index]
            if (swap <= index) continue
            val a = real[index]
            val b = imaginary[index]
            real[index] = real[swap]
            imaginary[index] = imaginary[swap]
            real[swap] = a
            imaginary[swap] = b
        }
        val sign = if (inverse) 1 else -1
        var length = 2
        while (length <= size) {
            val half = length / 2
            val step = size / length
            var start = 0
            while (start < size) {
                for (offset in 0 until half) {
                    val index = start + offset
                    val other = index + half
                    val weight = offset * step
                    val a = real[index]
                    val b = imaginary[index]
                    val c = real[other]
                    val d = imaginary[other]
                    val x = cosine[weight]
                    val y = sign * sine[weight]
                    val rotatedReal = c * x - d * y
                    val rotatedImaginary = c * y + d * x
                    real[index] = a + rotatedReal
                    imaginary[index] = b + rotatedImaginary
                    real[other] = a - rotatedReal
                    imaginary[other] = b - rotatedImaginary
                }
                start += length
            }
            length *= 2
        }
        if (inverse) {
            val scale = 1.0 / size
            for (index in 0 until size) {
                real[index] *= scale
                imaginary[index] *= scale
            }
        }
    }

    companion object {
        private val transforms = ConcurrentHashMap<Int, FourierTransform>()

        fun of(size: Int): FourierTransform = transforms.computeIfAbsent(size, ::FourierTransform)
    }
}

package io.github.lorddetson.piplayer.playback

import android.os.SystemClock
import io.github.lorddetson.piplayer.TimingTest
import io.github.lorddetson.piplayer.settings.equalizer.EqualizerCurve
import io.github.lorddetson.piplayer.settings.equalizer.EqualizerOptions
import io.github.lorddetson.piplayer.settings.equalizer.EqualizerPoint
import kotlin.math.pow
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test

class EqualizerTimingTest {
    @Test
    @TimingTest
    fun denseGraphicEqualizerProcessesStereoFasterThanRealtime() {
        val points = List(EqualizerOptions.MAX_POINTS) { index ->
            EqualizerPoint((20 * 1000.0.pow(index / (EqualizerOptions.MAX_POINTS - 1.0))).toFloat(), (index % 13 - 6).toFloat())
        }
        val rate = 48_000
        val options = EqualizerOptions(enabled = true, curve = EqualizerCurve.GraphicResponse(points))
        val designStart = SystemClock.elapsedRealtimeNanos()
        val program = EqualizerProgram.compile(options, rate)
        val designMs = (SystemClock.elapsedRealtimeNanos() - designStart) / 1_000_000.0
        val stream = program.stream(2)
        val frame = DoubleArray(2)
        fun runFrames(count: Int): Double {
            var total = 0.0
            repeat(count) { index ->
                frame[0] = (index % 127 - 63) * 100.0
                frame[1] = (index % 113 - 56) * 100.0
                stream.process(frame, replayGain = 1.0)
                total += frame[0]
            }
            return total
        }
        runFrames(rate)
        val start = SystemClock.elapsedRealtimeNanos()
        val total = runFrames(rate * 3)
        val processingMs = (SystemClock.elapsedRealtimeNanos() - start) / 1_000_000.0
        println("GraphicResponse 512 points, stereo 48 kHz: design ${designMs} ms, 3000 ms of PCM in ${processingMs} ms")
        assertThat(total).isFinite()
        assertThat(processingMs).isLessThan(3_000.0)
    }
}

package io.github.lorddetson.piplayer.playback

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.within
import org.junit.jupiter.api.Test

class TransportFadeEnvelopeTest {
    @Test
    fun elapsedTimeDrivesTheRampAndCompletionRunsAfterSilence() {
        val clock = FadeClock()
        var completedAt: Float? = null
        clock.envelope.animate(0f, 150) { completedAt = clock.output }

        clock.jumpTo(73)
        assertThat(clock.output).isCloseTo(1f - 73f / 150f, within(0.0001f))
        assertThat(completedAt).isNull()
        clock.jumpTo(180)
        assertThat(clock.output).isZero()
        assertThat(completedAt).isEqualTo(0f)
        assertThat(clock.scheduled).isNull()
    }

    @Test
    fun reversingUsesTheCurrentEnvelopeAndDropsTheOldCompletion() {
        val clock = FadeClock()
        var paused = false
        clock.envelope.animate(0f, 150) { paused = true }
        clock.jumpTo(60)
        val before = clock.output

        clock.envelope.animate(1f, 180)
        assertThat(clock.output).isEqualTo(before)
        clock.jumpTo(150)
        assertThat(clock.output).isCloseTo(0.8f, within(0.0001f))
        clock.jumpTo(240)
        assertThat(clock.output).isEqualTo(1f)
        assertThat(paused).isFalse()
    }

    @Test
    fun resetCancelsTheRampAndAnAlreadySilentOutputCanPauseImmediately() {
        val clock = FadeClock()
        var staleCompletion = false
        clock.envelope.animate(0f, 150) { staleCompletion = true }
        clock.envelope.snapTo(0f)
        assertThat(clock.scheduled).isNull()

        var completed = false
        clock.envelope.animate(0f, 150) { completed = true }
        assertThat(completed).isTrue()
        assertThat(staleCompletion).isFalse()
        assertThat(clock.scheduled).isNull()
    }

    private class FadeClock {
        private var now = 0L
        var output = 1f
            private set
        var scheduled: Runnable? = null
            private set

        val envelope = TransportFadeEnvelope(
            nowMs = { now },
            applyLevel = { output = it },
            schedule = { tick, _ -> scheduled = tick },
            remove = { tick -> if (scheduled === tick) scheduled = null },
        )

        fun jumpTo(ms: Long) {
            now = ms
            val tick = scheduled
            scheduled = null
            tick?.run()
        }
    }
}

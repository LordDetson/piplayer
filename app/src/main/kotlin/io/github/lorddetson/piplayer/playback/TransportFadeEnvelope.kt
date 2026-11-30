package io.github.lorddetson.piplayer.playback

/** A linear transport ramp on the playback looper. Delayed ticks use elapsed time rather than counting steps. */
internal class TransportFadeEnvelope(
    private val nowMs: () -> Long,
    private val applyLevel: (Float) -> Unit,
    private val schedule: (Runnable, Long) -> Unit,
    private val remove: (Runnable) -> Unit,
) {
    var level: Float = 1f
        private set
    private var ramp: Ramp? = null
    private val tick = Runnable { update() }

    val rising: Boolean get() = ramp?.to == 1f

    fun animate(to: Float, durationMs: Long, completed: () -> Unit = {}) {
        val now = nowMs()
        val from = ramp?.levelAt(now) ?: level
        cancel()
        if (from == to) {
            setLevel(to)
            completed()
            return
        }
        ramp = Ramp(from, to, now, durationMs, completed)
        update()
    }

    fun snapTo(level: Float) {
        cancel()
        setLevel(level)
    }

    fun cancel() {
        remove(tick)
        ramp = null
    }

    private fun update() {
        val current = ramp ?: return
        val now = nowMs()
        setLevel(current.levelAt(now))
        val remaining = current.durationMs - (now - current.startMs)
        if (remaining > 0) {
            schedule(tick, minOf(TICK_MS, remaining))
        } else {
            ramp = null
            current.completed()
        }
    }

    private fun setLevel(value: Float) {
        if (value == level) return
        level = value
        applyLevel(value)
    }

    private data class Ramp(
        val from: Float,
        val to: Float,
        val startMs: Long,
        val durationMs: Long,
        val completed: () -> Unit,
    ) {
        fun levelAt(now: Long): Float {
            val progress = ((now - startMs).toFloat() / durationMs).coerceIn(0f, 1f)
            return if (progress == 1f) to else from + (to - from) * progress
        }
    }

    private companion object {
        const val TICK_MS = 10L
    }
}

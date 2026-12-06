package io.github.lorddetson.piplayer

import io.github.lorddetson.piplayer.IdentificationPickerState.IDLE
import io.github.lorddetson.piplayer.IdentificationPickerState.IN_FLIGHT
import io.github.lorddetson.piplayer.IdentificationPickerState.PENDING
import io.github.lorddetson.piplayer.IdentificationPickerState.REOPEN_AFTER_RESULT
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class IdentificationPickerStateTest {

    @Test
    fun `a canceled picker stays closed until a new shortcut request`() {
        val canceled = IDLE.requested().opened().completed(selected = false)

        assertThat(canceled).isEqualTo(IDLE)
        assertThat(canceled.requested()).isEqualTo(PENDING)
    }

    @Test
    fun `shortcut requests received before cancellation open one replacement`() {
        val repeated = IDLE.requested().opened().requested().requested()

        assertThat(repeated).isEqualTo(REOPEN_AFTER_RESULT)
        val replacement = repeated.completed(selected = false)
        assertThat(replacement).isEqualTo(PENDING)
        assertThat(replacement.opened().completed(selected = false)).isEqualTo(IDLE)
    }

    @Test
    fun `a selected file takes precedence over a queued replacement`() {
        assertThat(REOPEN_AFTER_RESULT.completed(selected = true)).isEqualTo(IDLE)
    }

    @Test
    fun `a request waiting for resume and an in-flight replacement survive recreation`() {
        assertThat(IdentificationPickerState.restore(PENDING.name).requested()).isEqualTo(PENDING)
        assertThat(IdentificationPickerState.restore(REOPEN_AFTER_RESULT.name).completed(selected = false)).isEqualTo(PENDING)
        assertThat(IdentificationPickerState.restore(null)).isEqualTo(IDLE)
    }
}

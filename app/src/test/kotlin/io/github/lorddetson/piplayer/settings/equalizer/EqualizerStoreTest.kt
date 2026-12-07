package io.github.lorddetson.piplayer.settings.equalizer

import io.github.lorddetson.piplayer.settings.MemoryDataStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class EqualizerStoreTest {
    private val file = MemoryDataStore()
    private val store = EqualizerStore(file)

    @Test
    fun `saved presets hold their own complete snapshots and edit under one stable ID`() = runBlocking<Unit> {
        val starting = EqualizerOptions(enabled = true, bassDb = 3.5f, preampDb = -6f)
        assertThat(store.update { starting }).isTrue()
        assertThat(store.save("Living room")).isTrue()
        val saved = store.states.first().presets.single()
        assertThat(saved.options).isEqualTo(starting)
        val edited = starting.copy(limiterEnabled = false, trebleDb = -7.25f)
        assertThat(store.update { edited }).isTrue()
        assertThat(store.states.first().presets.single()).isEqualTo(saved)

        assertThat(store.save("Bookshelf", previous = saved, useCurrent = false)).isTrue()
        val renamed = store.states.first().presets.single()
        assertThat(renamed).isEqualTo(saved.copy(name = "Bookshelf"))
        assertThat(store.states.first().options).isEqualTo(edited)
        assertThat(store.save("Bookshelf", previous = renamed)).isTrue()
        val updated = store.states.first().presets.single()
        assertThat(updated).isEqualTo(renamed.copy(options = edited))

        assertThat(store.update { EqualizerOptions() }).isTrue()
        assertThat(store.select(updated)).isTrue()
        assertThat(store.delete(updated)).isTrue()
        assertThat(store.states.first()).isEqualTo(EqualizerEditorState(options = edited))
    }

    @Test
    fun `mode controls edit one snapshot and unsupported imports or conflicting names leave it intact`() = runBlocking<Unit> {
        assertThat(store.update { it.copy(bassDb = -6f) }).isTrue()
        assertThat(store.setAdvanced(true)).isTrue()
        assertThat(store.update { it.copy(preampDb = -4f) }).isTrue()
        assertThat(store.setAdvanced(false)).isTrue()
        assertThat(store.save("Office")).isTrue()
        val current = store.states.first()
        assertThat(current.options).isEqualTo(EqualizerOptions(bassDb = -6f, preampDb = -4f))
        val prior = current.presets.single()
        assertThat(store.save("office")).isFalse()
        assertThat(store.update { it.copy(preampDb = Float.NaN) }).isFalse()
        val conflict = prior.copy(options = prior.options.copy(bassDb = 4f))
        assertThat(store.applyImported(EqualizerFileResult.Loaded(conflict.options, conflict))).isFalse()
        assertThat(store.states.first()).isEqualTo(current)

        assertThat(store.update { EqualizerOptions() }).isTrue()
        assertThat(store.applyImported(EqualizerFileResult.Loaded(prior.options, prior))).isTrue()
        assertThat(store.states.first()).isEqualTo(current)
    }
}

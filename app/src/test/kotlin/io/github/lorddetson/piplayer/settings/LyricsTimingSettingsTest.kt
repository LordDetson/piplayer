package io.github.lorddetson.piplayer.settings

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class LyricsTimingSettingsTest {
    private val portable = MemoryDataStore()
    private val device = MemoryDataStore()
    private val offsets = LyricsTimingSettings(portable, device)

    @Test
    fun `global and each output change and reset independently`() = runBlocking<Unit> {
        offsets.adjustGlobal(100)
        offsets.adjustOutput(LyricsOutputClass.BLUETOOTH, -100)
        offsets.adjustOutput(LyricsOutputClass.USB, 100)
        assertThat(portable.data.first().asMap().keys).containsExactly(LyricsTimingSettings.GLOBAL)
        assertThat(device.data.first().asMap().keys).doesNotContain(LyricsTimingSettings.GLOBAL)

        val reopened = LyricsTimingSettings(portable, device)
        assertThat(reopened.global.first()).isEqualTo(100)
        assertThat(reopened.perOutput.first()).containsEntry(LyricsOutputClass.BLUETOOTH, -100)
            .containsEntry(LyricsOutputClass.USB, 100)
        reopened.adjustOutput(LyricsOutputClass.BLUETOOTH, null)
        assertThat(reopened.perOutput.first()).containsEntry(LyricsOutputClass.BLUETOOTH, 0)
            .containsEntry(LyricsOutputClass.USB, 100)
        assertThat(reopened.global.first()).isEqualTo(100)
    }

    @Test
    fun `offset steps stop at the two limits and can move away again`() {
        assertThat(LyricsOffset.adjust(10_000, 100)).isEqualTo(10_000)
        assertThat(LyricsOffset.adjust(-10_000, -100)).isEqualTo(-10_000)
        assertThat(LyricsOffset.adjust(-10_000, 100)).isEqualTo(-9_900)
        assertThat(LyricsOffset.adjust(10_000, null)).isZero()
        assertThat(LyricsOffset.read(10_100)).isZero()
    }
}

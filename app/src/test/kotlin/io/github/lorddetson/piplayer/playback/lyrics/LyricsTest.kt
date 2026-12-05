package io.github.lorddetson.piplayer.playback.lyrics

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class LyricsTest {
    @Test
    fun `LRC sorts repeated timestamps and applies the file offset before playback`() {
        val source = "\uFEFF[ar:Artist]\r\n[offset:+150]\r\n" +
            "[00:03.8][00:01.20]First line\r\n[00:02.03]Second line\r\n" +
            "[00:02.03]Harmony\r\n[00:04.50]"
        assertThat(parseLyrics(source)).isEqualTo(
            LyricsContent.Timed(listOf(
                LyricLine(1_050, "First line"),
                LyricLine(1_880, "Second line\nHarmony"),
                LyricLine(3_650, "First line"),
                LyricLine(4_350, ""),
            )),
        )
    }

    @Test
    fun `untimed text remains readable and a metadata-only file is empty`() {
        assertThat(parseLyrics("[ti:Title]\r\n[Verse]\r\nFirst line\r\n\r\nSecond line")).isEqualTo(
            LyricsContent.Plain("[Verse]\nFirst line\n\nSecond line"),
        )
        assertThat(parseLyrics("[00:99.00]Still readable")).isEqualTo(LyricsContent.Plain("[00:99.00]Still readable"))
        assertThat(parseLyrics("[ti:Title]\n[offset:100]\n[00:03.00]  ")).isNull()
    }

    @Test
    fun `repeated timestamps cannot expand the rendered text past its bound`() {
        val timestamps = (0 until 96).joinToString("") { time ->
            "[${time / 60}:${(time % 60).toString().padStart(2, '0')}]"
        }
        assertThat(parseLyrics(timestamps + "a".repeat(8_192))).isNull()
    }

    @Test
    fun `a user delay controls both the active line and the tap destination`() {
        val text = LyricsContent.Timed(listOf(LyricLine(100, "Hello"), LyricLine(1_000, "World")))
        assertThat(text.activeLine(positionMs = 199, delayMs = 100)).isEqualTo(-1)
        assertThat(text.activeLine(positionMs = 200, delayMs = 100)).isEqualTo(0)
        assertThat(text.activeLine(positionMs = 1_100, delayMs = 100)).isEqualTo(1)
        assertThat(text.lines[1].seekPosition(delayMs = 100, durationMs = 2_000)).isEqualTo(1_100)
        assertThat(text.lines[0].seekPosition(delayMs = -200, durationMs = 700)).isZero()
        assertThat(text.lines[1].seekPosition(delayMs = 100, durationMs = 700)).isEqualTo(700)
    }

    @Test
    fun `synchronized lyrics take priority and embedded lyrics break ties`() {
        val plain = LyricsContent.Plain("Plain words")
        val timed = LyricsContent.Timed(listOf(LyricLine(10, "Timed words")))
        val otherTimed = LyricsContent.Timed(listOf(LyricLine(20, "Other timed words")))
        assertThat(selectLyrics(plain, timed)).isEqualTo(LocalLyrics(timed, LyricsOrigin.SIDECAR))
        assertThat(selectLyrics(timed, otherTimed)).isEqualTo(LocalLyrics(timed, LyricsOrigin.EMBEDDED))
        assertThat(selectLyrics(plain, LyricsContent.Plain("Other"))).isEqualTo(LocalLyrics(plain, LyricsOrigin.EMBEDDED))
        assertThat(selectLyrics(null, plain)).isEqualTo(LocalLyrics(plain, LyricsOrigin.SIDECAR))
        assertThat(selectLyrics(null, null)).isNull()
    }
}

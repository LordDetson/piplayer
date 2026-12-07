package io.github.lorddetson.piplayer.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import io.github.lorddetson.piplayer.TestFiles
import io.github.lorddetson.piplayer.playback.PlaybackTesting.fileItem
import io.github.lorddetson.piplayer.playback.PlaybackTesting.onMain
import io.github.lorddetson.piplayer.playback.PlaybackTesting.waitUntil
import io.github.lorddetson.piplayer.settings.PlaybackOptionsStore
import io.github.lorddetson.piplayer.settings.SettingsFiles
import io.github.lorddetson.piplayer.settings.equalizer.EqualizerCurve
import io.github.lorddetson.piplayer.settings.equalizer.EqualizerFilter
import io.github.lorddetson.piplayer.settings.equalizer.EqualizerFilterType
import io.github.lorddetson.piplayer.settings.equalizer.EqualizerOptions
import io.github.lorddetson.piplayer.settings.equalizer.equalizerJson
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.data.Offset.offset
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(UnstableApi::class)
class EqualizerPlaybackTest {
    private val context = TestFiles.targetContext
    private val settings = SettingsFiles.settings(context)
    private var originalEqualizer: String? = null
    private var originalReplayGain: String? = null

    @Before
    fun saveSettings() = runBlocking {
        val saved = settings.data.first()
        originalEqualizer = saved[EQUALIZER]
        originalReplayGain = saved[REPLAY_GAIN]
        Unit
    }

    @After
    fun restoreSettings() {
        runBlocking {
            checkNotNull(SettingsFiles.edit(settings) {
                originalEqualizer?.let { value -> it[EQUALIZER] = value } ?: it.remove(EQUALIZER)
                originalReplayGain?.let { value -> it[REPLAY_GAIN] = value } ?: it.remove(REPLAY_GAIN)
            })
        }
    }

    @Test
    fun untaggedSnippetUsesTheSavedSignedPreampAndDisablingItRestoresTheExactPcm() {
        val reference = capture("plain.flac", profile(enabled = false), replayGain = "off")
        val adjusted = capture("plain.flac", profile(enabled = true), replayGain = "off")
        val disabled = capture("plain.flac", profile(enabled = false, preampDb = 24), replayGain = "off")

        assertThat(reference.frames).isEqualTo(48_000)
        assertThat(adjusted.frames).isEqualTo(reference.frames)
        assertThat(disabled.frames).isEqualTo(reference.frames)
        assertThat(adjusted.rms() / reference.rms()).isCloseTo(10.0.pow(-6.0 / 20.0), offset(0.002))
        assertThat(disabled.md5(disabled.frames)).isEqualTo(reference.md5(reference.frames))
    }

    @Test
    fun snippetInterpolatesTheImportedCurveBetweenOffGridPoints() {
        val reference = capture("plain.flac", profile(enabled = false), replayGain = "off")
        // The fixture is a 1 kHz sine. It is the geometric midpoint of 800 Hz and 1250 Hz.
        val adjusted = capture("plain.flac", profile(enabled = true, preampDb = 0, curve = GRAPHIC), replayGain = "off")
        assertThat(adjusted.frames).isEqualTo(reference.frames)
        assertThat(adjusted.rms() / reference.rms()).isCloseTo(10.0.pow(-2.0 / 20.0), offset(0.025))
    }

    @Test
    fun sameFormatQueueKeepsGraphicFilterHistoryAtTheExactGaplessJoin() {
        val item = fileItem("replaygain/plain.flac")
        val adjusted = play(listOf(item, item), profile(enabled = true, preampDb = 0, curve = GRAPHIC))
        assertThat(adjusted.frames).isEqualTo(2 * RATE)
        // The steady 1 kHz fixture has an integer number of cycles in 12,000 and 48,000 frames.
        val maximumJoinError = (0 until 1_000).maxOf {
            abs(adjusted.left(RATE + it).toInt() - adjusted.left(12_000 + it))
        }
        assertThat(maximumJoinError).isLessThanOrEqualTo(1)
    }

    @Test
    fun radioAppliesLiveSavedEqualizerChangesWithoutReconfiguringPcm() {
        val station = fileItem("replaygain/quiet-middle.flac").buildUpon()
            .setMediaId(RadioPlayback.MEDIA_ID_PREFIX + "equalizer-fixture")
            .build()
        val dry = play(listOf(station), profile(enabled = false))
        val wet = play(listOf(station), profile(enabled = false)) { player ->
            player.waitUntil("radio PCM is already playing") { isPlaying && currentPosition >= 500 }
            saveProfile(profile(enabled = true))
            player.waitUntil("radio has played with equalizer applied") { isPlaying && currentPosition >= 1_700 }
            saveProfile(profile(enabled = false))
        }
        assertThat(wet.frames).isEqualTo(dry.frames).isEqualTo(3 * RATE)
        assertThat(wet.resets).isEqualTo(dry.resets)
        assertThat(wet.rms(56_000 until 68_000) / dry.rms(56_000 until 68_000))
            .isCloseTo(10.0.pow(-6.0 / 20.0), offset(0.003))
        assertThat(wet.rms(132_000 until 140_000)).isEqualTo(dry.rms(132_000 until 140_000))
    }

    @Test
    fun resonantShelfCascadeKeepsPlayingAndBypassRestoresTheOriginalPcm() {
        val options = EqualizerOptions(
            enabled = true,
            curve = EqualizerCurve.Parametric(List(128) {
                EqualizerFilter(EqualizerFilterType.HSC, 100f, 24f, 20f)
            }),
        )
        val file = resonantShelfFixture()
        try {
            val capture = play(listOf(MediaItem.fromUri(Uri.fromFile(file))), equalizerJson(options).toString()) { player ->
                player.waitUntil("the resonant curve has played past the overflow point") { isPlaying && currentPosition >= 2_600 }
                saveProfile(profile(enabled = false))
            }
            assertThat(capture.frames).isEqualTo(4 * RATE)
            assertThat((20_000 until 30_000).maxOf(capture::left)).isEqualTo(Short.MAX_VALUE)
            assertThat((20_000 until 30_000).minOf(capture::left)).isEqualTo(Short.MIN_VALUE)
            assertThat((168_000 until 180_000).all { capture.left(it) == resonantFixtureSample(it) }).isTrue()
        } finally {
            file.delete()
        }
    }

    private fun resonantShelfFixture(): File {
        val sampleBytes = 4 * RATE * Short.SIZE_BYTES
        val wav = ByteBuffer.allocate(44 + sampleBytes).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt(36 + sampleBytes)
            put("WAVEfmt ".toByteArray())
            putInt(16)
            putShort(1)
            putShort(1)
            putInt(RATE)
            putInt(RATE * Short.SIZE_BYTES)
            putShort(2)
            putShort(16)
            put("data".toByteArray())
            putInt(sampleBytes)
            repeat(4 * RATE) { putShort(resonantFixtureSample(it)) }
        }
        return File.createTempFile("equalizer-shelf-", ".wav", context.cacheDir).apply { writeBytes(wav.array()) }
    }

    private fun resonantFixtureSample(frame: Int): Short = (1_000 * sin(2 * PI * 200 * frame / RATE)).roundToInt().toShort()

    private fun capture(file: String, equalizer: String, replayGain: String): JoinCapture {
        saveProfile(equalizer, replayGain)
        val uri = checkNotNull(fileItem("replaygain/$file").localConfiguration).uri
        return captureReplayGainSnippet(context, uri, queue = null)
    }

    private fun saveProfile(equalizer: String, replayGain: String = "off") {
        runBlocking {
            checkNotNull(SettingsFiles.edit(settings) {
                it[EQUALIZER] = equalizer
                it[REPLAY_GAIN] = replayGain
            })
        }
    }

    private fun play(items: List<MediaItem>, equalizer: String, whilePlaying: (ExoPlayer) -> Unit = {}): JoinCapture {
        saveProfile(equalizer)
        val capture = JoinCapture()
        val effects = ReplayGainPlayback()
        val scope = MainScope()
        val player = onMain {
            PlaybackPlayer.builder(context, handleAudioFocus = false)
                .setRenderersFactory(PcmCapture.Renderers(context, capture, effects))
                .build().apply {
                    ServicePlaybackOptions(this, PlaybackOptionsStore(context), scope) {
                        effects.updateOptions(it.replayGain, it.equalizer)
                    }.start()
                    setMediaItems(items)
                    prepare()
                    play()
                }
        }
        try {
            whilePlaying(player)
            player.waitUntil("the equalizer fixture ends") { playerError != null || playbackState == Player.STATE_ENDED }
            assertThat(onMain { player.playerError }).isNull()
            assertThat(capture.problems).isEmpty()
            assertThat(capture.rates).containsExactly(RATE)
            return capture
        } finally {
            onMain {
                scope.cancel()
                player.release()
            }
        }
    }

    private fun JoinCapture.rms(frames: IntRange = 12_000 until 24_000): Double {
        return sqrt(frames.sumOf { left(it).toDouble().pow(2) } / frames.count())
    }

    private fun profile(enabled: Boolean, preampDb: Int = -6, curve: String = FLAT): String =
        """{"enabled":$enabled,"bassDb":0,"trebleDb":0,"preampDb":$preampDb,"limiterEnabled":true,"curve":$curve}"""

    private companion object {
        const val RATE = 48_000
        val EQUALIZER = stringPreferencesKey("playback_equalizer")
        val REPLAY_GAIN = stringPreferencesKey("playback_replay_gain_mode")
        const val FLAT = """{"type":"graphicBands","gainsDb":[0,0,0,0,0,0,0,0,0,0]}"""
        const val GRAPHIC = """{"type":"graphicResponse","points":[{"frequencyHz":100,"gainDb":4},
            {"frequencyHz":800,"gainDb":-8},{"frequencyHz":1250,"gainDb":4},{"frequencyHz":8000,"gainDb":0}]}"""
    }
}

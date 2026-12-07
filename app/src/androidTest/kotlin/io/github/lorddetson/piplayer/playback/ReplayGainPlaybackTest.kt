package io.github.lorddetson.piplayer.playback

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.annotation.OptIn
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import io.github.lorddetson.piplayer.TestFiles
import io.github.lorddetson.piplayer.library.values.IndexedReplayGain
import io.github.lorddetson.piplayer.library.values.TrackTags
import io.github.lorddetson.piplayer.playback.PlaybackTesting.fileItem
import io.github.lorddetson.piplayer.playback.PlaybackTesting.onMain
import io.github.lorddetson.piplayer.playback.PlaybackTesting.waitUntil
import io.github.lorddetson.piplayer.playback.snippet.ExoSnippetOutput
import io.github.lorddetson.piplayer.playback.snippet.SnippetOutput
import io.github.lorddetson.piplayer.playback.snippet.SnippetWindow
import io.github.lorddetson.piplayer.settings.PlaybackOptionsStore
import io.github.lorddetson.piplayer.settings.SettingsFiles
import io.github.lorddetson.piplayer.settings.equalizer.EqualizerOptions
import io.github.lorddetson.piplayer.tagging.Tagger
import io.github.lorddetson.piplayer.tagging.TaggerResult
import io.github.lorddetson.piplayer.tagging.outsideTarget
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.math.pow
import kotlin.math.sqrt
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.data.Offset.offset
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(UnstableApi::class)
class ReplayGainPlaybackTest {
    private val context = TestFiles.targetContext
    private val settings = SettingsFiles.settings(context)
    private lateinit var original: Preferences

    @Before
    fun saveSettings() = runBlocking { original = settings.data.first() }

    @After
    fun restoreSettings() {
        runBlocking {
            checkNotNull(SettingsFiles.edit(settings) {
                original[MODE]?.let { value -> it[MODE] = value } ?: it.remove(MODE)
                original[PREAMP]?.let { value -> it[PREAMP] = value } ?: it.remove(PREAMP)
                original[PROTECT]?.let { value -> it[PROTECT] = value } ?: it.remove(PROTECT)
            })
        }
    }

    @Test
    fun sameFormatQueueChangesGainOnTheExactBoundaryAndClearsItForAnUntaggedTrack() {
        setOptions("track")
        val output = play(item("plain.flac"), item("tagged.flac"), item("plain.flac"))
        assertThat(output.frames).isEqualTo(3 * RATE)
        val reference = output.rms(0)
        assertThat(reference).isGreaterThan(2_000.0)
        assertThat(output.rms(RATE) / reference).isCloseTo(db(-6), offset(0.002))
        assertThat(output.rms(2 * RATE) / reference).isCloseTo(1.0, offset(0.002))
        assertThat(output.left(2 * RATE - 1).toDouble()).isCloseTo(output.left(RATE - 1) * db(-6), offset(1.0))
        assertThat(output.left(2 * RATE + 1)).isEqualTo(output.left(1))
    }

    @Test
    fun albumPeakLimitsPositiveAlbumGainAndPreamp() {
        setOptions("album", preamp = 3)
        val output = play(item("plain.flac"), item("tagged.flac"))
        assertThat(output.rms(RATE) / output.rms(0)).isCloseTo(1 / 0.75, offset(0.002))
    }

    @Test
    fun automaticUsesKnownAdjacentAlbumAndFallsBackToTrackWithShuffle() {
        setOptions("automatic")
        val tagged = item("tagged.flac").onAlbum("canonical album A")
        val plain = item("plain.flac").onAlbum("canonical album A")
        val different = item("plain.flac").onAlbum("canonical album B")
        val reference = play(plain).rms(0)
        assertThat(play(tagged, plain).rms(0) / reference).isCloseTo(1 / 0.75, offset(0.002))
        assertThat(play(tagged, different).rms(0) / reference).isCloseTo(db(-6), offset(0.002))
        assertThat(play(tagged, plain, shuffled = true).rms(0) / reference).isCloseTo(db(-6), offset(0.002))
    }

    @Test
    fun shortSameFormatJoinsUseTheOutputPeriodsAlbumContext() {
        setOptions("automatic")
        val tagged = item("short-tagged.flac")
        val plain = item("short-plain.flac")
        val capture = play(plain.onAlbum("A"), tagged.onAlbum("A"), tagged.onAlbum("B"), plain.onAlbum("C"))
        val frames = RATE / 8
        assertThat(capture.frames).isEqualTo(4 * frames)
        val reference = capture.rms(0, from = 800, until = 1_800)
        assertThat(capture.rms(frames, from = 800, until = 1_800) / reference).isCloseTo(1 / 0.75, offset(0.002))
        assertThat(capture.rms(2 * frames, from = 800, until = 1_800) / reference).isCloseTo(db(-6), offset(0.002))
        assertThat(capture.rms(3 * frames, from = 800, until = 1_800) / reference).isCloseTo(1.0, offset(0.002))
    }

    @Test
    fun removingTheAdjacentAlbumTrackUpdatesTheCurrentStream() {
        setOptions("automatic")
        val tagged = item("tagged.flac").onAlbum("canonical album A")
        val plain = item("plain.flac").onAlbum("canonical album A")
        val reference = play(plain).rms(0)
        val capture = play(tagged, plain, whilePlaying = { player ->
            player.waitUntil("the tagged track has started") { isPlaying && currentPosition >= 100 }
            onMain { player.removeMediaItem(1) }
        })
        assertThat(capture.frames).isEqualTo(RATE)
        assertThat(capture.rms(26_000) / reference).isCloseTo(db(-6), offset(0.002))
    }

    @Test
    fun automaticSnippetUsesTrackGainAloneAndAlbumGainForAnotherQueuedTrack() {
        setOptions("automatic")
        val reference = play(item("plain.flac")).rms(0)
        val queue = onMain {
            val player = PlaybackPlayer.builder(context, handleAudioFocus = false).build()
            try {
                player.setMediaItems(listOf(item("plain.flac").onAlbum("A"), item("tagged.flac").onAlbum("A")))
                checkNotNull(player.replayGainSnippetQueue())
            } finally {
                player.release()
            }
        }
        val source = checkNotNull(item("tagged.flac").localConfiguration).uri
        val alone = captureReplayGainSnippet(context, source, queue = null)
        val queued = captureReplayGainSnippet(context, source, queue)
        assertThat(alone.frames).isEqualTo(RATE)
        assertThat(queued.frames).isEqualTo(RATE)
        assertThat(alone.rms(0) / reference).isCloseTo(db(-6), offset(0.002))
        assertThat(queued.rms(0) / reference).isCloseTo(1 / 0.75, offset(0.002))
    }

    @Test
    fun mp3ReadsStandardId3UserTextGain() {
        setOptions("track")
        val reference = play(item("plain.mp3")).rms(0)
        assertThat(play(item("tagged.mp3")).rms(0) / reference).isCloseTo(db(-6), offset(0.02))
    }

    @Test
    fun mp3UsesTheIsolatedApeTagValuesOnlyWhenTheyBelongToItsStream() {
        val file = TestFiles.copy("replaygain/ape-tagged.mp3")
        val tagged = item("ape-tagged.mp3")
        val tags = runBlocking {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
                val read = Tagger.client(context).read(outsideTarget(file.path, descriptor), descriptor, file.name)
                TrackTags.from((read as TaggerResult.Replied).value.report.properties)
            }
        }
        assertThat(tags.trackGainDb).isEqualTo(-6.0)
        assertThat(tags.trackPeak).isEqualTo(0.125)
        val gain = IndexedReplayGain(tags.trackGainDb, tags.trackPeak, tags.albumGainDb, tags.albumPeak)
        val indexed = tagged.buildUpon().setTag(ReplayGainItem(null, gain)).build()

        setOptions("track")
        val reference = play(item("plain.mp3")).rms(0)
        assertThat(play(tagged).rms(0) / reference).isCloseTo(1.0, offset(0.02))
        assertThat(play(indexed).rms(0) / reference).isCloseTo(db(-6), offset(0.02))
    }

    @Test
    fun m4aReadsGainFromMp4Metadata() {
        setOptions("track")
        val reference = play(item("plain.m4a")).rms(0)
        assertThat(play(item("tagged.m4a")).rms(0) / reference).isCloseTo(db(-6), offset(0.02))
    }

    @Test
    fun boostingAQuietSectionDoesNotChangeHowMuchSilenceIsSkipped() {
        val file = item("quiet-middle.flac")
        setOptions("off")
        val reference = play(file, skipSilence = true)
        assertThat(reference.frames).isLessThan(3 * RATE)
        setOptions("track")
        val boosted = play(file, skipSilence = true)
        assertThat(boosted.frames).isEqualTo(reference.frames)
        assertThat(boosted.rms(0) / reference.rms(0)).isCloseTo(db(12), offset(0.002))
    }

    @Test
    fun opusR128GainIsAddedOnceToTheNonzeroDecoderOutputGain() {
        setOptions("off")
        val reference = play(item("plain.opus")).rms(0)
        val decoderGain = play(item("tagged.opus")).rms(0) / reference
        assertThat(decoderGain).describedAs("OpusHead gain in decoded PCM").isCloseTo(db(3), offset(0.025))

        setOptions("track")
        val normalized = play(item("tagged.opus")).rms(0) / reference
        assertThat(normalized).describedAs("OpusHead +3 dB and R128 -11 dB relative to -23 LUFS").isCloseTo(
            db(-3), offset(0.02),
        )
    }

    private fun play(
        vararg items: MediaItem,
        shuffled: Boolean = false,
        skipSilence: Boolean = false,
        whilePlaying: (ExoPlayer) -> Unit = {},
    ): JoinCapture {
        val capture = JoinCapture()
        val replayGain = ReplayGainPlayback().apply {
            runBlocking { updateOptions(PlaybackOptionsStore(context).current().replayGain, EqualizerOptions()) }
            shuffleEnabled = shuffled
        }
        val player = onMain {
            PlaybackPlayer.builder(context, handleAudioFocus = false)
                .setRenderersFactory(PcmCapture.Renderers(context, capture, replayGain))
                .build().apply {
                    addListener(object : Player.Listener {
                        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                            replayGain.queueTimeline = timeline
                        }
                    })
                    setMediaItems(items.toList(), 0, 0)
                    shuffleModeEnabled = shuffled
                    skipSilenceEnabled = skipSilence
                    prepare()
                    play()
                }
        }
        try {
            whilePlaying(player)
            player.waitUntil("the gain fixture ends") { playerError != null || playbackState == Player.STATE_ENDED }
            assertThat(onMain { player.playerError }).isNull()
            assertThat(capture.problems).isEmpty()
            assertThat(capture.rates).containsExactly(RATE)
            return capture
        } finally {
            onMain { player.release() }
        }
    }

    private fun setOptions(mode: String, preamp: Int = 0) = runBlocking {
        checkNotNull(SettingsFiles.edit(settings) {
            it[MODE] = mode
            it[PREAMP] = preamp
            it[PROTECT] = true
        })
        Unit
    }

    private fun item(name: String) = fileItem("replaygain/$name")

    private fun MediaItem.onAlbum(key: String): MediaItem = buildUpon().setTag(ReplayGainItem(key)).build()

    private fun JoinCapture.rms(start: Int, from: Int = 8_000, until: Int = 16_000): Double {
        val range = start + from until start + until
        return sqrt(range.sumOf { left(it).toDouble().pow(2) } / range.count())
    }

    private fun db(value: Int) = 10.0.pow(value / 20.0)

    private companion object {
        const val RATE = 48_000
        val MODE = stringPreferencesKey("playback_replay_gain_mode")
        val PREAMP = intPreferencesKey("playback_replay_gain_preamp_db")
        val PROTECT = booleanPreferencesKey("playback_replay_gain_prevent_clipping")
    }
}

@OptIn(UnstableApi::class)
internal fun captureReplayGainSnippet(context: Context, source: Uri, queue: ReplayGainSnippetQueue?): JoinCapture {
    val capture = JoinCapture()
    val result = CompletableFuture<Boolean>()
    val output = onMain {
        ExoSnippetOutput(context, queue = { queue }) { replayGain ->
            PlaybackPlayer.builder(context, handleAudioFocus = false)
                .setRenderersFactory(PcmCapture.Renderers(context, capture, replayGain))
                .build()
        }.apply {
            start(source, SnippetWindow(0, 1_000), object : SnippetOutput.Events {
                override fun ended() { result.complete(true) }
                override fun failed() { result.complete(false) }
                override fun becameNoisy() { result.complete(false) }
            })
        }
    }
    try {
        assertThat(result.get(10, TimeUnit.SECONDS)).isTrue()
        assertThat(capture.problems).isEmpty()
        return capture
    } finally {
        onMain { output.stop() }
    }
}

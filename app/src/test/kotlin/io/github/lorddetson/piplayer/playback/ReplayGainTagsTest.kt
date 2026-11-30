package io.github.lorddetson.piplayer.playback

import io.github.lorddetson.piplayer.library.values.IndexedReplayGain
import io.github.lorddetson.piplayer.settings.ReplayGainMode
import io.github.lorddetson.piplayer.settings.ReplayGainOptions
import kotlin.math.pow
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.data.Offset.offset
import org.junit.jupiter.api.Test

class ReplayGainTagsTest {
    @Test
    fun untaggedOrDisabledStaysAtUnityEvenWithPreamp() {
        val missing = tags("REPLAYGAIN_TRACK_PEAK" to "0.99", "REPLAYGAIN_TRACK_GAIN" to "nan")
        val tagged = tags("REPLAYGAIN_TRACK_GAIN" to "+8.5 dB", "REPLAYGAIN_TRACK_PEAK" to "2.0")
        assertThat(missing.multiplier(options(ReplayGainMode.TRACK, preampDb = 12), sameAlbum = false)).isEqualTo(1.0)
        assertThat(tagged.multiplier(options(ReplayGainMode.OFF, preampDb = 12), sameAlbum = true)).isEqualTo(1.0)
    }

    @Test
    fun oppositeGainUsesItsOwnPeakAndProtectionCanBeDisabled() {
        val tags = tags(
            "ReplayGain_Track_Gain" to " +10.00 dB ",
            "ReplayGain_Track_Peak" to "0.5",
            "ReplayGain_Album_Peak" to "1.75",
        )
        assertThat(tags.multiplier(options(ReplayGainMode.ALBUM, preampDb = 2), sameAlbum = true)).isEqualTo(2.0)
        val options = options(ReplayGainMode.ALBUM, preampDb = 2, preventClipping = false)
        assertThat(tags.multiplier(options, sameAlbum = true)).isCloseTo(db(12.0), offset(1e-12))
    }

    @Test
    fun invalidValuesAreIgnoredAndTheFirstUsableDuplicateWins() {
        val tags = tags(
            "ReplayGain_Track_Gain" to "Infinity", "ReplayGain_Track_Gain" to "+100 dB",
            "ReplayGain_Track_Gain" to "+2 dB", "ReplayGain_Track_Gain" to "+4 dB",
            "ReplayGain_Track_Peak" to "NaN", "ReplayGain_Track_Peak" to "-1", "ReplayGain_Track_Peak" to "0",
        )
        assertThat(tags.track).isEqualTo(ReplayGainTags.Gain(2.0, null))
        assertThat(tags.multiplier(options(ReplayGainMode.TRACK), sameAlbum = false)).isEqualTo(1.0)
    }

    @Test
    fun r128AppliesOnlyToOpusAndKeepsEachScopeIndependent() {
        val fields = arrayOf(
            "r128_track_gain" to "-2816", "r128_album_gain" to "32768",
            "replaygain_track_gain" to "+3 dB", "replaygain_track_peak" to "0.25",
            "replaygain_album_gain" to "-2 dB", "replaygain_album_peak" to "1.0",
        )
        val opus = ReplayGainTags.parse(fields.asSequence(), opus = true)
        val other = ReplayGainTags.parse(fields.asSequence(), opus = false)
        assertThat(opus.track).isEqualTo(ReplayGainTags.Gain(-6.0, null))
        assertThat(opus.album).isEqualTo(ReplayGainTags.Gain(-2.0, 1.0))
        assertThat(other.track).isEqualTo(ReplayGainTags.Gain(3.0, 0.25))
        assertThat(other.album).isEqualTo(opus.album)
    }

    @Test
    fun indexedFallbackFillsAMissingScopeWithoutReplacingAStreamPeak() {
        val tags = tags("REPLAYGAIN_TRACK_GAIN" to "+3 dB", "REPLAYGAIN_TRACK_PEAK" to "unknown")
        val combined = tags.withIndexedFallback(IndexedReplayGain(-10.0, 0.25, -3.0, Double.POSITIVE_INFINITY))
        assertThat(combined.track).isEqualTo(ReplayGainTags.Gain(3.0, null))
        assertThat(combined.album).isEqualTo(ReplayGainTags.Gain(-3.0, null))
        assertThat(ReplayGainTags(null, null).withIndexedFallback(IndexedReplayGain(100.0, 1.0, Double.NaN, 1.0)).hasGain)
            .isFalse()
    }

    private fun tags(vararg fields: Pair<String, String>) = ReplayGainTags.parse(fields.asSequence(), opus = false)

    private fun options(mode: ReplayGainMode, preampDb: Int = 0, preventClipping: Boolean = true) =
        ReplayGainOptions(mode, preampDb, preventClipping)

    private fun db(value: Double) = 10.0.pow(value / 20.0)
}

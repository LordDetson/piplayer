package io.github.lorddetson.piplayer.playback

import androidx.annotation.OptIn
import androidx.media3.common.Metadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.container.MdtaMetadataEntry
import androidx.media3.extractor.metadata.id3.InternalFrame
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import io.github.lorddetson.piplayer.library.values.IndexedReplayGain
import io.github.lorddetson.piplayer.settings.ReplayGainMode
import io.github.lorddetson.piplayer.settings.ReplayGainOptions
import java.util.Locale
import kotlin.math.pow

/** Gain and peak travel together so falling back to the other mode uses its own peak. */
internal data class ReplayGainTags(val track: Gain?, val album: Gain?) {
    data class Gain(val db: Double, val peak: Double?)

    val hasGain: Boolean get() = track != null || album != null

    fun withIndexedFallback(indexed: IndexedReplayGain): ReplayGainTags = ReplayGainTags(
        track ?: indexedGain(indexed.trackGainDb, indexed.trackPeak),
        album ?: indexedGain(indexed.albumGainDb, indexed.albumPeak),
    )

    fun multiplier(options: ReplayGainOptions, sameAlbum: Boolean): Double {
        val selected = when (options.mode) {
            ReplayGainMode.OFF -> null
            ReplayGainMode.TRACK -> track ?: album
            ReplayGainMode.ALBUM -> album ?: track
            ReplayGainMode.AUTOMATIC -> if (sameAlbum) album ?: track else track ?: album
        } ?: return 1.0
        val gain = 10.0.pow((selected.db + options.preampDb) / 20.0)
        return if (options.preventClipping) minOf(gain, selected.peak?.let { 1.0 / it } ?: 1.0) else gain
    }

    companion object {
        private val gainValue = Regex("([+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+))(?:\\s*dB)?", RegexOption.IGNORE_CASE)
        private val peakValue = Regex("[+]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)")

        // RFC 7845 uses -23 LUFS and signed Q7.8. The decoder has already applied OpusHead's output gain.
        private const val R128_TARGET_OFFSET_DB = 5.0

        private fun usableGain(db: Double) = db in -60.0..60.0

        private fun usablePeak(peak: Double) = peak > 0.0 && peak <= 64.0

        private fun indexedGain(db: Double?, peak: Double?): Gain? =
            db?.takeIf(::usableGain)?.let { Gain(it, peak?.takeIf(::usablePeak)) }

        /** Takes the first valid value for each field and ignores unrelated or malformed values. */
        fun parse(fields: Sequence<Pair<String, String>>, opus: Boolean): ReplayGainTags {
            val values = mutableMapOf<String, Double>()
            for ((rawKey, rawValue) in fields) {
                val key = rawKey.uppercase(Locale.ROOT)
                if (key in values || rawValue.length > 64) continue
                val value = rawValue.trim()
                val number = when (key) {
                    "REPLAYGAIN_TRACK_GAIN", "REPLAYGAIN_ALBUM_GAIN" -> gainValue.matchEntire(value)
                        ?.groupValues?.get(1)?.toDoubleOrNull()?.takeIf(::usableGain)
                    "REPLAYGAIN_TRACK_PEAK", "REPLAYGAIN_ALBUM_PEAK" -> value.takeIf(peakValue::matches)
                        ?.toDoubleOrNull()?.takeIf(::usablePeak)
                    "R128_TRACK_GAIN", "R128_ALBUM_GAIN" -> if (opus) {
                        value.toShortOrNull()?.let { it / 256.0 + R128_TARGET_OFFSET_DB }
                    } else null
                    else -> null
                }
                if (number != null) values[key] = number
            }
            fun gain(scope: String): Gain? = values["R128_${scope}_GAIN"]?.let { Gain(it, null) }
                ?: values["REPLAYGAIN_${scope}_GAIN"]?.let { Gain(it, values["REPLAYGAIN_${scope}_PEAK"]) }
            return ReplayGainTags(gain("TRACK"), gain("ALBUM"))
        }
    }
}

/** Translates the metadata that Media3 attaches to the decoded audio format. */
@OptIn(UnstableApi::class)
internal fun Metadata?.replayGainFields(): Sequence<Pair<String, String>> = sequence {
    val metadata = this@replayGainFields ?: return@sequence
    for (index in 0 until metadata.length()) {
        when (val entry = metadata[index]) {
            is VorbisComment -> yield(entry.key to entry.value)
            is TextInformationFrame -> if (entry.id == "TXXX" || entry.id == "TXX") {
                val key = entry.description ?: continue
                for (value in entry.values) yield(key to value)
            }
            is InternalFrame -> if (entry.domain.equals("com.apple.iTunes", ignoreCase = true)) {
                yield(entry.description to entry.text)
            }
            is MdtaMetadataEntry -> if (entry.typeIndicator == MdtaMetadataEntry.TYPE_INDICATOR_STRING && entry.value.size <= 64) {
                yield(entry.key to entry.value.decodeToString())
            }
        }
    }
}

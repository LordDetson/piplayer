package io.github.lorddetson.piplayer.playback.lyrics

internal data class LyricLine(val startMs: Long, val text: String) {
    fun seekPosition(delayMs: Long, durationMs: Long): Long =
        (startMs + delayMs).coerceIn(0L, durationMs.coerceAtLeast(0L))
}

internal sealed interface LyricsContent {
    data class Plain(val text: String) : LyricsContent

    /** Lines in playback order, including empty cues that mark a pause in the lyrics. */
    data class Timed(val lines: List<LyricLine>) : LyricsContent {
        fun activeLine(positionMs: Long, delayMs: Long): Int {
            val withoutDelay = positionMs - delayMs
            var start = 0
            var end = lines.size
            while (start < end) {
                val middle = (start + end) / 2
                if (lines[middle].startMs <= withoutDelay) start = middle + 1 else end = middle
            }
            return start - 1
        }
    }
}

internal enum class LyricsOrigin { EMBEDDED, SIDECAR }

internal data class LocalLyrics(val content: LyricsContent, val origin: LyricsOrigin)

internal fun selectLyrics(embedded: LyricsContent?, sidecar: LyricsContent?): LocalLyrics? = when {
    embedded is LyricsContent.Timed -> LocalLyrics(embedded, LyricsOrigin.EMBEDDED)
    sidecar is LyricsContent.Timed -> LocalLyrics(sidecar, LyricsOrigin.SIDECAR)
    embedded != null -> LocalLyrics(embedded, LyricsOrigin.EMBEDDED)
    sidecar != null -> LocalLyrics(sidecar, LyricsOrigin.SIDECAR)
    else -> null
}

/** Reads plain lyrics and standard line-timed LRC, including multiple timestamps per line. */
internal fun parseLyrics(text: String): LyricsContent? {
    if (text.length > MAX_LYRIC_CHARACTERS) return null
    val plain = mutableListOf<String>()
    val timed = mutableListOf<LyricLine>()
    var fileOffsetMs = 0
    var renderedCharacters = 0L
    for (line in text.removePrefix("\uFEFF").lineSequence()) {
        val trimmed = line.trim()
        val tag = metadata.matchEntire(trimmed)
        val tagName = tag?.groupValues?.get(1)?.lowercase()
        if (tagName in metadataNames) {
            if (tagName == "offset") tag.groupValues[2].trim().toIntOrNull()?.let { fileOffsetMs = it }
            continue
        }

        var cursor = 0
        val timestamps = mutableListOf<Long>()
        while (true) {
            val match = timestamp.matchAt(trimmed, cursor) ?: break
            if (timed.size + timestamps.size == MAX_LYRIC_ROWS) return null
            val (minutes, seconds, fraction) = match.destructured
            timestamps += minutes.toLong() * 60_000L + seconds.toLong() * 1_000L +
                fraction.padEnd(3, '0').toLong()
            cursor = match.range.last + 1
        }
        if (timestamps.isEmpty()) {
            plain += line
        } else {
            val words = trimmed.substring(cursor).trimStart()
            renderedCharacters += (words.length.toLong() + 1) * timestamps.size
            if (renderedCharacters > MAX_RENDERED_CHARACTERS) return null
            for (time in timestamps) timed += LyricLine(time, words)
        }
    }
    if (timed.any { it.text.isNotBlank() }) {
        // A positive LRC file offset brings its words forward. The user-facing delay is applied separately.
        val lines = timed.groupBy { it.startMs - fileOffsetMs }.toSortedMap().map { (time, lines) ->
            LyricLine(time, lines.map { it.text }.distinct().joinToString("\n"))
        }
        return LyricsContent.Timed(lines)
    }
    return plain.joinToString("\n").takeIf(String::isNotBlank)?.let { LyricsContent.Plain(it) }
}

private const val MAX_LYRIC_CHARACTERS = 256 * 1024
private const val MAX_RENDERED_CHARACTERS = 512 * 1024
private const val MAX_LYRIC_ROWS = 8_192
private val timestamp = Regex("\\[([0-9]{1,6}):([0-5][0-9])(?:[.:]([0-9]{1,3}))?]")
private val metadata = Regex("\\[([a-zA-Z]+):(.*)]")
private val metadataNames = setOf("al", "ar", "au", "by", "length", "lr", "offset", "re", "ti", "tool", "ve")

package io.github.lorddetson.piplayer.playback

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import io.github.lorddetson.piplayer.library.songs.Song
import io.github.lorddetson.piplayer.library.values.IndexedReplayGain
import io.github.lorddetson.piplayer.settings.ReplayGainOptions
import io.github.lorddetson.piplayer.settings.equalizer.EqualizerOptions
import java.nio.ByteBuffer

internal data class ReplayGainItem(val albumKey: String?, val indexedGain: IndexedReplayGain? = null)

internal fun Song.replayGainItem(): ReplayGainItem? =
    if (albumKey == null && indexedGain == null) null else ReplayGainItem(albumKey, indexedGain)

/** PCM effects shared by the service and snippets. Its processor and sink are confined to the playback thread. */
@OptIn(UnstableApi::class)
internal class ReplayGainPlayback {
    @Volatile private var processing = ProcessingOptions()
    @Volatile private var activeSampleRate = 0
    @Volatile var shuffleEnabled = false
    @Volatile var snippetUsesAlbum = false
    @Volatile var queueTimeline: Timeline? = null

    suspend fun updateOptions(replayGain: ReplayGainOptions, equalizer: EqualizerOptions) {
        val selected = processing
        if (replayGain == selected.replayGain && equalizer == selected.equalizer.options) return
        val prepared = selected.equalizer.updated(equalizer, activeSampleRate)
        processing = ProcessingOptions(replayGain, prepared)
    }

    /** Keep the actual input period and its gain with the format Media3 queues by sample time. */
    fun streamFormat(format: Format, periodUid: Any?, timeline: Timeline): Format {
        if (periodUid == null) return format
        val prior = format.customData as? StreamIdentity
        val tags = prior?.tags ?: run {
            val extracted = format.readTags()
            val index = timeline.windowIndexOf(periodUid)
            val indexed = if (format.sampleMimeType == MimeTypes.AUDIO_MPEG && index != C.INDEX_UNSET) {
                timeline.itemAt(index).replayGainItem()?.indexedGain
            } else null
            if (indexed == null) extracted else extracted.withIndexedFallback(indexed)
        }
        if (!tags.hasGain) return format
        val previous = if (prior != null) prior.previous else format.customData
        return format.buildUpon().setCustomData(StreamIdentity(periodUid, previous, tags)).build()
    }

    fun buildAudioSink(
        context: Context,
        enableAudioTrackPlaybackParams: Boolean,
        additionalProcessors: Array<AudioProcessor> = emptyArray(),
        outputProvider: AudioOutputProvider? = null,
    ): AudioSink {
        val processor = Processor()
        val chain = object : DefaultAudioSink.DefaultAudioProcessorChain() {
            private val processors = super.getAudioProcessors() + processor + additionalProcessors

            override fun getAudioProcessors(): Array<AudioProcessor> = processors
        }
        val output = DefaultAudioSink.Builder(context)
            .setEnableAudioOutputPlaybackParameters(enableAudioTrackPlaybackParams)
            .setAudioProcessorChain(chain)
            .apply { if (outputProvider != null) setAudioOutputProvider(outputProvider) }
            .build()
        return object : ForwardingAudioSink(output) {
            override fun supportsFormat(format: Format): Boolean = getFormatSupport(format) != AudioSink.SINK_FORMAT_UNSUPPORTED

            override fun getFormatSupport(format: Format): Int =
                if (format.requiresGainProcessing()) AudioSink.SINK_FORMAT_UNSUPPORTED else super.getFormatSupport(format)

            override fun getFormatOffloadSupport(format: Format): AudioOffloadSupport =
                if (format.requiresGainProcessing()) AudioOffloadSupport.DEFAULT_UNSUPPORTED else super.getFormatOffloadSupport(format)

            override fun configure(audioSinkConfig: AudioSink.AudioSinkConfig) {
                val timeline = audioSinkConfig.timeline
                val format = audioSinkConfig.format
                if (format.sampleMimeType != MimeTypes.AUDIO_RAW) processor.discardOnNextPcm = true
                val identity = format.customData as? StreamIdentity
                val period = identity?.period ?: audioSinkConfig.mediaPeriodId?.periodUid
                val index = timeline.windowIndexOf(period)
                val item = if (index == C.INDEX_UNSET) null else timeline.itemAt(index)
                val local = !RadioPlayback.isStation(item?.mediaId) && item?.localConfiguration?.uri?.scheme !in REMOTE_SCHEMES
                processor.pending = if (local) {
                    val tags = identity?.tags ?: format.readTags(audioSinkConfig.originalMimeType)
                    StreamGain(tags, period, timeline.hasAdjacentAlbum(index))
                } else null
                super.configure(audioSinkConfig)
            }

            override fun flush() {
                // The renderer calls this for a seek. Internal sink flushes also happen at normal gapless joins.
                processor.discardEqualizer()
                super.flush()
            }
        }
    }

    private fun Format.requiresGainProcessing(): Boolean = sampleMimeType != MimeTypes.AUDIO_RAW &&
        (customData is StreamIdentity || metadata != null && readTags().hasGain)

    private fun Format.readTags(originalMimeType: String? = null): ReplayGainTags = ReplayGainTags.parse(
        metadata.replayGainFields(), opus = (originalMimeType ?: sampleMimeType) == MimeTypes.AUDIO_OPUS,
    )

    private data class StreamIdentity(val period: Any, val previous: Any?, val tags: ReplayGainTags)

    private data class StreamGain(val tags: ReplayGainTags, val period: Any?, val adjacentAlbum: Boolean)

    private data class ProcessingOptions(
        val replayGain: ReplayGainOptions = ReplayGainOptions(),
        val equalizer: PreparedEqualizer = PreparedEqualizer(),
    )

    private inner class Processor : BaseAudioProcessor() {
        var pending: StreamGain? = null
        var discardOnNextPcm = false
        private var active: StreamGain? = null
        private var appliedOptions: ReplayGainOptions? = null
        private var appliedAlbum = false
        private var lastTimeline: Timeline? = null
        private var adjacentAlbum = false
        private var multiplier = 1.0
        private var lastFormat = AudioProcessor.AudioFormat.NOT_SET
        private var appliedEqualizer: PreparedEqualizer? = null
        private var effect: EqualizerProgram.Stream? = null
        private var frame = DoubleArray(0)

        override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
            // Stay in the PCM pipeline so changing settings never reconfigures the sink or decoder.
            if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) return AudioProcessor.AudioFormat.NOT_SET
            processing.equalizer.prepareRate(inputAudioFormat.sampleRate)
            return inputAudioFormat
        }

        override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
            // DefaultAudioSink activates the pending configuration after draining the old processors.
            active = pending
            appliedOptions = null
            lastTimeline = null
            adjacentAlbum = active?.adjacentAlbum == true
            if (lastFormat != inputAudioFormat || discardOnNextPcm) discardEqualizer()
            discardOnNextPcm = false
            lastFormat = inputAudioFormat
            if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT) {
                activeSampleRate = inputAudioFormat.sampleRate
                if (frame.size != inputAudioFormat.channelCount) frame = DoubleArray(inputAudioFormat.channelCount)
            }
        }

        override fun queueInput(inputBuffer: ByteBuffer) {
            if (!inputBuffer.hasRemaining()) return
            val selected = processing
            updateGain(selected.replayGain)
            if (appliedEqualizer !== selected.equalizer) {
                val prepared = selected.equalizer
                effect = if (prepared.options.enabled) prepared.program(inputAudioFormat.sampleRate).stream(frame.size) else null
                appliedEqualizer = prepared
            }
            val output = replaceOutputBuffer(inputBuffer.remaining())
            val equalizer = effect
            when {
                equalizer != null -> {
                    while (inputBuffer.hasRemaining()) {
                        for (channel in frame.indices) frame[channel] = inputBuffer.short.toDouble()
                        equalizer.process(frame, multiplier)
                        for (sample in frame) output.putShort(sample.pcm16())
                    }
                }
                multiplier == 1.0 -> output.put(inputBuffer)
                else -> while (inputBuffer.hasRemaining()) output.putShort((inputBuffer.short * multiplier).pcm16())
            }
            output.flip()
        }

        private fun updateGain(selected: ReplayGainOptions) {
            val stream = active
            if (stream?.tags?.hasGain != true) {
                multiplier = 1.0
                return
            }
            val timeline = queueTimeline
            if (timeline !== lastTimeline) {
                val index = timeline?.windowIndexOf(stream.period) ?: C.INDEX_UNSET
                adjacentAlbum = if (timeline != null && index != C.INDEX_UNSET) timeline.hasAdjacentAlbum(index) else stream.adjacentAlbum
                lastTimeline = timeline
            }
            val sameAlbum = snippetUsesAlbum || adjacentAlbum && !shuffleEnabled
            if (appliedOptions != selected || appliedAlbum != sameAlbum) {
                multiplier = stream.tags.multiplier(selected, sameAlbum)
                appliedOptions = selected
                appliedAlbum = sameAlbum
            }
        }

        fun discardEqualizer() {
            appliedEqualizer = null
            effect = null
        }

        override fun onReset() {
            active = null
            pending = null
            appliedOptions = null
            lastTimeline = null
            lastFormat = AudioProcessor.AudioFormat.NOT_SET
            discardOnNextPcm = false
            activeSampleRate = 0
            discardEqualizer()
        }
    }

    private companion object {
        val REMOTE_SCHEMES = setOf("http", "https", "rtsp", "rtmp")
    }
}

private fun hasAdjacentAlbum(index: Int, count: Int, itemAt: (Int) -> MediaItem): Boolean {
    if (index !in 0 until count) return false
    val album = itemAt(index).replayGainItem()?.albumKey ?: return false
    fun matches(index: Int): Boolean = index in 0 until count && itemAt(index).replayGainItem()?.albumKey == album
    return matches(index - 1) || matches(index + 1)
}

@OptIn(UnstableApi::class)
private fun Timeline.windowIndexOf(period: Any?): Int {
    val index = period?.let(::getIndexOfPeriod) ?: C.INDEX_UNSET
    return if (index == C.INDEX_UNSET) C.INDEX_UNSET else getPeriod(index, Timeline.Period()).windowIndex
}

private fun Timeline.itemAt(index: Int): MediaItem = getWindow(index, Timeline.Window()).mediaItem

private fun Timeline.hasAdjacentAlbum(index: Int): Boolean = hasAdjacentAlbum(index, windowCount, ::itemAt)

@OptIn(UnstableApi::class)
private fun MediaItem.replayGainItem(): ReplayGainItem? = localConfiguration?.tag as? ReplayGainItem

/** Immutable view of the queue. Its URI lookup runs off the player's looper. */
@OptIn(UnstableApi::class)
internal class ReplayGainSnippetQueue(private val timeline: Timeline, private val current: Int, private val shuffled: Boolean) {
    data class Track(val usesAlbum: Boolean, val indexedGain: IndexedReplayGain?)

    fun track(uri: Uri, fileId: Long? = null): Track? {
        val window = Timeline.Window()
        val count = timeline.windowCount
        fun itemAt(index: Int) = timeline.getWindow(index, window).mediaItem
        fun matches(index: Int): Boolean {
            if (index !in 0 until count) return false
            val item = itemAt(index)
            return item.localConfiguration?.uri == uri || fileId != null && QueueIds.fileId(item.mediaId) == fileId
        }
        fun trackAt(index: Int) = Track(
            !shuffled && hasAdjacentAlbum(index, count, ::itemAt), itemAt(index).replayGainItem()?.indexedGain,
        )
        if (matches(current)) return trackAt(current)
        // The nearest occurrence wins, with upcoming playback preferred for equal distances.
        for (distance in 1 until count) {
            val next = current + distance
            if (matches(next)) return trackAt(next)
            val previous = current - distance
            if (matches(previous)) return trackAt(previous)
            if (next >= count && previous < 0) break
        }
        return null
    }
}

internal fun Player.replayGainSnippetQueue(): ReplayGainSnippetQueue? =
    if (isCommandAvailable(Player.COMMAND_GET_TIMELINE) && mediaItemCount > 0) {
        ReplayGainSnippetQueue(currentTimeline, currentMediaItemIndex.coerceAtLeast(0), shuffleModeEnabled)
    } else null

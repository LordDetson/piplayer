package io.github.lorddetson.piplayer.playback

import android.content.Context
import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector

/** The renderers of the playback service (docs/playback.md §1.2). */
@OptIn(UnstableApi::class)
open class PlaybackRenderers internal constructor(
    context: Context,
    private val replayGain: ReplayGainPlayback?,
    private val transportFadeOutput: TransportFadeOutput?,
    private val audioRoute: PlaybackAudioRoute? = null,
) : DefaultRenderersFactory(context) {
    constructor(context: Context) : this(context, null, null)

    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioOutputPlaybackParams: Boolean,
    ): AudioSink? {
        val sink = replayGain?.buildAudioSink(context, enableAudioOutputPlaybackParams, outputProvider = audioRoute?.provider(context))
            ?: super.buildAudioSink(context, enableFloatOutput, enableAudioOutputPlaybackParams)
        return sink?.let { transportFadeOutput?.wrap(it) ?: it }
    }

    /** Media3's audio renderer, built as Media3 1.11 builds it; PiPlayer has no extension decoders. */
    override fun buildAudioRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        audioSink: AudioSink,
        eventHandler: Handler,
        eventListener: AudioRendererEventListener,
        out: ArrayList<Renderer>,
    ) {
        out += AudioRenderer(
            context, codecAdapterFactory, mediaCodecSelector, enableDecoderFallback, eventHandler, eventListener,
            audioSink, replayGain,
        )
    }

    /**
     * Sizes the decoder's input buffers for FLAC streams whose STREAMINFO leaves the frame size unknown (piped
     * encoders write it so): Media3 then keeps the platform's default of 32 KB and drops larger frames.
     */
    private class AudioRenderer(
        context: Context,
        codecAdapterFactory: MediaCodecAdapter.Factory,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        eventHandler: Handler,
        eventListener: AudioRendererEventListener,
        audioSink: AudioSink,
        private val replayGain: ReplayGainPlayback?,
    ) : MediaCodecAudioRenderer(
        context, codecAdapterFactory, mediaCodecSelector, enableDecoderFallback, eventHandler, eventListener,
        audioSink,
    ) {
        override fun onInputFormatChanged(formatHolder: FormatHolder): DecoderReuseEvaluation? {
            // Output can still belong to an earlier period after the renderer advances its input period.
            val input = formatHolder.format
            if (replayGain != null && input != null) {
                formatHolder.format = replayGain.streamFormat(input, getMediaPeriodId()?.periodUid, getTimeline())
            }
            return super.onInputFormatChanged(formatHolder)
        }

        override fun getCodecMaxInputSize(
            codecInfo: MediaCodecInfo,
            format: Format,
            streamFormats: Array<out Format>,
        ): Int {
            val size = super.getCodecMaxInputSize(codecInfo, format, streamFormats)
            if (size != Format.NO_VALUE || format.sampleMimeType != MimeTypes.AUDIO_FLAC) return size
            return FlacFrames.maxFrameSize(format) ?: size
        }
    }
}

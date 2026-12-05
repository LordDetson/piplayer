package io.github.lorddetson.piplayer.playback

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRouting
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.annotation.RequiresApi
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioTrackAudioOutput
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import androidx.media3.exoplayer.audio.ForwardingAudioOutput
import androidx.media3.exoplayer.audio.ForwardingAudioOutputProvider
import io.github.lorddetson.piplayer.settings.LyricsOutputClass

/** Watches the AudioTrack created by the service's sink. A connected-device callback only invalidates a prior route. */
@OptIn(UnstableApi::class)
internal class PlaybackAudioRoute(context: Context, private val publish: (LyricsOutputClass?) -> Unit) {
    private val lock = Any()
    private val handler = Handler(Looper.getMainLooper())
    private val manager = context.getSystemService(AudioManager::class.java)
    private var active: WatchedOutput? = null
    private var deviceId: Int? = null
    private var paused = false
    private var stopped = true
    private var closed = false
    private val devices = object : AudioDeviceCallback() {
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) {
            synchronized(lock) {
                if (!closed && removed.any { it.id == deviceId }) publishRoute(null)
            }
        }
    }

    init {
        manager.registerAudioDeviceCallback(devices, handler)
    }

    fun provider(context: Context): AudioOutputProvider = object : ForwardingAudioOutputProvider(
        AudioTrackAudioOutputProvider.Builder(context).build(),
    ) {
        override fun getAudioOutput(config: AudioOutputProvider.OutputConfig): AudioOutput {
            val output = super.getAudioOutput(config)
            val track = (output as? AudioTrackAudioOutput)?.audioTrack
            synchronized(lock) {
                if (closed) return output
                active?.unregister()
                active = track?.let { WatchedOutput(output, it) }
                if (active == null || !paused) publishRoute(null)
                return active ?: output
            }
        }
    }

    fun playbackState(keepWhilePaused: Boolean, stopped: Boolean) = synchronized(lock) {
        if (closed) return@synchronized
        paused = keepWhilePaused
        this.stopped = stopped
        if (stopped) publishRoute(null)
    }

    /** Android may have assigned the route only by the time the track has presented its first samples. */
    fun outputAdvanced() {
        val output = synchronized(lock) { active }
        output?.refreshRoute()
    }

    fun close() = synchronized(lock) {
        if (!closed) {
            closed = true
            active?.unregister()
            active = null
            publishRoute(null)
            manager.unregisterAudioDeviceCallback(devices)
        }
    }

    private fun publishRoute(device: AudioDeviceInfo?) {
        val output = device?.takeIf(AudioDeviceInfo::isSink)?.let { lyricsOutputClass(it.type) }
        deviceId = device?.id?.takeIf { output != null }
        publish(output)
    }

    private inner class WatchedOutput(output: AudioOutput, private val track: AudioTrack) : ForwardingAudioOutput(output) {
        private val routing = AudioRouting.OnRoutingChangedListener { refreshRoute() }
        private var watching = true

        init {
            track.addOnRoutingChangedListener(routing, handler)
        }

        override fun play() {
            super.play()
            refreshRoute(keepWhileUnrouted = false)
        }

        override fun release() {
            synchronized(lock) {
                unregister()
                if (active === this) {
                    active = null
                    if (!paused) publishRoute(null)
                }
            }
            super.release()
        }

        fun unregister() {
            if (watching) {
                watching = false
                track.removeOnRoutingChangedListener(routing)
            }
        }

        fun refreshRoute(keepWhileUnrouted: Boolean = true) = synchronized(lock) {
            if (stopped || active !== this) return@synchronized
            val routed = if (Build.VERSION.SDK_INT >= 36) routedDevices(track) else listOfNotNull(track.routedDevice)
            // A paused or flushed AudioTrack may have no route to report. Only retain a known route while paused.
            if (routed.isNotEmpty() || !keepWhileUnrouted || !paused) publishRoute(routed.singleOrNull())
        }
    }

    @RequiresApi(36)
    private fun routedDevices(track: AudioTrack): List<AudioDeviceInfo> = track.routedDevices
}

internal fun lyricsOutputClass(type: Int): LyricsOutputClass? = when (type) {
    AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE -> LyricsOutputClass.BUILT_IN
    AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
    AudioDeviceInfo.TYPE_LINE_ANALOG, AudioDeviceInfo.TYPE_AUX_LINE -> LyricsOutputClass.WIRED
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_HEARING_AID,
    AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_BLE_BROADCAST,
    AudioDeviceInfo.TYPE_BLE_HEARING_AID -> LyricsOutputClass.BLUETOOTH
    AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_ACCESSORY, AudioDeviceInfo.TYPE_USB_HEADSET -> LyricsOutputClass.USB
    AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_HDMI_ARC, AudioDeviceInfo.TYPE_HDMI_EARC -> LyricsOutputClass.HDMI
    else -> null
}

package io.github.lorddetson.piplayer.playback

import android.content.Intent
import android.os.Bundle
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.media3.common.PlaybackParameters
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lorddetson.piplayer.TestFiles
import io.github.lorddetson.piplayer.playback.PlaybackTesting.LONG_FIXTURE
import io.github.lorddetson.piplayer.playback.PlaybackTesting.connectController
import io.github.lorddetson.piplayer.playback.PlaybackTesting.eventually
import io.github.lorddetson.piplayer.playback.PlaybackTesting.fileItem
import io.github.lorddetson.piplayer.playback.PlaybackTesting.onMain
import io.github.lorddetson.piplayer.playback.PlaybackTesting.stopAndRelease
import io.github.lorddetson.piplayer.playback.PlaybackTesting.waitUntil
import io.github.lorddetson.piplayer.settings.SettingsFiles
import java.util.concurrent.TimeUnit
import kotlin.math.pow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlaybackOptionsServiceTest {
    private val context = TestFiles.targetContext
    private val settings = SettingsFiles.settings(context)
    private var controller: MediaController? = null
    private lateinit var original: Preferences

    @Before
    fun resetService() {
        stopService()
        runBlocking {
            original = settings.data.first()
            checkNotNull(SettingsFiles.edit(settings) {
                it.remove(SPEED)
                it.remove(PITCH)
                it.remove(SKIP_SILENCE)
                it.remove(REPLAY_GAIN_MODE)
                it.remove(REPLAY_GAIN_PREAMP)
                it.remove(REPLAY_GAIN_PROTECTION)
                it.remove(TRANSPORT_FADES)
            })
        }
    }

    @After
    fun cleanUp() {
        controller?.stopAndRelease()
        stopService()
        if (::original.isInitialized) {
            runBlocking {
                SettingsFiles.edit(settings) { prefs ->
                    original[SPEED]?.let { prefs[SPEED] = it } ?: prefs.remove(SPEED)
                    original[PITCH]?.let { prefs[PITCH] = it } ?: prefs.remove(PITCH)
                    original[SKIP_SILENCE]?.let { prefs[SKIP_SILENCE] = it } ?: prefs.remove(SKIP_SILENCE)
                    original[REPLAY_GAIN_MODE]?.let { prefs[REPLAY_GAIN_MODE] = it } ?: prefs.remove(REPLAY_GAIN_MODE)
                    original[REPLAY_GAIN_PREAMP]?.let { prefs[REPLAY_GAIN_PREAMP] = it } ?: prefs.remove(REPLAY_GAIN_PREAMP)
                    original[REPLAY_GAIN_PROTECTION]?.let { prefs[REPLAY_GAIN_PROTECTION] = it } ?: prefs.remove(REPLAY_GAIN_PROTECTION)
                    original[TRANSPORT_FADES]?.let { prefs[TRANSPORT_FADES] = it } ?: prefs.remove(TRANSPORT_FADES)
                }
            }
        }
    }

    @Test
    fun storedPlaybackParametersAreAvailableOnTheFirstColdConnectionAndFollowEdits() {
        runBlocking {
            checkNotNull(SettingsFiles.edit(settings) {
                it[SPEED] = 135
                it[PITCH] = -3
                it[SKIP_SILENCE] = true
            })
        }

        val player = connectController().also { controller = it }
        assertThat(onMain { player.playbackParameters }).isEqualTo(PlaybackParameters(1.35f, ratio(-3)))

        runBlocking {
            checkNotNull(SettingsFiles.edit(settings) {
                it[SPEED] = 115
                it[PITCH] = 4
                it[SKIP_SILENCE] = false
            })
        }
        player.waitUntil("the settings file changes speed and pitch") {
            playbackParameters == PlaybackParameters(1.15f, ratio(4))
        }
    }

    @Test
    fun privateCommandValidatesArgumentsAndLeavesNativeChangesOutOfSettings() {
        val player = connectController().also { controller = it }
        assertThat(onMain { player.isSessionCommandAvailable(COMMAND) }).isTrue()
        onMain { player.setMediaItem(fileItem(LONG_FIXTURE)) }
        onMain { player.playbackParameters = PlaybackParameters(1.6f, 1.3f) }

        assertThat(player.changeOptions(Bundle().apply { putString("speedPercent", "120") }))
            .isEqualTo(SessionError.ERROR_BAD_VALUE)
        assertThat(player.changeOptions(Bundle().apply { putInt("pitchSemitones", 13) }))
            .isEqualTo(SessionError.ERROR_BAD_VALUE)
        assertThat(player.changeOptions(Bundle().apply { putLong("speedPercent", 120); putBoolean("skipSilence", true) }))
            .isEqualTo(SessionError.ERROR_BAD_VALUE)
        assertThat(onMain { player.playbackParameters }).isEqualTo(PlaybackParameters(1.6f, 1.3f))
        assertThat(player.changeOptions(Bundle().apply { putInt("speedPercent", 120) }))
            .isEqualTo(SessionResult.RESULT_SUCCESS)
        player.waitUntil("the speed changes independently of the external pitch") {
            playbackParameters == PlaybackParameters(1.2f, 1.3f)
        }
        val saved = runBlocking { settings.data.first() }
        assertThat(saved[SPEED]).isEqualTo(120)
        assertThat(saved[PITCH]).isNull()
        assertThat(saved[SKIP_SILENCE]).isNull()

        onMain { player.playbackParameters = PlaybackParameters(1.8f, 1.25f) }
        assertThat(player.changeOptions(Bundle().apply { putInt("speedPercent", 120) }))
            .isEqualTo(SessionResult.RESULT_SUCCESS)
        player.waitUntil("selecting the same saved speed takes control again while keeping the new external pitch") {
            playbackParameters == PlaybackParameters(1.2f, 1.25f)
        }
    }

    @Test
    fun radioNeutralizesOptionsAndLocalPlaybackRestoresTheLatestSettings() {
        val player = connectController().also { controller = it }
        val local = fileItem(LONG_FIXTURE)
        val change = Bundle().apply { putInt("speedPercent", 140); putInt("pitchSemitones", -2) }
        assertThat(player.changeOptions(change)).isEqualTo(SessionError.ERROR_INVALID_STATE)
        onMain { player.setMediaItem(local) }
        assertThat(player.changeOptions(change)).isEqualTo(SessionResult.RESULT_SUCCESS)
        player.waitUntil("local playback has the requested options") {
            playbackParameters == PlaybackParameters(1.4f, ratio(-2))
        }
        onMain { player.setMediaItem(local.buildUpon().setMediaId(RadioPlayback.MEDIA_ID_PREFIX + "test").build()) }
        player.waitUntil("entering radio neutralizes playback options") {
            playbackParameters == PlaybackParameters.DEFAULT
        }
        assertThat(player.changeOptions(Bundle().apply { putInt("speedPercent", 180) }))
            .isEqualTo(SessionError.ERROR_INVALID_STATE)
        runBlocking { checkNotNull(SettingsFiles.edit(settings) { it[PITCH] = 3 }) }
        assertThat(onMain { player.playbackParameters }).isEqualTo(PlaybackParameters.DEFAULT)
        onMain { player.setMediaItem(local) }
        player.waitUntil("local playback restores the latest options") {
            playbackParameters == PlaybackParameters(1.4f, ratio(3))
        }
    }

    private fun MediaController.changeOptions(args: Bundle): Int =
        onMain { sendCustomCommand(COMMAND, args) }.get(10, TimeUnit.SECONDS).resultCode

    @Test
    fun audioEffectsAreValidatedPersistedAndResetThroughThePrivateCommand() {
        val player = connectController().also { controller = it }
        onMain { player.setMediaItem(fileItem(LONG_FIXTURE)) }
        val invalid = Bundle().apply { putInt("replayGainPreampDb", 13); putBoolean("transportFades", true) }
        assertThat(player.changeOptions(invalid)).isEqualTo(SessionError.ERROR_BAD_VALUE)
        assertThat(runBlocking { settings.data.first()[TRANSPORT_FADES] }).isNull()
        val changes = Bundle().apply {
            putString("replayGainMode", "automatic")
            putInt("replayGainPreampDb", -5)
            putBoolean("replayGainPreventClipping", false)
            putBoolean("transportFades", true)
        }
        assertThat(player.changeOptions(changes)).isEqualTo(SessionResult.RESULT_SUCCESS)
        val saved = runBlocking { settings.data.first() }
        assertThat(saved[REPLAY_GAIN_MODE]).isEqualTo("automatic")
        assertThat(saved[REPLAY_GAIN_PREAMP]).isEqualTo(-5)
        assertThat(saved[REPLAY_GAIN_PROTECTION]).isFalse()
        assertThat(saved[TRANSPORT_FADES]).isTrue()

        assertThat(player.changeOptions(PlaybackOptionChange.RESET.args())).isEqualTo(SessionResult.RESULT_SUCCESS)
        val reset = runBlocking { settings.data.first() }
        assertThat(reset[REPLAY_GAIN_MODE]).isEqualTo("off")
        assertThat(reset[REPLAY_GAIN_PREAMP]).isEqualTo(0)
        assertThat(reset[REPLAY_GAIN_PROTECTION]).isTrue()
        assertThat(reset[TRANSPORT_FADES]).isFalse()
    }

    private fun stopService() {
        context.stopService(Intent(context, PlaybackService::class.java))
        eventually("the playback service is not running") { !PlaybackService.isRunningForTests }
    }

    private fun ratio(semitones: Int): Float = 2.0.pow(semitones / 12.0).toFloat()

    private companion object {
        val COMMAND = SessionCommand("io.github.lorddetson.piplayer.playback.PLAYBACK_OPTIONS", Bundle.EMPTY)
        val SPEED = intPreferencesKey("playback_speed_percent")
        val PITCH = intPreferencesKey("playback_pitch_semitones")
        val SKIP_SILENCE = booleanPreferencesKey("playback_skip_silence")
        val REPLAY_GAIN_MODE = stringPreferencesKey("playback_replay_gain_mode")
        val REPLAY_GAIN_PREAMP = intPreferencesKey("playback_replay_gain_preamp_db")
        val REPLAY_GAIN_PROTECTION = booleanPreferencesKey("playback_replay_gain_prevent_clipping")
        val TRANSPORT_FADES = booleanPreferencesKey("playback_transport_fades")
    }
}

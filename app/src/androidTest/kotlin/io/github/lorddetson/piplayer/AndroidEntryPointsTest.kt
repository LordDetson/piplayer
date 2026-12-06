package io.github.lorddetson.piplayer

import android.app.Activity
import android.app.Instrumentation
import android.content.ClipData
import android.content.Intent
import android.content.pm.ShortcutManager
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.core.content.FileProvider
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.lorddetson.piplayer.playback.PlaybackTesting.connectController
import io.github.lorddetson.piplayer.playback.PlaybackTesting.onMain
import io.github.lorddetson.piplayer.ui.GrantAudioPermission
import io.github.lorddetson.piplayer.ui.player.PlayerTags
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class AndroidEntryPointsTest {

    private val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private var scenarioLaunch: Pair<MainActivity, Intent>? = null

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(GrantAudioPermission).around(compose)

    @Before
    fun rememberScenarioIntent() {
        compose.activityRule.scenario.onActivity { scenarioLaunch = it to Intent(it.intent) }
    }

    @After
    fun restoreScenarioIntent() {
        val (activity, intent) = scenarioLaunch ?: return
        // ActivityScenario matches lifecycle events against the original intent, which a real onNewIntent replaces.
        instrumentation.runOnMainSync { activity.intent = intent }
    }

    @Test
    fun theNowPlayingShortcutDoesNotStackDuplicateScreens() {
        val intent = shortcutIntent("now_playing", clearTop = true)
        val nowPlaying = hasTestTag(PlayerTags.NOW_PLAYING)

        launch(intent)
        compose.waitUntilAtLeastOneExists(nowPlaying, timeoutMillis = 5_000)
        launch(intent)
        compose.waitForIdle()

        compose.onNodeWithContentDescription(text(R.string.player_close_now_playing)).performClick()
        compose.waitUntilDoesNotExist(nowPlaying, timeoutMillis = 5_000)
    }

    @Test
    fun theIdentifyShortcutLaunchesOneAudioPickerAndCancelKeepsTheCurrentScreen() {
        val intent = shortcutIntent("identify_file", clearTop = true)
        assertThat(intent.action).isEqualTo(Intent.ACTION_MAIN)
        assertThat(intent.hasCategory(Intent.CATEGORY_LAUNCHER)).isTrue()
        assertThat(intent.getBooleanExtra("io.github.lorddetson.piplayer.extra.IDENTIFY_FILE", false)).isTrue()
        val request = AtomicReference<Intent>()
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? =
                if (intent.action == Intent.ACTION_OPEN_DOCUMENT) {
                    check(request.compareAndSet(null, intent)) { "More than one file picker was launched" }
                    Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
                } else {
                    null
                }
        }
        instrumentation.addMonitor(monitor)
        try {
            launch(intent)
            compose.waitUntil(timeoutMillis = 5_000) { request.get() != null }
            compose.waitForIdle()

            assertThat(request.get().getStringArrayExtra(Intent.EXTRA_MIME_TYPES)).containsExactlyInAnyOrder(
                "audio/*", "application/ogg",
            )
            compose.onNode(reviewHeading()).assertDoesNotExist()
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }

    @Test
    fun aShareWithoutAReadGrantNeverFallsThroughToPlayback() {
        val activity = compose.activity
        val directory = File(activity.filesDir, "crashes/shared").apply { mkdirs() }
        val file = File.createTempFile("shared-entrance-", ".mp3", directory)
        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.crashreports", file)
        val controller = connectController()
        val opened = CountDownLatch(1)
        val listener = object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (mediaItem?.mediaId == uri.toString()) opened.countDown()
            }
        }
        try {
            TestFiles.assets.open("playback/snippet-60s.mp3").use { input ->
                file.outputStream().use { input.copyTo(it) }
            }
            onMain { controller.addListener(listener) }

            // Same-app access keeps the fixture readable to the legacy OpenWith path even without a read-grant flag.
            launch(
                Intent(Intent.ACTION_SEND)
                    .setClass(activity, MainActivity::class.java)
                    .setType("audio/mpeg")
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .apply { clipData = ClipData.newRawUri("shared song", uri) },
            )

            assertThat(opened.await(5, TimeUnit.SECONDS)).describedAs("the share must not start playback").isFalse()
            compose.onNode(reviewHeading()).assertDoesNotExist()
        } finally {
            onMain {
                controller.removeListener(listener)
                val inserted = (0 until controller.mediaItemCount)
                    .firstOrNull { controller.getMediaItemAt(it).mediaId == uri.toString() }
                if (inserted != null) controller.removeMediaItem(inserted)
                controller.release()
            }
            file.delete()
        }
    }

    private fun shortcutIntent(id: String, clearTop: Boolean): Intent {
        val shortcuts = checkNotNull(compose.activity.getSystemService(ShortcutManager::class.java))
        compose.waitUntil(timeoutMillis = 5_000) { shortcuts.dynamicShortcuts.any { it.id == id } }
        val intent = checkNotNull(shortcuts.dynamicShortcuts.single { it.id == id }.intent)
        assertThat(intent.component?.className).isEqualTo(MainActivity::class.java.name)
        assertThat(intent.flags and Intent.FLAG_ACTIVITY_SINGLE_TOP).isNotZero()
        assertThat(intent.flags and Intent.FLAG_ACTIVITY_CLEAR_TOP != 0).isEqualTo(clearTop)
        return intent
    }

    private fun launch(intent: Intent) {
        compose.activityRule.scenario.onActivity { it.startActivity(Intent(intent)) }
    }

    private fun reviewHeading() =
        hasText(text(R.string.identify)) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)

    private fun text(id: Int) = compose.activity.getString(id)
}

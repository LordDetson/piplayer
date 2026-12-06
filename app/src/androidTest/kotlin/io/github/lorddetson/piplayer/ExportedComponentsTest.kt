package io.github.lorddetson.piplayer

import android.content.Intent
import android.content.pm.ComponentInfo
import android.content.pm.PackageManager
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.lorddetson.piplayer.playback.PlaybackService
import org.assertj.core.api.Assertions.assertThat
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Only the launcher activity, the playback service and the cover provider may be reachable from other apps. Library components that
 * are exported must be protected by a permission that ordinary apps cannot hold.
 */
@RunWith(AndroidJUnit4::class)
class ExportedComponentsTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun onlyIntendedComponentsAreExported() {
        val info = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_ACTIVITIES or PackageManager.GET_SERVICES or
                PackageManager.GET_RECEIVERS or PackageManager.GET_PROVIDERS,
        )
        val components: List<ComponentInfo> =
            info.activities.orEmpty().toList() + info.services.orEmpty() + info.receivers.orEmpty() +
                info.providers.orEmpty()

        val exported = components.filter { it.exported }.map { it.name to permissionOf(it) }
        val allowed = if (BuildConfig.DEBUG) ALLOWED + DEBUG_ONLY else ALLOWED

        assertThat(exported).isSubsetOf(allowed)
        assertThat(exported).contains(MainActivity::class.java.name to null, PlaybackService::class.java.name to null)
    }

    @Test
    fun controllersAndBrowsersFindThePlaybackService() {
        for (action in listOf("androidx.media3.session.MediaLibraryService", "android.media.browse.MediaBrowserService")) {
            val services = context.packageManager.queryIntentServices(Intent(action).setPackage(context.packageName), 0)

            assertThat(services.map { it.serviceInfo.name }).describedAs(action)
                .containsExactly(PlaybackService::class.java.name)
        }
    }

    @Test
    fun mediaButtonsFindTheMediaButtonReceiver() {
        val receivers = context.packageManager.queryBroadcastReceivers(
            Intent(Intent.ACTION_MEDIA_BUTTON).setPackage(context.packageName),
            0,
        )

        assertThat(receivers.map { it.activityInfo.name }).contains("androidx.media3.session.MediaButtonReceiver")
    }

    @Test
    fun audioFilesFromOtherAppsOpenPiPlayer() {
        for (type in listOf("audio/mpeg", "audio/flac", "audio/ogg", "application/ogg")) {
            val activities = context.packageManager.queryIntentActivities(
                Intent(Intent.ACTION_VIEW)
                    .setPackage(context.packageName)
                    .addCategory(Intent.CATEGORY_DEFAULT)
                    .setDataAndType(Uri.parse("content://com.example.files/song"), type),
                PackageManager.MATCH_DEFAULT_ONLY,
            )

            assertThat(activities.map { it.activityInfo.name }).describedAs(type)
                .contains(MainActivity::class.java.name)
        }
    }

    @Test
    fun onlyAudioContentIsClaimedAsOpenWith() {
        for (intent in listOf(
            Intent(Intent.ACTION_VIEW)
                .setPackage(context.packageName)
                .addCategory(Intent.CATEGORY_DEFAULT)
                .setDataAndType(Uri.parse("file:///sdcard/Music/song.mp3"), "audio/mpeg"),
            Intent(Intent.ACTION_VIEW)
                .setPackage(context.packageName)
                .addCategory(Intent.CATEGORY_DEFAULT)
                .setDataAndType(Uri.parse("content://com.example.files/note"), "text/plain"),
        )) {
            val activities = context.packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)

            assertThat(activities.map { it.activityInfo.name }).describedAs(intent.toString()).doesNotContain(
                MainActivity::class.java.name,
            )
        }
    }

    @Test
    fun theSharesheetFindsMainActivityForOneAudioFile() {
        for (type in listOf("audio/mpeg", "audio/flac", "audio/ogg", "application/ogg")) {
            val intent = Intent(Intent.ACTION_SEND).setPackage(context.packageName).setType(type)
            val activities = context.packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)

            assertThat(activities.map { it.activityInfo.name }).describedAs(type)
                .containsExactly(MainActivity::class.java.name)
        }
    }

    @Test
    fun unrelatedAndMultipleSharesDoNotFindPiPlayer() {
        for ((action, type) in listOf(Intent.ACTION_SEND to "text/plain", Intent.ACTION_SEND_MULTIPLE to "audio/mpeg")) {
            val intent = Intent(action).setPackage(context.packageName).setType(type)
            val activities = context.packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)

            assertThat(activities.map { it.activityInfo.name }).describedAs(intent.toString()).isEmpty()
        }
    }

    private fun permissionOf(component: ComponentInfo): String? = when (component) {
        is android.content.pm.ActivityInfo -> component.permission
        is android.content.pm.ServiceInfo -> component.permission
        is android.content.pm.ProviderInfo -> component.readPermission
        else -> null
    }

    private companion object {
        val ALLOWED = listOf(
            MainActivity::class.java.name to null,
            // Every controller may control playback through the media session (docs/playback.md §1.4).
            PlaybackService::class.java.name to null,
            // The system sends headset buttons here after the process died (docs/playback.md §4.5).
            "androidx.media3.session.MediaButtonReceiver" to null,
            "androidx.profileinstaller.ProfileInstallReceiver" to "android.permission.DUMP",
            // Media3's answer to the Bluetooth stack's media player probe on API 36 and 37.
            "androidx.media3.session.BluetoothValidationActivity" to "android.permission.BLUETOOTH_PRIVILEGED",
            // Covers for controllers; each open checks its caller in code (docs/library.md §13.8.3, CoverProviderTest).
            "io.github.lorddetson.piplayer.covers.CoverProvider" to null,
            // WorkManager's job service and diagnostics receiver (batches, TI §8): both need a signature or system
            // permission that no ordinary app holds, so nothing of PiPlayer's own is reachable through them.
            "androidx.work.impl.background.systemjob.SystemJobService" to "android.permission.BIND_JOB_SERVICE",
            "androidx.work.impl.diagnostics.DiagnosticsReceiver" to "android.permission.DUMP",
        )

        /** Added only to debug builds by debugImplementation tooling: Compose previews and Compose UI tests. */
        val DEBUG_ONLY = listOf(
            "androidx.compose.ui.tooling.PreviewActivity" to null,
            "androidx.activity.ComponentActivity" to null,
        )
    }
}

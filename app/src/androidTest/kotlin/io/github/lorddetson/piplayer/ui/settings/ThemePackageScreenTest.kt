package io.github.lorddetson.piplayer.ui.settings

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.IntentCompat
import androidx.datastore.preferences.core.Preferences
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lorddetson.piplayer.R
import io.github.lorddetson.piplayer.TestFiles
import io.github.lorddetson.piplayer.settings.AppLanguageSettings
import io.github.lorddetson.piplayer.settings.AppearanceSettings
import io.github.lorddetson.piplayer.settings.ArtworkShapePreset
import io.github.lorddetson.piplayer.settings.LibraryRowOptions
import io.github.lorddetson.piplayer.settings.LibraryRowRole
import io.github.lorddetson.piplayer.settings.SurfaceShapePreset
import io.github.lorddetson.piplayer.settings.ThemeShapes
import io.github.lorddetson.piplayer.settings.BottomDestination
import io.github.lorddetson.piplayer.settings.bottomNavigationLayouts
import io.github.lorddetson.piplayer.settings.CustomTheme
import io.github.lorddetson.piplayer.settings.CustomThemesSettings
import io.github.lorddetson.piplayer.settings.CustomThemeWrite
import io.github.lorddetson.piplayer.settings.NowPlayingLayout
import io.github.lorddetson.piplayer.settings.MiniPlayerElement
import io.github.lorddetson.piplayer.settings.NowPlayingElement
import io.github.lorddetson.piplayer.settings.SettingsFiles
import io.github.lorddetson.piplayer.settings.miniPlayerPanels
import io.github.lorddetson.piplayer.settings.nowPlayingPanels
import io.github.lorddetson.piplayer.settings.ThemeMode
import io.github.lorddetson.piplayer.settings.ThemePackageCodec
import io.github.lorddetson.piplayer.settings.ThemePackageRead
import io.github.lorddetson.piplayer.settings.UiCanvasSettings
import io.github.lorddetson.piplayer.settings.UiIconAsset
import io.github.lorddetson.piplayer.settings.UiIconFormat
import io.github.lorddetson.piplayer.settings.UiSurface
import io.github.lorddetson.piplayer.settings.librarytabs.LibraryTabsSettings
import io.github.lorddetson.piplayer.ui.theme.PiPlayerTheme
import java.io.File
import java.nio.file.Files
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
class ThemePackageScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val context = TestFiles.targetContext
    private val settings = AppearanceSettings(context)
    private val preferences = SettingsFiles.settings(context)
    private lateinit var packageFile: File
    private lateinit var initialPreferences: Preferences
    private var importUri: Uri? = null
    private var shareUnavailable = false
    private val choosers = CopyOnWriteArrayList<Intent>()
    private val screenOwner = object : LifecycleOwner {
        override val lifecycle = LifecycleRegistry(this)
    }

    @Before
    fun setInitialAppearance() {
        packageFile = File.createTempFile("theme-package-", ".json", context.cacheDir)
        runBlocking {
            initialPreferences = preferences.data.first()
            settings.setTheme(ThemeMode.SYSTEM)
            settings.setNowPlayingLayout(NowPlayingLayout.STANDARD)
        }
        val picker = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(
                    requestCode: Int,
                    contract: ActivityResultContract<I, O>,
                    input: I,
                    options: ActivityOptionsCompat?,
                ) {
                    when (contract) {
                        is ActivityResultContracts.OpenDocument -> dispatchResult(requestCode, importUri ?: Uri.fromFile(packageFile))
                        is ActivityResultContracts.CreateDocument -> dispatchResult(requestCode, Uri.fromFile(packageFile))
                        is ActivityResultContracts.StartActivityForResult -> {
                            if (shareUnavailable) throw ActivityNotFoundException()
                            choosers.add(input as Intent)
                            dispatchResult(requestCode, Activity.RESULT_CANCELED, null)
                        }
                        else -> error("Unexpected contract: ${contract::class.java.name}")
                    }
                }
            }
        }
        compose.runOnUiThread { screenOwner.lifecycle.currentState = Lifecycle.State.RESUMED }
        compose.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker, LocalLifecycleOwner provides screenOwner) {
                PiPlayerTheme { SettingsScreen(onBack = {}, onOpenFolders = {}) }
            }
        }
    }

    @After
    fun resetAppearance() {
        compose.runOnIdle { screenOwner.lifecycle.currentState = Lifecycle.State.DESTROYED }
        packageFile.delete()
        runBlocking { preferences.updateData { initialPreferences } }
    }

    @Test
    fun reviewCancelApplyAndUndoAThemePackage() {
        packageFile.writeText("""{"version":1,"name":"Round trip","base":"graphite","layout":"expanded",
            "palette":{"backgroundRgb":12345}}""")
        importPackage()
        await("theme_package_preview")
        assertThat(settings.read().customTheme).isNull()
        assertThat(settings.read().nowPlayingLayout).isEqualTo(NowPlayingLayout.STANDARD)
        compose.onNodeWithTag("theme_package_cancel").performClick()
        assertThat(settings.read().customTheme).isNull()

        importPackage()
        await("theme_package_preview")
        compose.onNodeWithTag("theme_package_apply").performClick()
        compose.waitUntil(5_000) { settings.read().customTheme?.name == "Round trip" }
        assertThat(settings.read().customTheme?.palette?.backgroundRgb).isEqualTo(12345)
        assertThat(settings.read().nowPlayingLayout).isEqualTo(NowPlayingLayout.EXPANDED)
        val savedTheme = checkNotNull(settings.read().customTheme)
        val panel = LibraryTabsSettings(context)
        val playerPanel = nowPlayingPanels.forContext(context)
        val mini = miniPlayerPanels.forContext(context)
        val navigation = bottomNavigationLayouts.forContext(context)
        runBlocking {
            val inherited = panel.panel.first().layout
            panel.setButtonVisible("search", "search" in inherited.buttons.hidden, savedTheme.id)
            panel.setVisible("artists", false, savedTheme.id)
            playerPanel.edit(savedTheme.id) { current -> current.copy(hidden = current.hidden + NowPlayingElement.COVER) }
            mini.edit(savedTheme.id) { current ->
                current.move(MiniPlayerElement.PLAY_PAUSE, MiniPlayerElement.COVER)
                    .copy(hidden = current.hidden + MiniPlayerElement.TRACK_INFO, progressAtBottom = true)
            }
            navigation.edit(savedTheme.id) { it.move(BottomDestination.SEARCH, BottomDestination.LIBRARY).hide(BottomDestination.FIX) }
        }

        compose.onNodeWithTag("theme_package_export").performScrollTo().performClick()
        await("theme_package_status")
        val exported = packageFile.inputStream().use(ThemePackageCodec::decode) as ThemePackageRead.Loaded
        assertThat(exported.theme.panel).isEqualTo(runBlocking { panel.panel.first().layout })
        assertThat(exported.theme.player?.hidden).contains(NowPlayingElement.COVER)
        assertThat(exported.theme.miniPlayer).isEqualTo(runBlocking { mini.state.first().panel })
        assertThat(exported.theme.navigation).isEqualTo(runBlocking { navigation.state.first().panel })

        await("theme_package_undo")
        compose.onNodeWithTag("theme_package_undo").performScrollTo().performClick()
        compose.waitUntil(5_000) { settings.read().customTheme == null }
        assertThat(settings.read().nowPlayingLayout).isEqualTo(NowPlayingLayout.STANDARD)
        compose.onNodeWithTag("saved_theme_${savedTheme.id}").performScrollTo().performClick()
        compose.waitUntil(5_000) { settings.read().customTheme?.id == savedTheme.id }
        assertThat(settings.read().nowPlayingLayout).isEqualTo(exported.theme.layout)
        assertThat(runBlocking { panel.panel.first().layout }).isEqualTo(exported.theme.panel)
        assertThat(runBlocking { playerPanel.state.first().panel }).isEqualTo(exported.theme.player)
        assertThat(runBlocking { mini.state.first().panel }).isEqualTo(exported.theme.miniPlayer)
        assertThat(runBlocking { navigation.state.first().panel }).isEqualTo(exported.theme.navigation)

        runBlocking { settings.setTheme(ThemeMode.SYSTEM) }
        assertThat(runBlocking { panel.panel.first().layout }).isNotEqualTo(exported.theme.panel)
        importPackage()
        await("theme_package_preview")
        compose.onNodeWithTag("theme_package_apply").performClick()
        compose.waitUntil(5_000) { settings.read().customTheme?.id?.let { it != savedTheme.id } == true }
        assertThat(runBlocking { panel.panel.first().layout }).isEqualTo(exported.theme.panel)
        assertThat(runBlocking { playerPanel.state.first().panel }).isEqualTo(exported.theme.player)
        assertThat(runBlocking { mini.state.first().panel }).isEqualTo(exported.theme.miniPlayer)
        assertThat(runBlocking { navigation.state.first().panel }).isEqualTo(exported.theme.navigation)
    }

    @Test
    fun exportProducesAReadablePackageAndAnInvalidImportKeepsTheCurrentAppearance() {
        compose.onNodeWithTag("theme_package_export").performScrollTo().performClick()
        await("theme_package_status")
        val export = packageFile.inputStream().use(ThemePackageCodec::decode)
        assertThat(export).isInstanceOf(ThemePackageRead.Loaded::class.java)
        assertThat((export as ThemePackageRead.Loaded).theme.layout).isEqualTo(NowPlayingLayout.STANDARD)

        packageFile.writeText("""{"version":1,"name":"Broken","base":"graphite","code":"test"}""")
        importPackage()
        await("theme_package_error")
        assertThat(settings.read().theme).isEqualTo(ThemeMode.SYSTEM)
        assertThat(settings.read().customTheme).isNull()
    }

    @Test
    fun previewsAppliesExportsAndUndoesPortableVisualOptions() {
        val before = settings.read()
        packageFile.writeText(
            """{"version":11,"name":"Portable shapes","base":"graphite",
                "shapes":{"surface":"rounded","artwork":"circle"},
                "libraryRows":{"hidden":["artwork","track_count"]}}""",
        )
        importPackage()
        await("theme_package_preview")
        compose.onNodeWithTag("theme_package_artwork_shape").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("theme_package_library_rows").performScrollTo().assertIsDisplayed()
        assertThat(settings.read()).isEqualTo(before)
        compose.onNodeWithTag("theme_package_apply").performClick()
        compose.waitUntil(5_000) { settings.read().customTheme?.name == "Portable shapes" }
        val shapes = ThemeShapes(SurfaceShapePreset.ROUNDED, ArtworkShapePreset.CIRCLE)
        val rows = LibraryRowOptions(setOf(LibraryRowRole.ARTWORK, LibraryRowRole.TRACK_COUNT))
        assertThat(settings.read().shapes).isEqualTo(shapes)
        assertThat(settings.read().libraryRows).isEqualTo(rows)

        compose.onNodeWithTag("theme_package_export").performScrollTo().performClick()
        await("theme_package_status")
        val exported = packageFile.inputStream().use(ThemePackageCodec::decode) as ThemePackageRead.Loaded
        assertThat(exported.theme.shapes).isEqualTo(shapes)
        assertThat(exported.theme.libraryRows).isEqualTo(rows)
        compose.onNodeWithTag("theme_package_undo").performScrollTo().performClick()
        compose.waitUntil(5_000) { settings.read() == before }
    }

    @Test
    fun aThemeWithAnUnknownCanvasControlIsRejectedBeforePreview() {
        assertInvalidPackageDoesNotChangeSettings(
            """{"version":6,"name":"Broken canvas","base":"graphite","canvases":{"panels":{"NOW_PLAYING":{"items":[
                {"id":"now:missing","bounds":{"x":0,"y":0,"width":100,"height":100}}
            ]}}}}""",
        )
    }

    @Test
    fun aThemeWithAnUnknownLibraryRowRoleIsRejectedBeforePreview() {
        assertInvalidPackageDoesNotChangeSettings(
            """{"version":11,"name":"Invalid role","base":"graphite",
                "shapes":{"surface":"square"},"libraryRows":{"hidden":["playing"]}}""",
        )
    }

    @Test
    fun aThemeWithAnUnreadablePngIsRejectedBeforePreview() {
        assertInvalidPackageDoesNotChangeSettings(
            """{"version":6,"name":"Broken icon","base":"graphite","canvases":{"panels":{"NOW_PLAYING":{"items":[
                {"id":"now:play_pause","bounds":{"x":0,"y":0,"width":100,"height":100},
                "style":{"icon":{"format":"PNG","payload":"not base64"}}}
            ]}}}}""",
        )
    }

    @Test
    fun aLegacyThemeWithAValidPngCanBeReviewedAndSaved() {
        val png = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR4nGNQjl//HwAECwIxGQ+COAAAAABJRU5ErkJggg=="
        val before = runBlocking { preferences.data.first() }
        packageFile.writeText(
            """{"version":6,"name":"Legacy icon","base":"graphite","canvases":{"panels":{"NOW_PLAYING":{"items":[
                {"id":"now:play_pause","bounds":{"x":0,"y":0,"width":100,"height":100},
                "style":{"icon":{"format":"PNG","payload":"$png"}}}
            ]}}}}""",
        )

        importPackage()
        await("theme_package_preview")
        assertThat(runBlocking { preferences.data.first() }).isEqualTo(before)
        compose.onNodeWithTag("theme_package_cancel").performClick()
        assertThat(runBlocking { preferences.data.first() }).isEqualTo(before)

        importPackage()
        await("theme_package_preview")
        compose.onNodeWithTag("theme_package_apply").performClick()
        compose.waitUntil(5_000) { settings.read().customTheme?.name == "Legacy icon" }
        val saved = runBlocking { UiCanvasSettings(context).state.first().layouts.panels.getValue(UiSurface.NOW_PLAYING) }
        assertThat(saved.items.single().style.icon).isEqualTo(UiIconAsset(UiIconFormat.PNG, png))
    }

    private fun assertInvalidPackageDoesNotChangeSettings(json: String) {
        val original = CustomTheme("Current theme", ThemeMode.DARK)
        runBlocking {
            SettingsFiles.edit(preferences) {
                CustomThemesSettings.storeTheme(it, original, select = true)
                it[AppearanceSettings.MOOD_BACKGROUND] = false
            }
            settings.setNowPlayingLayout(NowPlayingLayout.EXPANDED)
        }
        val before = runBlocking { preferences.data.first() }
        val locale = AppLanguageSettings.transactionLocale(context)
        val language = locale.read()

        packageFile.writeText(json)
        importPackage()
        compose.waitUntilAtLeastOneExists(hasTestTag("theme_package_preview") or hasTestTag("theme_package_error"), 5_000)
        assertThat(runBlocking { preferences.data.first() }).isEqualTo(before)
        assertThat(locale.read()).isEqualTo(language)
        compose.onNodeWithTag("theme_package_preview").assertDoesNotExist()
        compose.onNodeWithTag("theme_package_apply").assertDoesNotExist()
        compose.onNodeWithTag("theme_package_error").performScrollTo().assertTextEquals(
            compose.activity.getString(R.string.theme_package_invalid),
        )
    }

    @Test
    fun anOversizedModernThemeShowsTheSizeErrorInEnglishAndRussian() {
        val modernPackage = """{"version":6,"name":"Test","base":"system","canvases":{"panels":{}}}"""
        packageFile.writeText(modernPackage.padEnd(ThemePackageCodec.MAX_BYTES + 1, ' '))

        importPackage()

        await("theme_package_error")
        compose.onNodeWithTag("theme_package_error").performScrollTo().assertIsDisplayed()
            .assertTextEquals(compose.activity.getString(R.string.theme_package_too_large))
        compose.onNodeWithTag("theme_package_preview").assertDoesNotExist()
        assertThat(settings.read().theme).isEqualTo(ThemeMode.SYSTEM)
        assertThat(settings.read().customTheme).isNull()

        val translations = mapOf(
            Locale.ENGLISH to "This theme package is too large.",
            Locale.forLanguageTag("ru") to "Пакет темы слишком большой.",
        )
        for ((locale, expected) in translations) {
            val configuration = Configuration(context.resources.configuration).apply { setLocale(locale) }
            val localized = context.createConfigurationContext(configuration)
            assertThat(localized.getString(R.string.theme_package_too_large)).describedAs(locale.toLanguageTag())
                .isEqualTo(expected)
        }
    }

    @Test
    fun shareSendsImmutableJsonSnapshotsThatCanBeImportedAndUndone() {
        val first = sharePackage(1)
        val initialBytes = checkNotNull(context.contentResolver.openInputStream(first)).use { it.readBytes() }
        val expected = decodeSharedPackage(first)
        assertThat(expected.theme.layout).isEqualTo(NowPlayingLayout.STANDARD)

        runBlocking { settings.setNowPlayingLayout(NowPlayingLayout.EXPANDED) }
        val second = sharePackage(2)
        assertThat(second).isNotEqualTo(first)
        assertThat(decodeSharedPackage(second).theme.layout).isEqualTo(NowPlayingLayout.EXPANDED)
        val retainedBytes = checkNotNull(context.contentResolver.openInputStream(first)).use { it.readBytes() }
        assertThat(retainedBytes).isEqualTo(initialBytes)

        importUri = first
        importPackage()
        await("theme_package_preview")
        assertThat(settings.read().customTheme).isNull()
        assertThat(settings.read().nowPlayingLayout).isEqualTo(NowPlayingLayout.EXPANDED)
        compose.onNodeWithTag("theme_package_apply").performClick()
        compose.waitUntil(5_000) { settings.read().customTheme?.name == expected.theme.name }
        assertThat(settings.read().nowPlayingLayout).isEqualTo(NowPlayingLayout.STANDARD)
        await("theme_package_undo")
        compose.onNodeWithTag("theme_package_undo").performScrollTo().performClick()
        compose.waitUntil(5_000) { settings.read().customTheme == null }
        assertThat(settings.read().nowPlayingLayout).isEqualTo(NowPlayingLayout.EXPANDED)
        assertThat(choosers).hasSize(2)
    }

    @Test
    fun shareWaitsForTheForegroundAndLaunchesOnce() {
        compose.runOnIdle { screenOwner.lifecycle.currentState = Lifecycle.State.STARTED }
        clickShare()
        compose.runOnIdle {
            assertThat(choosers).isEmpty()
            screenOwner.lifecycle.currentState = Lifecycle.State.RESUMED
        }
        assertThat(decodeSharedPackage(awaitSharedPackage(1)).theme.layout).isEqualTo(NowPlayingLayout.STANDARD)
        compose.runOnIdle {
            screenOwner.lifecycle.currentState = Lifecycle.State.STARTED
            screenOwner.lifecycle.currentState = Lifecycle.State.RESUMED
        }
        compose.runOnIdle { assertThat(choosers).hasSize(1) }
    }

    @Test
    fun anUnavailableChooserLeavesEarlierSnapshotsIntactAndTheNextShareWorks() = withIsolatedShareCache { directory ->
        val now = System.currentTimeMillis()
        val previousBytes = ThemePackageCodec.encode(runBlocking { settings.exportThemePackage { "Earlier theme" } })
        val recent = (1..16).map { seedSnapshot(directory, "theme-$it.json", now - (17 - it) * 10_000L, previousBytes) }
        shareUnavailable = true
        clickShare()
        await("theme_package_error")
        assertThat(choosers).isEmpty()
        assertThat(directory.listFiles()).containsExactlyInAnyOrderElementsOf(recent)
        recent.forEach { assertThat(it.readBytes()).isEqualTo(previousBytes) }

        runBlocking { settings.setNowPlayingLayout(NowPlayingLayout.EXPANDED) }
        val expected = ThemePackageCodec.encode(runBlocking { settings.exportThemePackage { context.getString(it.label) } })
        shareUnavailable = false
        val uri = sharePackage(1)
        assertThat(checkNotNull(context.contentResolver.openInputStream(uri)).use { it.readBytes() }).isEqualTo(expected)
        assertThat(decodeSharedPackage(uri).theme.layout).isEqualTo(NowPlayingLayout.EXPANDED)
        assertThat(recent.first()).doesNotExist()
        recent.drop(1).forEach { assertThat(it.readBytes()).isEqualTo(previousBytes) }
        assertThat(directory.listFiles()).hasSize(16)
        assertThat(settings.read().customTheme).isNull()
    }

    @Test
    fun anUnencodableThemeShowsAnErrorWithoutLaunchingTheChooser() {
        val unencodable = CustomTheme("X".repeat(81))
        val saved = runBlocking { CustomThemesSettings(context).save(unencodable, select = true) }
        assertThat(saved).isEqualTo(CustomThemeWrite.STORED)
        clickShare()
        await("theme_package_error")
        assertThat(choosers).isEmpty()
        assertThat(settings.read().customTheme).isEqualTo(unencodable)

        runBlocking { settings.setTheme(ThemeMode.SYSTEM) }
        assertThat(decodeSharedPackage(sharePackage(1)).theme.layout).isEqualTo(NowPlayingLayout.STANDARD)
    }

    @Test
    fun sharePrunesExpiredAndExcessSnapshotsAndClearsUnfinishedFiles() = withIsolatedShareCache { directory ->
        val now = System.currentTimeMillis()
        val old = seedSnapshot(directory, "theme-expired.json", now - TimeUnit.DAYS.toMillis(2))
        val unfinished = seedSnapshot(directory, "theme-interrupted.part", now)
        val recent = (1..17).map { seedSnapshot(directory, "theme-$it.json", now - (18 - it) * 10_000L) }

        val uri = sharePackage(1)
        assertThat(decodeSharedPackage(uri).theme.layout).isEqualTo(NowPlayingLayout.STANDARD)
        assertThat(old).doesNotExist()
        assertThat(unfinished).doesNotExist()
        assertThat(recent.take(2)).allSatisfy { assertThat(it).doesNotExist() }
        assertThat(recent.drop(2)).allSatisfy { assertThat(it).isFile() }
        assertThat(directory.listFiles()).hasSize(16)
    }

    private fun withIsolatedShareCache(test: (File) -> Unit) {
        val directory = File(context.cacheDir, "shared-themes")
        val backup = Files.createTempDirectory(context.cacheDir.toPath(), "theme-share-test").resolve(directory.name)
        val hadCache = directory.exists()
        if (hadCache) Files.move(directory.toPath(), backup)
        try {
            check(directory.mkdir())
            test(directory)
        } finally {
            check(directory.deleteRecursively())
            if (hadCache) Files.move(backup, directory.toPath())
            Files.delete(backup.parent)
        }
    }

    private fun seedSnapshot(directory: File, name: String, modified: Long, bytes: ByteArray = byteArrayOf()) = File(directory, name).apply {
        writeBytes(bytes)
        check(setLastModified(modified))
    }

    @Test
    fun thePackagePreviewUsesPanelTextEvenWhenAllThreeColorsMatch() {
        packageFile.writeText("""{"version":1,"name":"Matching colors","base":"graphite",
            "palette":{"accentRgb":0,"backgroundRgb":0,"surfaceRgb":0,"textRgb":65280,"automaticText":false}}""")
        importPackage()
        await("theme_package_preview")
        val label = context.getString(ThemeMode.GRAPHITE.label)
        val results = mutableListOf<TextLayoutResult>()
        compose.onNode(hasText(label) and hasAnyAncestor(hasTestTag("theme_package_preview")))
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        assertThat(results.single().layoutInput.style.color).isEqualTo(Color(0xFF00FF00))
        compose.onNodeWithTag("theme_package_cancel").performClick()
    }

    private fun importPackage() = compose.onNodeWithTag("theme_package_import").performScrollTo().performClick()

    private fun clickShare() = compose.onNodeWithTag("theme_package_share").performScrollTo().performClick()

    private fun sharePackage(count: Int): Uri {
        clickShare()
        return awaitSharedPackage(count)
    }

    private fun awaitSharedPackage(count: Int): Uri {
        compose.waitUntil(5_000) { choosers.size >= count }
        compose.waitUntilExactlyOneExists(hasTestTag("theme_package_share") and isEnabled(), timeoutMillis = 5_000)
        assertThat(choosers).hasSize(count)
        val chooser = choosers[count - 1]
        assertThat(chooser.action).isEqualTo(Intent.ACTION_CHOOSER)
        val send = checkNotNull(IntentCompat.getParcelableExtra(chooser, Intent.EXTRA_INTENT, Intent::class.java))
        assertThat(send.action).isEqualTo(Intent.ACTION_SEND)
        assertThat(send.type).isEqualTo("application/json")
        val uri = checkNotNull(IntentCompat.getParcelableExtra(send, Intent.EXTRA_STREAM, Uri::class.java))
        assertThat(uri.scheme).isEqualTo("content")
        assertThat(context.contentResolver.getType(uri)).isEqualTo("application/json")
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)!!.use { cursor ->
            assertThat(cursor.moveToFirst()).isTrue()
            assertThat(cursor.getString(0)).isEqualTo("PiPlayer-theme.json")
        }
        for (intent in listOf(chooser, send)) {
            val clip = checkNotNull(intent.clipData)
            assertThat(clip.itemCount).isEqualTo(1)
            assertThat(clip.getItemAt(0).uri).isEqualTo(uri)
            val grantFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
            assertThat(intent.flags and grantFlags).isEqualTo(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return uri
    }

    private fun decodeSharedPackage(uri: Uri): ThemePackageRead.Loaded {
        val decoded = checkNotNull(context.contentResolver.openInputStream(uri)).use(ThemePackageCodec::decode)
        assertThat(decoded).isInstanceOf(ThemePackageRead.Loaded::class.java)
        return decoded as ThemePackageRead.Loaded
    }

    private fun await(tag: String) = compose.waitUntilExactlyOneExists(hasTestTag(tag), timeoutMillis = 5_000)
}

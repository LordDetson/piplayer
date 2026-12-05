package io.github.lorddetson.piplayer.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lorddetson.piplayer.MainActivity
import io.github.lorddetson.piplayer.R
import io.github.lorddetson.piplayer.crash.CrashText
import io.github.lorddetson.piplayer.crash.DeviceInfo
import io.github.lorddetson.piplayer.ui.GrantAudioPermission
import org.assertj.core.api.Assertions.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class ProblemReportSettingsTest {

    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(GrantAudioPermission).around(compose)

    private fun text(id: Int) = compose.activity.getString(id)

    @Test
    fun aboutPreviewsTheGeneralReportAndOnlyCopiesOnRequest() {
        val settings = hasContentDescription(text(R.string.settings_open))
        compose.waitUntilAtLeastOneExists(settings, timeoutMillis = 10_000)
        compose.onNode(settings).performClick()

        val about = hasText(text(R.string.settings_about))
        compose.waitUntilAtLeastOneExists(about, timeoutMillis = 10_000)
        compose.onNode(about).performScrollTo()

        val inDialog = hasAnyAncestor(isDialog())
        val report = hasText(text(R.string.problem_report_title))
        val row = compose.onNode(report and !inDialog).performScrollTo()
        val expected = CrashText.header(DeviceInfo.current())
        val preview = compose.onNode(hasText(expected) and inDialog)
        val clipboard = compose.activity.getSystemService(ClipboardManager::class.java)
        val sentinel = "Existing clipboard"
        val previousClip = compose.runOnIdle {
            clipboard.primaryClip.also { clipboard.setPrimaryClip(ClipData.newPlainText("Test", sentinel)) }
        }
        fun clipboardText() = compose.runOnIdle { clipboard.primaryClip?.getItemAt(0)?.text?.toString() }

        try {
            row.performClick()
            compose.onNode(report and inDialog).assertExists()
            preview.assertIsDisplayed()
            compose.onNode(hasText(text(R.string.problem_report_include_trace)) and inDialog).assertDoesNotExist()
            assertThat(clipboardText()).isEqualTo(sentinel)

            compose.onNode(hasText(text(R.string.settings_dialog_cancel)) and inDialog).performClick()
            compose.onNode(isDialog()).assertDoesNotExist()
            assertThat(clipboardText()).isEqualTo(sentinel)

            row.performClick()
            preview.assertIsDisplayed()
            compose.onNode(hasText(text(R.string.problem_report_copy)) and inDialog).performClick()
            compose.onNode(isDialog()).assertDoesNotExist()
            assertThat(clipboardText()).isEqualTo(expected)
        } finally {
            compose.runOnIdle {
                if (previousClip == null) clipboard.clearPrimaryClip() else clipboard.setPrimaryClip(previousClip)
            }
        }
    }
}

package io.github.lorddetson.piplayer.ui.settings

import android.app.Activity
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
class InstalledRadioRotationTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun rotatingKeepsTheAddStationDraftAndItsValidationError() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue("Requires the optional Radio split", context.applicationInfo.splitNames.orEmpty().contains("radio"))
        val intent = Intent().setClassName(context.packageName, RADIO_ACTIVITY)
        ActivityScenario.launch<Activity>(intent).use { scenario ->
            rotate(scenario, ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, Configuration.ORIENTATION_PORTRAIT)
            compose.onNodeWithTag("radio-section-my-stations").performClick()
            compose.waitUntilExactlyOneExists(hasTestTag("radio-add") and isEnabled(), 5_000)
            compose.onNodeWithTag("radio-add").performClick()
            compose.onNodeWithTag("radio-custom-url").performTextInput("http://example.com/stream")
            compose.onNodeWithTag("radio-custom-name").performTextInput("Rotation station")
            compose.onNodeWithTag("radio-save-custom").performClick()
            lateinit var error: String
            scenario.onActivity { activity ->
                val featurePackage = RADIO_ACTIVITY.substringBeforeLast('.')
                val resource = activity.resources.getIdentifier("radio_invalid_url", "string", featurePackage)
                error = activity.getString(resource)
            }
            compose.waitUntilExactlyOneExists(hasText(error), 5_000)

            rotate(scenario, ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, Configuration.ORIENTATION_LANDSCAPE)

            compose.onNodeWithText("http://example.com/stream").assertExists()
            compose.onNodeWithText("Rotation station").assertExists()
            compose.onNodeWithText(error).assertExists()
            compose.onNodeWithTag("radio-custom-name").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText(error).performScrollTo().assertIsDisplayed()
            compose.onNodeWithTag("radio-save-custom").assertIsDisplayed()
        }
    }

    private fun rotate(scenario: ActivityScenario<Activity>, request: Int, expected: Int) {
        scenario.onActivity { it.requestedOrientation = request }
        compose.waitUntil(10_000) {
            var actual = Configuration.ORIENTATION_UNDEFINED
            scenario.onActivity { actual = it.resources.configuration.orientation }
            actual == expected
        }
    }
}

package app.stikling

import android.content.Intent
import android.net.Uri
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import app.stikling.reminders.ReminderNotification
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MoreHelpTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private val heading = SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)
    private val launches get() = shadowOf(app.activity.application)

    private fun tap(label: String) {
        app.onNodeWithText(label).performScrollTo().assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp).performClick()
    }

    @Test
    fun privacyIsAvailableBeforeSignIn() {
        app.onNodeWithText("More").performClick()
        tap("Privacy")
        assertEquals("https://stikling.app/privacy", launches.nextStartedActivity.dataString)
    }

    @Test
    fun deleteAccountOnlyOpensTheInstructionsInABrowser() {
        app.onNodeWithText("More").performClick()
        app.onNodeWithText("The Android app won’t delete anything.", substring = true).assertExists()
        tap("Delete account")
        val intent = launches.nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertTrue(intent.hasCategory(Intent.CATEGORY_BROWSABLE))
        assertEquals("https://stikling.app/deletion", intent.dataString)
        assertNull(intent.extras)
        assertNull(launches.nextStartedActivity)
    }

    @Test
    fun theAddressIsShownWhenNoBrowserCanOpenIt() {
        RuntimeEnvironment.setFontScale(2f)
        app.activityRule.scenario.recreate()
        app.onNodeWithText("More").performClick()
        launches.checkActivities(true)
        tap("Delete account")
        app.onNodeWithText("https://stikling.app/deletion", substring = true).assertIsDisplayed()
    }

    @Test
    fun theDraftKeepsSpecialCharactersAndLineBreaksAndHasNoAttachments() {
        app.onNodeWithText("More").performClick()
        tap("Report a problem")
        app.onNodeWithText("Report a problem").assert(heading)
        app.onNodeWithText("Open email draft").assertIsNotEnabled()
        val text = "Ærø + 50% &bcc= ?#🌱\nSecond line\r\nThird\rLast"
        app.onNode(hasSetTextAction()).performTextInput(text)
        assertNull(launches.nextStartedActivity)
        tap("Open email draft")
        val intent = launches.nextStartedActivity
        assertEquals(Intent.ACTION_SENDTO, intent.action)
        val version = app.activity.packageManager.getPackageInfo(app.activity.packageName, 0).versionName
        val fields = intent.dataString!!.split('&')
        assertEquals(2, fields.size)
        assertEquals("mailto:support@stikling.app?subject=Problem%20in%20Stikling%20for%20Android", fields.first())
        assertEquals("body=Ærø + 50% &bcc= ?#🌱\r\nSecond line\r\nThird\r\nLast\r\n\r\nAndroid 14 · Stikling $version (${BuildConfig.VERSION_CODE}) · en", Uri.decode(fields.last()))
        assertTrue(fields.last().contains("%2B"))
        assertNull(intent.data!!.fragment)
        assertNull(intent.extras)
        assertNull(intent.clipData)
        assertNull(launches.nextStartedActivity)
    }

    @Test
    fun theReportSurvivesRecreationAndAMissingEmailApp() {
        app.onNodeWithText("More").performClick()
        tap("Report a problem")
        app.onNode(hasSetTextAction()).performTextInput("A leaf is missing")
        app.activityRule.scenario.recreate()
        app.onNodeWithText("A leaf is missing").assertExists()
        launches.checkActivities(true)
        tap("Open email draft")
        app.onNodeWithText("No email app opened. Your text is still here. You can write to support@stikling.app yourself.")
            .performScrollTo().assertIsDisplayed()
        app.onNodeWithText("A leaf is missing").assertExists()
        tap("Back")
        app.onNodeWithText("Settings").assertExists()
    }

    @Test
    fun backReturnsToMoreAndSwitchingTabsClosesTheGuide() {
        app.onNodeWithText("More").performClick()
        tap("Report a problem")
        app.onNode(hasSetTextAction()).assertExists()
        app.runOnUiThread { app.activity.onBackPressedDispatcher.onBackPressed() }
        app.onNodeWithText("Settings").assertExists()
        tap("Move from the web app")
        app.onNodeWithText("Today").performClick()
        app.onNodeWithText("More").performClick()
        app.onNodeWithText("Settings").assertExists()
    }

    @Test
    fun theNotificationAndWidgetIntentClosesEitherPageAndOpensToday() {
        for (page in listOf("Move from the web app", "Report a problem")) {
            app.onNodeWithText("More").performClick()
            tap(page)
            app.onNodeWithText(page).assert(heading)
            app.runOnUiThread {
                val intent = shadowOf(ReminderNotification.openToday(app.activity)).savedIntent
                // ActivityScenario identifies its activity by the original launch intent.
                val launch = app.activity.intent
                try {
                    InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(app.activity, intent)
                } finally {
                    app.activity.intent = launch
                }
            }
            app.onNode(hasText("Today") and hasClickAction()).assertIsSelected()
            app.onNodeWithText("More").performClick()
            app.onNodeWithText("Settings").assertExists()
            app.onNodeWithText("Today").performClick()
        }
    }

    @Test
    fun theEnglishGuideShowsEveryStep() {
        app.onNodeWithText("More").performClick()
        tap("Move from the web app")
        checkGuide("Move from the web app", "If you sync with an account", "If your collection is only in the browser",
            "Check your collection", "Keep the web app", "Sync now", "Sign in", "under Collection",
            "Your data, then Backup and storage", "Without full size photos", "Restore a backup",
            "Tap Restore to go ahead", "Open Plants")
        tap("Back")
        app.onNodeWithText("Settings").assertExists()
    }

    @Test
    @Config(qualifiers = "da-rDK-w360dp-h720dp-night")
    fun theDanishGuideScrollsThroughEveryStepAtDoubleTextSize() {
        RuntimeEnvironment.setFontScale(2f)
        app.activityRule.scenario.recreate()
        assertEquals(2f, app.activity.resources.configuration.fontScale)
        app.onNodeWithText("Mere").performClick()
        tap("Flyt fra webappen")
        checkGuide("Flyt fra webappen", "Hvis du synkroniserer med en konto", "Hvis din samling kun ligger i browseren",
            "Tjek din samling", "Behold webappen", "Synkronisér nu", "Log ind", "under Samling",
            "Dine data og derefter Sikkerhedskopi og lager", "Uden billeder i fuld størrelse", "Gendan en sikkerhedskopi",
            "Tryk på Gendan hvis du vil fortsætte", "Åbn Planter")
        tap("Tilbage")
        tap("Meld en fejl")
        app.onNode(hasSetTextAction()).performScrollTo().performTextInput("En plante mangler")
        launches.checkActivities(true)
        tap("Åbn mailkladde")
        app.onNodeWithText("Mailappen åbnede ikke.", substring = true).assertIsDisplayed()
    }

    private fun checkGuide(title: String, account: String, local: String, check: String, vararg steps: String) {
        for (label in listOf(title, account, local, check)) app.onNodeWithText(label).assert(heading)
        for (step in steps) app.onNodeWithText(step, substring = true).performScrollTo().assertIsDisplayed()
    }
}

package app.stikling

import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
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
class WriteToMeTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()
    private val launches get() = shadowOf(app.activity.application)

    private fun tap(label: String) {
        app.onNodeWithText(label).performScrollTo().assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp).performClick()
    }

    private fun shown(label: String) = app.onNodeWithText(label, substring = true).performScrollTo().assertIsDisplayed()

    private val version get() = app.activity.packageManager.getPackageInfo(app.activity.packageName, 0).versionName

    @Test
    fun theSourceAndTranslationRowsOpenTheSamePagesAsTheWeb() {
        app.onNodeWithText("More").performClick()
        tap("Source code")
        val repository = launches.nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, repository.action)
        assertTrue(repository.hasCategory(Intent.CATEGORY_BROWSABLE))
        assertEquals("https://github.com/LaugeM/stikling", repository.dataString)
        assertNull(repository.extras)
        tap("Help translate Stikling")
        assertEquals("https://github.com/LaugeM/stikling/blob/main/docs/dev/translating.md", launches.nextStartedActivity.dataString)
        assertNull(launches.nextStartedActivity)
    }

    @Test
    fun writeToMeOpensTheSameChoicesWithoutSendingAnything() {
        app.onNodeWithText("More").performClick()
        tap("Write to me")
        shown("Something is broken")
        shown("I have an idea")
        shown("Opens an email in your email app")
        shown("Stikling sends nothing by itself.")
        assertNull(launches.nextStartedActivity)
    }

    @Test
    fun theBrokenAndIdeaChoicesOpenThePrefilledGitHubForms() {
        app.onNodeWithText("More").performClick()
        tap("Write to me")
        tap("Something is broken")
        val bug = launches.nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, bug.action)
        val bugUrl = bug.dataString!!
        assertTrue(bugUrl, bugUrl.startsWith("https://github.com/LaugeM/stikling/issues/new?template=bug_report.yml&what=&device="))
        assertEquals("Android 14 · Stikling $version · en", Uri.decode(bugUrl.substringAfterLast("device=")))
        assertNull(bug.extras)
        tap("I have an idea")
        val idea = launches.nextStartedActivity
        val ideaUrl = idea.dataString!!
        assertTrue(ideaUrl, ideaUrl.startsWith("https://github.com/LaugeM/stikling/issues/new?template=feature_request.yml&what="))
        assertEquals("\n\nAndroid 14 · Stikling $version · en", Uri.decode(ideaUrl.substringAfterLast("what=")))
        assertNull(launches.nextStartedActivity)
    }

    @Test
    fun theEmailChoiceOpensADraftWithOnlyTheVersionsInIt() {
        app.onNodeWithText("More").performClick()
        tap("Write to me")
        // The email choice says the same as the row that opened the sheet, so it is told by its line
        app.onNode(hasClickAction() and hasAnyDescendant(hasText("Opens an email in your email app")))
            .performScrollTo().performClick()
        val intent = launches.nextStartedActivity
        assertEquals(Intent.ACTION_SENDTO, intent.action)
        val fields = intent.dataString!!.split('&')
        assertEquals(2, fields.size)
        assertEquals("mailto:support@stikling.app?subject=Stikling", fields.first())
        assertEquals("\r\n\r\nAndroid 14 · Stikling $version · en", Uri.decode(fields.last().removePrefix("body=")))
        assertNull(intent.extras)
        assertNull(intent.clipData)
        assertNull(launches.nextStartedActivity)
    }

    @Test
    fun withNoBrowserOrEmailAppEachChoiceShowsAShortMessage() {
        launches.checkActivities(true)
        app.onNodeWithText("More").performClick()
        tap("Source code")
        shown("No browser opened. You can visit https://github.com/LaugeM/stikling yourself.")
        tap("Write to me")
        tap("Something is broken")
        shown("No browser opened. You can visit https://github.com/LaugeM/stikling/issues/new yourself.")
        app.onNode(hasClickAction() and hasAnyDescendant(hasText("Opens an email in your email app")))
            .performScrollTo().performClick()
        shown("No email app opened. You can write to support@stikling.app yourself.")
    }

    @Test
    @Config(qualifiers = "da-rDK-w360dp-h720dp-night")
    fun theDanishSheetScrollsAtDoubleTextSize() {
        RuntimeEnvironment.setFontScale(2f)
        app.activityRule.scenario.recreate()
        app.onNodeWithText("Mere").performClick()
        tap("Skriv til mig")
        tap("Noget virker ikke")
        tap("Jeg har en idé")
        shown("Åbner en mail i din mailapp")
        shown("Stikling sender ikke noget af sig selv.")
        shown("Til GitHub skal du have en konto, men ikke til mailen.")
    }
}

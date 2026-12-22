package app.stikling

import android.content.Intent
import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import app.stikling.account.SignIn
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
class MoreWebLinkTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private val launches get() = shadowOf(app.activity.application)

    private fun showMore(signedIn: Boolean) {
        val application = app.activity.application as StiklingApplication
        app.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    MorePage(
                        account = application.account,
                        signIn = SignIn(busy = false, failed = false, start = {}),
                        sync = SyncStatus(signedIn = signedIn),
                        refresh = {},
                        onOpenRooms = {},
                        onOpenSettings = {},
                        onHelp = {},
                    )
                }
            }
        }
    }

    @Test
    fun webAppRowIsHiddenWhenSignedOut() {
        app.onNodeWithText("More").performClick()
        app.onNodeWithText("Open stikling.app").assertDoesNotExist()
        app.onNodeWithText("Delete account").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun webAppRowOpensStiklingAppInBrowserWhenSignedIn() {
        showMore(signedIn = true)
        app.onNodeWithText("Opens the web app in your browser for tools this app doesn't have yet.")
            .performScrollTo().assertIsDisplayed()
        app.onNodeWithText("Open stikling.app")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
            .performClick()

        val intent = launches.nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertTrue(intent.hasCategory(Intent.CATEGORY_BROWSABLE))
        assertEquals("https://stikling.app", intent.dataString)
        assertNull(intent.extras)
        assertNull(launches.nextStartedActivity)
    }

    @Test
    fun webAppRowShowsTheAddressWhenNoBrowserCanOpenIt() {
        showMore(signedIn = true)
        launches.checkActivities(true)
        app.onNodeWithText("Open stikling.app").performScrollTo().performClick()
        app.onNodeWithText("No browser opened. You can visit https://stikling.app yourself.")
            .performScrollTo().assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "da-rDK-w360dp-h720dp-night")
    fun danishWebAppRowAtDoubleTextSizeShowsHintAndFallbackAddress() {
        RuntimeEnvironment.setFontScale(2f)
        app.activityRule.scenario.recreate()
        showMore(signedIn = true)
        app.onNodeWithText("Åbner webappen i din browser med værktøjer denne app ikke har endnu.")
            .performScrollTo().assertIsDisplayed()
        launches.checkActivities(true)
        app.onNodeWithText("Åbn stikling.app").performScrollTo().performClick()
        app.onNodeWithText("Browseren åbnede ikke. Du kan selv gå til https://stikling.app.")
            .performScrollTo().assertIsDisplayed()
    }
}

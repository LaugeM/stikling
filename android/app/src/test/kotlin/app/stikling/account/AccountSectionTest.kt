package app.stikling.account

import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.stikling.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w393dp-h852dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AccountSectionTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private var signOuts = 0

    private fun show(state: AccountState, busy: Boolean = false, error: Boolean = false) {
        app.activityRule.scenario.onActivity {
            it.setContent { AccountSection(state, busy, error, onSignIn = {}, onSignOut = { signOuts++ }) }
        }
    }

    @Test
    fun moreOffersSignInWhenNobodyIsSignedIn() {
        app.onNodeWithText("More").performClick()

        app.waitUntil(5_000) { app.onAllNodesWithText("Sign in").fetchSemanticsNodes().isNotEmpty() }
        app.onNodeWithText("Settings").assertExists()
    }

    @Test
    fun aSignInUnderWayDisablesTheButtonAndAFailureIsSaid() {
        show(AccountState.SignedOut, busy = true, error = true)

        app.onNodeWithText("Sign in").assertIsNotEnabled()
        app.onNodeWithText("Sign-in didn't finish. Try again.").assertExists()
    }

    @Test
    fun signingOutAsksFirst() {
        show(AccountState.SignedIn("Sam", "sam@example.com"))
        app.onNodeWithText("Signed in as Sam").assertExists()

        app.onNodeWithText("Sign out").performClick()
        app.onNodeWithText("Your plants stay on this device.").assertExists()
        app.onNodeWithText("Cancel").performClick()
        app.onNodeWithText("Your plants stay on this device.").assertDoesNotExist()
        assertEquals(0, signOuts)

        app.onNodeWithText("Sign out").performClick()
        app.onAllNodesWithText("Sign out").onLast().performClick()
        assertEquals(1, signOuts)
    }

    @Test
    fun theAddressOrNothingStandsInForAMissingName() {
        show(AccountState.SignedIn(null, "sam@example.com"))
        app.onNodeWithText("Signed in as sam@example.com").assertExists()

        show(AccountState.SignedIn(null, null))
        app.onNodeWithText("Signed in").assertExists()
    }
}

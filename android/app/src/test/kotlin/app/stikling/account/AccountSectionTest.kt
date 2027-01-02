package app.stikling.account

import app.stikling.core.sync.PhotoUsage

import android.content.Intent
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApp
import app.stikling.StiklingTheme
import app.stikling.SyncSection
import app.stikling.SyncStatus
import app.stikling.today.TodayUi
import java.time.Instant
import java.time.temporal.ChronoUnit
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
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
    fun photoSpaceIsShownAtFourFifthsOnlyForTheSignedInAccount() {
        val state = androidx.compose.runtime.mutableStateOf<AccountState>(AccountState.SignedIn("Sam", null))
        val usage = mutableStateOf(PhotoUsage(799, 1000))
        app.activityRule.scenario.onActivity {
            it.setContent { AccountSection(state.value, false, false, {}, {}, usage = usage.value) }
        }
        app.onNodeWithText("Photos take", substring = true).assertDoesNotExist()
        usage.value = PhotoUsage(800, 1000)
        app.onNodeWithText("Photos take 800 B of the 1000 B they have on the server.").assertExists()
        state.value = AccountState.SignedOut()
        app.onNodeWithText("Photos take", substring = true).assertDoesNotExist()
    }

    @Test
    fun passkeysLeadToTheAccountPageOnTheWebAndOnlyWhenSignedIn() {
        show(AccountState.SignedOut())
        app.onNodeWithText("Passkeys").assertDoesNotExist()

        show(AccountState.SignedIn("Sam", null))
        app.onNodeWithText("Open account page in browser").performClick()

        val opened = shadowOf(app.activity).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, opened.action)
        assertEquals("https://stikling.app/account", opened.dataString)
    }

    @Test
    fun withoutABrowserTheAddressOfTheAccountPageIsShown() {
        shadowOf(app.activity.application).checkActivities(true)
        show(AccountState.SignedIn("Sam", null))

        app.onNodeWithText("Open account page in browser").performClick()

        app.onNodeWithText("No browser opened. You can visit https://stikling.app/account yourself.").assertExists()
    }

    @Test
    fun moreOffersSignInWhenNobodyIsSignedIn() {
        app.onNodeWithText("More").performClick()

        app.waitUntil(5_000) { app.onAllNodesWithText("Sign in").fetchSemanticsNodes().isNotEmpty() }
        app.onNodeWithText("Settings").assertExists()
    }

    @Test
    fun aSignInUnderWayDisablesTheButtonAndAFailureIsSaid() {
        show(AccountState.SignedOut(), busy = true, error = true)

        app.onNodeWithText("Sign in").assertIsNotEnabled()
        app.onNodeWithText("Sign-in didn't finish. Try again.").assertExists()
    }

    @Test
    fun collectionScreensShowTheSameMessageWhenThereAreNoMemberships() {
        val account = AccountSession(FakeTokenStore(), FakeAuthServer())
        val sync = mutableStateOf(SyncStatus(signedIn = true, localLoaded = true, lastSuccess = 1L))
        app.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    StiklingApp(
                        account, TodayUi.Loading, sync.value, refresh = {}, collection = CollectionView(),
                        plants = { _, _ -> error("Opened a collection before one was available") },
                        onStartRound = {}, systemColours = false, systemColoursAvailable = false,
                        onSystemColoursChanged = {},
                    )
                }
            }
        }
        val message = app.activity.getString(R.string.sync_no_collection)
        app.onNodeWithText(message).assertExists()
        for (tab in listOf("Plants", "Propagate")) {
            app.onNodeWithText(tab).performClick()
            app.onNodeWithText(message).assertExists()
            sync.value = sync.value.copy(running = true)
            app.onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)).assertExists()
            app.onNodeWithText(message).assertDoesNotExist()
            sync.value = sync.value.copy(running = false)
            app.onNodeWithText(message).assertExists()
        }
        app.onNodeWithText("More").performClick()
        app.onNodeWithText("Rooms").performScrollTo().performClick()
        app.onNodeWithText(message).assertExists()
    }

    @Test
    fun retryFromThePhoneShowsThePendingCount() {
        var retries = 0
        app.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    val status = SyncStatus(failed = true, pending = 3, unreachable = true, lastSuccess = Instant.now().toEpochMilli())
                    SyncSection(status) { retries++ }
                }
            }
        }
        app.onNodeWithText("Synced at", substring = true).assertExists()
        app.onNodeWithText("The Stikling server can't be reached", substring = true).assertExists()
        app.onNodeWithText("Waiting to send: 3").assertExists()
        app.onNodeWithText("Try again").performClick()
        assertEquals(1, retries)
    }

    private fun showTooOld() {
        app.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme { SyncSection(SyncStatus(failed = true, tooOld = true, unreachable = true)) {} }
            }
        }
    }

    @Test
    fun moreSaysWhenTheVersionIsTooOldToSync() {
        showTooOld()
        app.onNodeWithText(
            "This version of Stikling is too old to sync. Update the app. Everything you have saved is still " +
                "on this phone, and your changes are sent after the update.",
        ).assertExists()
        app.onNodeWithText("can't be reached", substring = true).assertDoesNotExist()
    }

    @Test
    @Config(sdk = [34], qualifiers = "da-rDK-w412dp-h907dp")
    fun moreSaysInDanishWhenTheVersionIsTooOldToSync() {
        showTooOld()
        app.onNodeWithText("Denne version af Stikling er for gammel til at synkronisere.", substring = true).assertExists()
    }

    @Test
    fun whatTheServerWontTakeIsShown() {
        app.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme { SyncSection(SyncStatus(failed = true, pending = 1, refusedMedia = 1)) {} }
            }
        }
        app.onNodeWithText("1 photo or file can't be sent", substring = true).assertExists()
    }

    @Test
    @Config(sdk = [34], qualifiers = "da-rDK-w900dp-h640dp-night")
    fun aRunningSyncOnAWideDarkScreenCannotBeStartedAgain() {
        app.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    val earlier = Instant.now().minus(2, ChronoUnit.DAYS).toEpochMilli()
                    SyncSection(SyncStatus(running = true, lastSuccess = earlier, pending = 0)) {}
                }
            }
        }
        app.onNodeWithText("Synkroniseret den", substring = true).assertExists()
        app.onNodeWithText("Synkroniserer…").assertIsNotEnabled()
    }

    @Test
    fun signingOutAsksFirst() {
        show(AccountState.SignedIn("Sam", "sam@example.com"))
        app.onNodeWithText("Signed in as Sam").assertExists()

        app.onNodeWithText("Sign out").performClick()
        app.onNodeWithText(app.activity.getString(R.string.sign_out_text)).assertExists()
        app.onNodeWithText("Cancel").performClick()
        app.onNodeWithText(app.activity.getString(R.string.sign_out_text)).assertDoesNotExist()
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

    @Test
    @Config(sdk = [34], qualifiers = "da-rDK-w412dp-h907dp")
    fun anEndedSignInSaysThePlantsAreStillHereAndOffersToSignIn() {
        var started = 0
        app.activityRule.scenario.onActivity {
            it.setContent { AccountSection(AccountState.SignedOut(ended = true), false, false, { started++ }, {}) }
        }
        app.onNodeWithText("Du er blevet logget ud").assertExists()
        app.onNodeWithText("Dine planter ligger stadig på telefonen. Log ind igen for at se dem og sende det, der venter.").assertExists()
        app.onNodeWithText("Log ind").performClick()
        assertEquals(1, started)
    }

    @Test
    fun signingOutByHandShowsTheOrdinaryText() {
        show(AccountState.SignedOut())
        app.onNodeWithText("You've been signed out").assertDoesNotExist()
        app.onNodeWithText("If you have already added something", substring = true).assertExists()
    }

    @Test
    fun todayShowsTheEndedSignInInsteadOfTheFirstRunCard() {
        val account = AccountSession(FakeTokenStore().apply { ended = true }, FakeAuthServer())
        kotlinx.coroutines.runBlocking { account.load() }
        app.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    StiklingApp(
                        account, TodayUi.FirstRun("Tuesday 22 December"), SyncStatus(localLoaded = true), refresh = {},
                        collection = CollectionView(), plants = { _, _ -> }, onStartRound = {}, systemColours = false,
                        systemColoursAvailable = false, onSystemColoursChanged = {},
                    )
                }
            }
        }
        app.onNodeWithText("You've been signed out").assertExists()
        app.onNodeWithText(app.activity.getString(R.string.today_title)).assertDoesNotExist()
        app.onNodeWithText("Sign in").assertExists()
    }
}

/** The four fifths threshold on the server totals, with no Android around it. */
class AccountSectionRulesTest {
    @Test
    fun nearFullUses64BitServerTotalsWithoutRoundingUp() {
        val max = Long.MAX_VALUE
        val first = max - max / 5
        org.junit.Assert.assertFalse(PhotoUsage(first - 1, max).showOnAccount())
        org.junit.Assert.assertTrue(PhotoUsage(first, max).showOnAccount())
        org.junit.Assert.assertFalse(PhotoUsage(0, 0).showOnAccount())
    }
}

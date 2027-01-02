package app.stikling.account

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import app.stikling.ActiveRecords
import app.stikling.Gone
import app.stikling.MainActivity
import app.stikling.OnPhone
import app.stikling.R
import app.stikling.SettingsPage
import app.stikling.StiklingTheme
import app.stikling.SyncStatus
import app.stikling.Waiting
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RemoveFromPhoneTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val tokens = FakeTokenStore(StoredAccount("first", Long.MAX_VALUE, "refresh", "Sam", null))
    private val auth = FakeAuthServer()
    private val session = AccountSession(tokens, auth, elapsedMs = { 0 })
    private val signIn = SignIn(busy = false, failed = false, start = {})
    private var people = listOf(OnPhone("sam", "Sam", Waiting()))
    private val asked = CopyOnWriteArrayList<String>()
    private val accepted = CopyOnWriteArrayList<Waiting>()
    private var answer: suspend (String) -> Waiting = { person ->
        people = people.filter { it.personId != person }
        Waiting()
    }
    private val removal = RemoveFromPhone(scope, session, { people }) { person, shown ->
        asked += "$person ${session.state.value::class.simpleName}"
        accepted += shown
        answer(person)
    }
    private val sync = mutableStateOf(SyncStatus())

    @After fun stop() = scope.cancel()

    private fun text(id: Int, vararg values: Any) = app.activity.getString(id, *values)

    private fun signedIn(person: String?) = SyncStatus(
        signedIn = true, active = person?.let { ActiveRecords(Login(it), it, "home") },
    )

    private fun content(activity: ComponentActivity) = activity.setContent {
        StiklingTheme { Surface { SettingsPage { Account(session, signIn, sync.value, removal) } } }
    }

    private fun show(status: SyncStatus = SyncStatus()) {
        runBlocking { session.load() }
        sync.value = status
        app.activityRule.scenario.onActivity(::content)
        app.waitUntil(5_000) { removal.state.value.people == people }
    }

    /** What the app's own sync does when the sign-in ends. */
    private fun awaitSignedOut() {
        app.waitUntil(5_000) {
            app.waitForIdle()
            session.state.value is AccountState.SignedOut
        }
        sync.value = SyncStatus()
    }

    private fun awaitText(id: Int) =
        app.waitUntil(5_000) { app.onAllNodesWithText(text(id)).fetchSemanticsNodes().isNotEmpty() }

    @Test
    fun signingOutKeepsEverythingUnlessTheBoxIsTicked() {
        show(signedIn("sam"))
        app.onNodeWithText(text(R.string.on_phone_title)).assertDoesNotExist()
        app.onNodeWithText("Sign out").performClick()
        app.onNode(isToggleable()).assertIsOff().assertHeightIsAtLeast(48.dp)
        app.onNodeWithText(text(R.string.sign_out_text)).assertExists()
        app.onNodeWithText(text(R.string.remove_and_sign_out)).assertDoesNotExist()
        app.onAllNodesWithText("Sign out").onLast().performClick()
        awaitSignedOut()

        // Now they are hidden, and can still be removed.
        awaitText(R.string.on_phone_title)
        assertTrue(asked.isEmpty())
        app.onNodeWithText(text(R.string.on_phone_text_name, "Sam")).assertExists()
        app.onNodeWithText(text(R.string.remove_from_phone)).assertHeightIsAtLeast(48.dp).assertHasClickAction()
    }

    @Test
    fun aTickedBoxSignsOutBeforeAnythingIsRemovedWithoutWaitingForTheNetwork() {
        auth.onRevoke = { CompletableDeferred<Unit>().await() }
        show(signedIn("sam"))
        app.onNodeWithText("Sign out").performClick()
        app.onNodeWithText(text(R.string.sign_out_remove)).performClick()
        app.onNode(isToggleable()).assertIsOn()
        app.onNodeWithText(text(R.string.sign_out_remove_text)).assertExists()
        app.onNodeWithText(text(R.string.sign_out_text)).assertDoesNotExist()
        app.onNodeWithText(text(R.string.remove_and_sign_out)).performClick()

        awaitText(R.string.remove_done)
        assertEquals(listOf("sam SignedOut"), asked)
        app.onNodeWithText(text(R.string.remove_from_phone)).assertDoesNotExist()
    }

    @Test
    fun aCollectionThatIsGoneIsCalledAfterWhoseItIs() {
        val gone = Waiting(gone = listOf(
            Gone("My plants", isOwner = true), Gone("My plants", ownerName = "Anna"), Gone("My plants"),
        ))
        app.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    SettingsPage {
                        Reasons(gone)
                        Reasons(gone, yours = false, personName = "Sam")
                    }
                }
            }
        }
        fun says(name: String, times: Int) =
            app.onAllNodesWithText("The account can't open $name any more.").assertCountEquals(times)
        says("Your plants", 1)
        says("Sam's plants", 1)
        says("Anna's plants", 2)
        says("My plants", 2)
    }

    private val everyReason = Waiting(
        changes = 2, unreadable = 1, media = 1, turnedAway = 1,
        gone = listOf(Gone("Work", plants = 1, propagations = 2, photos = 3), Gone(null)),
    )

    @Test
    fun whatIsOnlyHereCanBeRemovedAnywayAfterASecondLook() {
        tokens.saved = null
        people = listOf(OnPhone("sam", "Sam", everyReason))
        show()
        app.onNodeWithText(text(R.string.remove_from_phone)).assertDoesNotExist()
        app.onNodeWithText(text(R.string.remove_anyway)).assertHeightIsAtLeast(48.dp).performClick()
        app.onNode(isHeading() and hasText(text(R.string.remove_anyway_title))).assertExists()
        app.onNodeWithText(text(R.string.remove_anyway_only_copy)).assertExists()
        app.onNodeWithText(text(R.string.remove_anyway_text)).assertExists()
        // The reasons are both on the page and in the question.
        app.onAllNodesWithText("2 changes never reached the server.").assertCountEquals(2)
        app.onNodeWithText(text(R.string.remove_text)).assertDoesNotExist()
        app.onNodeWithText("Cancel").performClick()
        assertTrue(asked.isEmpty())

        app.onNodeWithText(text(R.string.remove_anyway)).performClick()
        app.activityRule.scenario.recreate()
        app.activityRule.scenario.onActivity(::content)
        app.onNodeWithText(text(R.string.remove_anyway_confirm)).performClick()
        awaitText(R.string.remove_done)
        assertEquals(listOf(everyReason), accepted)
    }

    @Test
    fun moreThanWasShownRemovesNothingAndIsShown() {
        tokens.saved = null
        val shown = Waiting(changes = 1)
        val more = Waiting(changes = 2)
        people = listOf(OnPhone("sam", "Sam", shown))
        answer = { more }
        show()
        app.onNodeWithText(text(R.string.remove_anyway)).performClick()
        app.onAllNodesWithText("1 change never reached the server.").assertCountEquals(2)
        // More comes up while the question is open. The question stays about what it showed.
        people = listOf(OnPhone("sam", "Sam", more))
        removal.refresh()
        app.waitUntil(5_000) { app.onAllNodesWithText("2 changes never reached the server.").fetchSemanticsNodes().size == 1 }
        app.onNodeWithText("1 change never reached the server.").assertExists()
        app.onNodeWithText(text(R.string.remove_anyway_confirm)).performClick()
        awaitText(R.string.remove_stopped)
        assertEquals(listOf(shown), accepted)
        app.onNodeWithText(text(R.string.remove_done)).assertDoesNotExist()
        app.onNodeWithText("2 changes never reached the server.").assertExists()
        app.onNodeWithText(text(R.string.remove_anyway)).assertExists()
    }

    @Test
    fun aQuestionAboutRemovingWhatTheServerHasNeverTurnsIntoOneAboutLosingSomething() {
        tokens.saved = null
        show()
        app.onNodeWithText(text(R.string.remove_from_phone)).performClick()
        app.onNodeWithText(text(R.string.remove_text)).assertExists()
        people = listOf(OnPhone("sam", "Sam", Waiting(changes = 1)))
        removal.refresh()
        app.waitUntil(5_000) { app.onAllNodesWithText("Cancel").fetchSemanticsNodes().isEmpty() }
        app.onNodeWithText(text(R.string.remove_anyway)).assertExists()
        assertTrue(asked.isEmpty())
    }

    @Test
    fun signingInAgainIsOnlyAdvisedWhenItCanSendSomething() {
        tokens.saved = null
        people = listOf(OnPhone("sam", "Sam", Waiting(changes = 1, gone = listOf(Gone("Work")))))
        show()
        app.onNodeWithText(text(R.string.on_phone_send)).assertDoesNotExist()
        app.onNodeWithText(text(R.string.on_phone_only_here)).assertExists()
        people = listOf(OnPhone("sam", "Sam", Waiting(changes = 1, canSend = true)))
        removal.refresh()
        awaitText(R.string.on_phone_send)
    }

    @Test
    fun signingOutAndRemovingWaitsForSomeoneElsesRemoval() {
        people = listOf(OnPhone("alex", null, Waiting()), OnPhone("sam", "Sam", Waiting()))
        val goOn = CompletableDeferred<Unit>()
        val done = answer
        answer = {
            if (it == "alex") goOn.await()
            done(it)
        }
        show(signedIn("sam"))
        removal.remove("alex")
        app.waitUntil(5_000) { asked.size == 1 }
        app.onNodeWithText("Sign out").performClick()
        app.onNode(isToggleable()).performClick()
        app.onNodeWithText(text(R.string.remove_and_sign_out)).performClick()
        app.waitUntil(5_000) { asked.size == 2 }
        goOn.complete(Unit)
        app.waitUntil(5_000) { !removal.state.value.busy }
        assertEquals(listOf("alex SignedIn", "sam SignedOut"), asked)
        assertTrue(removal.state.value.people.isEmpty())
        assertTrue(removal.state.value.removed)
    }

    @Test
    fun whatStandsInTheWayIsSaidInsteadOfOfferingTheBox() {
        people = listOf(OnPhone("sam", "Sam", everyReason.copy(canSend = true)))
        show(signedIn("sam"))
        app.onNodeWithText("Sign out").performClick()
        app.onNode(isToggleable()).assertDoesNotExist()
        app.onNodeWithText(text(R.string.sign_out_waiting)).assertExists()
        for (reason in listOf(
            "2 changes haven't reached the server yet.", "1 photo or file hasn't reached the server yet.",
            "1 change can't be read, so it can't be sent.", "1 change, photo or file wasn't accepted by the server.",
            "The account can't open Work any more. This phone has 1 plant, 2 propagations, 3 photos from it.", "The account may not be able to open one of the collections any more.",
        )) app.onNodeWithText(reason).assertExists()
        app.onAllNodesWithText("Sign out").onLast().performClick()
        awaitSignedOut()

        awaitText(R.string.on_phone_waiting)
        app.onNodeWithText(text(R.string.on_phone_send)).assertExists()
        // Signing in is the way, so nothing offers to lose it.
        app.onNodeWithText(text(R.string.remove_anyway)).assertDoesNotExist()
        app.onNodeWithText(text(R.string.remove_from_phone)).assertDoesNotExist()
        assertTrue(asked.isEmpty())
    }

    @Test
    fun aChangeThatCameUpWhileTheDialogWasOpenTakesTheBoxAway() {
        show(signedIn("sam"))
        app.onNodeWithText("Sign out").performClick()
        app.onNode(isToggleable()).performClick()
        people = listOf(OnPhone("sam", "Sam", Waiting(changes = 1, canSend = true)))
        sync.value = sync.value.copy(pending = 1)
        app.waitUntil(5_000) { app.onAllNodesWithText(text(R.string.remove_and_sign_out)).fetchSemanticsNodes().isEmpty() }
        app.onNodeWithText("1 change hasn't reached the server yet.").assertExists()
    }

    @Test
    fun hiddenCollectionsAreRemovedOnlyAfterAskingAndOnlyOnce() {
        tokens.saved = null
        val goOn = CompletableDeferred<Unit>()
        val done = answer
        answer = {
            goOn.await()
            done(it)
        }
        show()
        app.onNodeWithText(text(R.string.remove_from_phone)).performClick()
        app.onNodeWithText(text(R.string.remove_text)).assertExists()
        app.onNodeWithText("Cancel").performClick()
        assertTrue(asked.isEmpty())

        app.onNodeWithText(text(R.string.remove_from_phone)).performClick()
        app.onNodeWithText("Remove").performClick()
        awaitText(R.string.remove_running)
        app.onNodeWithText(text(R.string.remove_from_phone)).assertIsNotEnabled()
        // A second tap that got through before the button went grey.
        removal.remove("sam")
        goOn.complete(Unit)
        awaitText(R.string.remove_done)
        assertEquals(1, asked.size)
        app.onNode(isHeading() and hasText(text(R.string.on_phone_title))).assertExists()
    }

    @Test
    fun aRemovalGoesOnWhileThePhoneIsTurnedAndTheQuestionStays() {
        tokens.saved = null
        val goOn = CompletableDeferred<Unit>()
        val done = answer
        answer = {
            goOn.await()
            done(it)
        }
        show()
        app.onNodeWithText(text(R.string.remove_from_phone)).performClick()
        app.activityRule.scenario.recreate()
        app.activityRule.scenario.onActivity(::content)
        app.onNodeWithText("Remove").performClick()
        awaitText(R.string.remove_running)
        app.activityRule.scenario.recreate()
        app.activityRule.scenario.onActivity(::content)
        awaitText(R.string.remove_running)
        goOn.complete(Unit)
        awaitText(R.string.remove_done)
        assertEquals(1, asked.size)
    }

    @Test
    fun aRemovalThatFailedSaysSoAndCanBeTriedAgain() {
        tokens.saved = null
        val works = answer
        answer = { throw IOException() }
        show()
        app.onNodeWithText(text(R.string.remove_from_phone)).performClick()
        app.onNodeWithText("Remove").performClick()
        awaitText(R.string.remove_failed)
        answer = works
        app.onNodeWithText(text(R.string.remove_from_phone)).performClick()
        app.onNodeWithText("Remove").performClick()
        awaitText(R.string.remove_done)
        app.onNodeWithText(text(R.string.remove_failed)).assertDoesNotExist()
    }

    @Test
    fun someoneElsesCollectionsCanBeRemovedWhileSignedInButNotBeforeItIsKnownWhoThatIs() {
        people = listOf(OnPhone("alex", null, Waiting()), OnPhone("sam", "Sam", Waiting()))
        show(signedIn(null))
        app.onNodeWithText(text(R.string.on_phone_title)).assertDoesNotExist()
        sync.value = signedIn("sam")
        app.onNodeWithText(text(R.string.on_phone_text)).assertExists()
        app.onNodeWithText(text(R.string.on_phone_text_name, "Sam")).assertDoesNotExist()
        app.onNodeWithText(text(R.string.remove_from_phone)).performClick()
        app.onNodeWithText("Remove").performClick()
        awaitText(R.string.remove_done)
        assertEquals(listOf("alex SignedIn"), asked)
    }
}

/** Reading what is on the phone, with no Android around it. */
@OptIn(ExperimentalCoroutinesApi::class)
class RemoveFromPhoneReadingTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val session = AccountSession(FakeTokenStore(), FakeAuthServer(), elapsedMs = { 0 })
    private val people = listOf(OnPhone("sam", "Sam", Waiting()))

    @After fun stop() = scope.cancel()

    @Test
    fun aDatabaseThatCannotBeReadOffersNothing() = runBlocking {
        val broken = AtomicBoolean(true)
        val firstFailed = CompletableDeferred<Unit>()
        val failing = RemoveFromPhone(scope, session, {
            if (broken.get()) {
                firstFailed.complete(Unit)
                throw IOException()
            } else people
        }) { _, _ -> Waiting() }
        failing.refresh()
        withTimeout(5_000) { firstFailed.await() }
        assertTrue(failing.state.value.people.isEmpty())
        broken.set(false)
        failing.refresh()
        withTimeout(5_000) { failing.state.first { it.people == people } }
        assertFalse(failing.state.value.failed)
    }

    @Test
    fun aSlowOldAnswerDoesNotReplaceANewerOne() = runTest {
        val worker = StandardTestDispatcher(testScheduler)
        val started = CompletableDeferred<Unit>()
        val slow = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val phoneScope = CoroutineScope(SupervisorJob() + worker)
        val phone = RemoveFromPhone(phoneScope, session, {
            if (calls.incrementAndGet() == 1) {
                started.complete(Unit)
                slow.await()
                people
            } else emptyList()
        }) { _, _ -> Waiting() }

        try {
            phone.refresh()
            runCurrent()
            // The first read is in the list now, and holds the lock while it waits
            assertTrue(started.isCompleted)
            // The second read has to wait for it, so it can't answer first
            phone.refresh()
            runCurrent()
            assertEquals(1, calls.get())
            slow.complete(Unit)
            advanceUntilIdle()
            assertEquals(2, calls.get())
            assertTrue(phone.state.value.people.isEmpty())
        } finally {
            phoneScope.cancel()
        }
    }
}

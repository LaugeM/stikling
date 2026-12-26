package app.stikling.away

import app.stikling.Restart
import app.stikling.scrollFar
import app.stikling.assertKept
import app.stikling.awaitNode
import app.stikling.settle
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.account.Login
import app.stikling.core.care.AwayKind
import app.stikling.core.edits.EditChoice
import app.stikling.core.edits.EditQuestion
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.plantform.LocalUnsavedForms
import app.stikling.plantform.UnsavedForms
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStoreOwner
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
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

/** Holds each write until [gate] is completed, and then fails it. */
private class SlowSaveStore(private val inner: RecordStore, private val gate: CompletableDeferred<Unit>) :
    RecordStore by inner {
    override suspend fun <T> withPullLock(block: suspend () -> T): T {
        gate.await()
        error("The database failed")
    }
}

/** Holds each write until [gate] is completed, and then lets it through. */
private class HeldSaveStore(private val inner: RecordStore, private val gate: CompletableDeferred<Unit>) :
    RecordStore by inner {
    override suspend fun <T> withPullLock(block: suspend () -> T): T {
        gate.await()
        return inner.withPullLock(block)
    }
}

/** Fails the writes for as long as [fails] says so, with nothing stored. */
private class FailingStore(private val inner: RecordStore, private val fails: () -> Boolean) : RecordStore by inner {
    override suspend fun saveLocal(records: List<RawRecord>) {
        if (fails()) error("The database failed")
        inner.saveLocal(records)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AwayScreenTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private val application get() = app.activity.application as StiklingApplication
    private val space = MainSpaces.collection
    private val view = CollectionView(space)
    private val fixedNow = Instant.parse("2025-06-15T12:00:00Z")

    @After
    fun closeStore() = runBlocking { application.records.close() }

    private fun id(n: Int) = "abcdef00-1234-4567-89ab-${n.toString().padStart(12, '0')}"

    private fun stretch(n: Int, json: String) =
        RawRecord.read(space, "awayStretches", """{"id":"${id(n)}",$json}""")

    private fun model(): AwayViewModel =
        pinned(ViewModelProvider(app.activity, AwayViewModel.Factory)[AwayViewModel::class.java])

    private fun pinned(model: AwayViewModel): AwayViewModel {
        model.clock = object : Clock {
            override fun now() = fixedNow
        }
        model.zone = { TimeZone.UTC }
        return model
    }

    private lateinit var shownAs: MutableState<ActiveRecords>

    private fun show(
        model: AwayViewModel,
        vararg records: RawRecord,
        active: ActiveRecords = ActiveRecords(),
        onBack: () -> Unit = {},
        openEditId: String? = null,
        openedFromToday: Boolean = false,
        navId: Int = 0,
        guard: UnsavedForms? = null,
    ) {
        runBlocking { application.records.open().saveLocal(records.toList()) }
        application.collectionView.value = CollectionView(space, revision = System.nanoTime())
        // The sign-in is read async, and load does nothing until a collection is open
        app.waitUntil(10_000) { application.sync.state.value.active != null }
        shownAs = mutableStateOf(active)
        app.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme {
                    CompositionLocalProvider(LocalUnsavedForms provides guard) {
                        AwayScreen(application, model, view, shownAs.value, onBack, openEditId, openedFromToday, navId)
                    }
                }
            }
        }
        waitForData(model)
    }

    /** The main looper is paused under Robolectric, and only a semantics query idles it. */
    private fun pump() {
        app.onAllNodes(isRoot()).fetchSemanticsNodes()
    }

    private fun waitForData(model: AwayViewModel) {
        app.waitUntil(10_000) {
            pump()
            model.data(space) != null || model.failed
        }
        app.waitForIdle()
    }

    /** Waits for the page to have dealt with the opening and read its data, as nothing can be saved before. */
    private fun arrived(model: AwayViewModel, navId: Int) {
        app.waitUntil(10_000) {
            pump()
            model.handledNavId == navId
        }
        waitForData(model)
    }

    private fun away(n: Int, until: String, from: String = "2025-06-10") =
        stretch(n, """"from":"$from","until":"$until","kind":"Away"""")

    private fun stretches(): List<JsonObject> =
        runBlocking { application.records.open().list(space, "awayStretches") }.map { it.data }

    private fun JsonObject.text(field: String) = this[field]?.jsonPrimitive?.contentOrNull

    private fun waitFor(text: String) {
        app.waitUntil(10_000) {
            app.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForGone(text: String) {
        app.waitUntil(10_000) {
            app.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isEmpty()
        }
    }

    private fun tap(text: String, scroll: Boolean = false) {
        waitFor(text)
        val node = app.onNodeWithText(text)
        if (scroll) node.performScrollTo()
        node.performClick()
    }

    private fun turn() {
        app.activityRule.scenario.recreate()
        app.waitForIdle()
    }

    @Test
    fun theCardsShowOnNowAndComingUp() {
        val model = model()
        show(
            model,
            stretch(1, """"from":"2025-06-10","until":"2025-06-20","kind":"Away""""),
            stretch(2, """"from":"2025-07-01","until":"2025-07-08","kind":"Quiet""""),
            stretch(3, """"from":"2025-05-01","until":"2025-05-08","kind":"Away""""),
        )

        waitFor("on now")
        assertEquals(1, app.onAllNodesWithText("· on now", substring = true).fetchSemanticsNodes().size)
        assertEquals(1, app.onAllNodesWithText("· coming up", substring = true).fetchSemanticsNodes().size)
        assertEquals(2, app.onAllNodesWithText("Away").fetchSemanticsNodes().size)
        app.onNodeWithText("Quiet time").assertIsDisplayed()
    }

    @Test
    fun aNewTripHasTheDaysFollowingEachOther() {
        val model = model()
        show(model)
        model.openNew()
        waitFor("Add away or quiet time")

        // Leaving is today and Back on follows a week on
        app.onNodeWithText("15 Jun 2025", substring = true).assertIsDisplayed()
        app.onNodeWithText("22 Jun 2025", substring = true).assertIsDisplayed()

        // Leaving moved: Back on follows while nobody has picked it
        model.update { it.withFrom(LocalDate(2025, 7, 1)) }
        waitFor("8 Jul 2025")
        waitForGone("22 Jun 2025")

        // Picked themselves: Back on stays when Leaving moves
        model.update { it.copy(until = LocalDate(2025, 7, 20), untilTouched = true) }
        model.update { it.withFrom(LocalDate(2025, 7, 5)) }
        waitFor("20 Jul 2025")
        waitForGone("12 Jul 2025")
    }

    @Test
    fun quietTimeForAMonthFrom31January() {
        val model = model()
        show(model)
        model.openNew()
        waitFor("Add away or quiet time")
        model.update { it.copy(kind = AwayKind.Quiet, from = LocalDate(2025, 1, 31)) }
        model.update { it.copy(length = QuietLength.Month) }

        // A month from 31 January is 28 February, as C#'s AddMonths(1) gives it
        waitFor("28 February")
        app.onNodeWithText("A month").assertIsSelected()
    }

    @Test
    fun theErrorWhenTheEndIsNotAfterTheStart() {
        val model = model()
        show(model)
        model.openNew()
        waitFor("Add away or quiet time")
        model.update { it.copy(until = it.from) }
        pump()

        app.onNodeWithText("Save").performClick()
        waitFor("Back on has to be after you leave.")
        assertEquals(0, stretches().size)

        model.update { it.copy(kind = AwayKind.Quiet, length = QuietLength.Date) }
        pump()
        app.onNodeWithText("Save").performClick()
        waitFor("The end has to be after the start.")
        assertEquals(0, stretches().size)
    }

    @Test
    fun backAsksBeforeDroppingChanges() {
        val model = model()
        show(model)
        model.openNew()
        waitFor("Add away or quiet time")

        app.onNodeWithText("Quiet time").performClick()
        pump()
        app.onNodeWithText("Back").performClick()
        waitFor("Leave without saving?")

        // Keep editing keeps the form
        app.onNodeWithText("Keep editing").performClick()
        waitFor("Add away or quiet time")

        // Leaving drops the changes and shows the list
        app.onNodeWithText("Back").performClick()
        waitFor("Leave without saving?")
        app.onNodeWithText("Leave").performClick()
        waitFor("Nothing planned")
        assertEquals(null, model.draft)
    }

    @Test
    fun aDoubleTapSavesOnce() {
        val model = model()
        show(model)
        waitForData(model)

        // The Save button writes the stretch and closes the form
        model.openNew()
        waitFor("Add away or quiet time")
        app.onNodeWithText("Save").performClick()
        waitFor("on now")
        assertEquals(1, stretches().size)
        assertEquals(null, model.draft)

        // Two taps on the same turn: the looper cannot run in between, so the second
        // finds the first save still running and does nothing
        model.openNew()
        waitFor("Add away or quiet time")
        model.save(view)
        model.save(view)
        waitForGone("Add away or quiet time")
        pump()

        assertEquals(2, stretches().size)
        assertEquals(true, stretches().all { it.text("from") == "2025-06-15" && it.text("until") == "2025-06-22" })
        assertEquals(null, model.draft)
    }

    @Test
    fun deleteAsks() {
        val model = model()
        show(model, stretch(1, """"from":"2025-06-10","until":"2025-06-20","kind":"Away""""))
        waitFor("on now")

        app.onNodeWithText("Away").performClick()
        waitFor("Away or quiet time")
        app.onNodeWithText("Delete").performScrollTo().performClick()
        waitFor("Delete this?")
        app.onNodeWithText("Delete this? Today goes back to asking for things on these days.", substring = true)
            .assertIsDisplayed()

        // Cancel keeps the stretch
        app.onNode(hasText("Cancel") and hasAnyAncestor(isDialog())).performClick()
        waitFor("Away or quiet time")
        assertEquals(null, stretches().single().text("deletedAt"))

        // Delete asks once more and then deletes
        app.onNodeWithText("Delete").performScrollTo().performClick()
        waitFor("Delete this?")
        app.onNode(hasText("Delete") and hasAnyAncestor(isDialog())).performClick()
        waitFor("Nothing planned")
        assertEquals(1, stretches().size)
        assertEquals(true, stretches().single().text("deletedAt") != null)
    }

    @Test
    fun aViewerSeesNoAddAndNoTapOnACard() {
        val model = model()
        show(
            model,
            stretch(1, """"from":"2025-06-10","until":"2025-06-20","kind":"Away""""),
            active = ActiveRecords(login = Login("synthetic"), role = CollectionRole.Viewer),
        )

        waitFor("on now")
        app.onNodeWithText("Add").assertDoesNotExist()
        app.onNodeWithText("Away").assertHasNoClickAction()
        // The back list's length is a personal setting, so it is offered to a viewer too
        app.onNodeWithText("All").assertIsDisplayed()
    }

    @Test
    fun aTurnedPhoneKeepsTheChoices() {
        tap("More")
        tap("Away and quiet time", scroll = true)
        tap("Add")
        tap("Quiet time")
        tap("2 weeks", scroll = true)

        turn()

        waitFor("Quiet time")
        app.onNodeWithText("Quiet time").performScrollTo().assertIsSelected()
        app.onNodeWithText("2 weeks").performScrollTo().assertIsSelected()
    }

    @Test
    @Config(qualifiers = "da-rDK-w412dp-h907dp")
    fun danishListAndForm() {
        val model = model()
        show(model, stretch(1, """"from":"2025-06-10","until":"2025-06-20","kind":"Away""""))

        waitFor("Ude og pause")
        app.onNodeWithText("· i gang", substring = true).assertIsDisplayed()
        app.onNodeWithText("Ude").assertIsDisplayed()
        app.onNodeWithText("Alle").assertIsDisplayed()

        model.openNew()
        waitFor("Tilføj ude eller pause")
        app.onNodeWithText("Afrejse").assertIsDisplayed()
        // "Tilbage" is both the Back button and the Back on label
        assertEquals(2, app.onAllNodesWithText("Tilbage").fetchSemanticsNodes().size)
        app.onNodeWithText("Gem").assertIsDisplayed()
        app.onNodeWithText("Pause").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "da-rDK-w412dp-h907dp")
    fun danishQuietTimeForAMonthFrom31January() {
        val model = model()
        show(model)
        model.openNew()
        waitFor("Tilføj ude eller pause")
        model.update { it.copy(kind = AwayKind.Quiet, from = LocalDate(2025, 1, 31)) }
        model.update { it.copy(length = QuietLength.Month) }

        waitFor("februar")
        app.onNodeWithText("En måned").assertIsSelected()
    }

    @Test
    fun aReadCancelledWhileTheStoreOpensDoesNotStopTheNextOne() {
        val model = model()
        val never = CompletableDeferred<Unit>()
        var opened = 0
        model.openStore = {
            if (++opened == 1) never.await()
            application.records.open()
        }
        app.waitUntil(10_000) { application.sync.state.value.active != null }

        app.runOnUiThread { model.load(view) }
        app.waitUntil(10_000) { pump(); opened == 1 }
        app.runOnUiThread { model.load(view) }
        waitForData(model)

        assertFalse(model.failed)
        assertEquals(2, opened)
    }

    @Test
    fun backFromAFormOpenedFromTheListShowsTheList() {
        val model = model()
        var backCalls = 0
        show(model, stretch(1, """"from":"2025-06-10","until":"2025-06-20","kind":"Away""""),
            onBack = { backCalls++ })
        waitFor("on now")

        // Open the form by tapping the card, as from the list under More
        app.onNodeWithText("Away").performClick()
        waitFor("Away or quiet time")

        // Back closes the form and shows the list, without leaving the page
        app.onNodeWithText("Back").performClick()
        waitFor("Away and quiet time")
        assertEquals(0, backCalls)
        assertEquals(null, model.draft)
    }

    @Test
    fun backFromAFormOpenedFromTodayReturnsToToday() {
        val model = model()
        var backCalls = 0
        show(model, stretch(1, """"from":"2025-06-10","until":"2025-06-20","kind":"Away""""),
            onBack = { backCalls++ }, openEditId = id(1), openedFromToday = true, navId = 1)
        waitFor("Away or quiet time")

        app.onNodeWithText("Back").performClick()
        assertEquals(1, backCalls)
        assertEquals(null, model.draft)
    }

    @Test
    fun aFreshOpeningWithAnotherIdShowsThatForm() {
        val model = model()
        show(model,
            stretch(1, """"from":"2025-06-10","until":"2025-06-20","kind":"Away""""),
            stretch(2, """"from":"2025-07-01","until":"2025-07-08","kind":"Quiet""""),
        )
        waitFor("on now")

        // A form is open from the list
        model.openEdit(model.data(space)!!.stretches.first { it.id == id(1) })
        waitFor("Away or quiet time")
        assertEquals(id(1), model.draft?.id)

        // A fresh opening from Today's Change on the other stretch replaces it
        show(model,
            stretch(1, """"from":"2025-06-10","until":"2025-06-20","kind":"Away""""),
            stretch(2, """"from":"2025-07-01","until":"2025-07-08","kind":"Quiet""""),
            openEditId = id(2), openedFromToday = true, navId = 1,
        )
        waitFor("Away or quiet time")
        assertEquals(id(2), model.draft?.id)
    }

    @Test
    fun aFreshOpeningWithoutAnIdShowsTheList() {
        val model = model()
        show(model, stretch(1, """"from":"2025-06-10","until":"2025-06-20","kind":"Away""""))
        waitFor("on now")

        // A form is open from the list
        model.openEdit(model.data(space)!!.stretches.single())
        waitFor("Away or quiet time")

        // A fresh opening without an id closes it and shows the list
        show(model, stretch(1, """"from":"2025-06-10","until":"2025-06-20","kind":"Away""""),
            navId = 1)
        waitFor("Away and quiet time")
        assertEquals(null, model.draft)
    }

    @Test
    fun daysMovedByAnotherDeviceShowTheDaysMessage() {
        val model = model()
        show(model, stretch(1, """"from":"2025-06-10","until":"2025-06-20","kind":"Away""""))
        waitFor("on now")

        // Open the form for the stretch
        app.onNodeWithText("Away").performClick()
        waitFor("Away or quiet time")

        // Another device moved the day back before the first day while the form was open
        runBlocking {
            application.records.open().saveLocal(listOf(
                stretch(1, """"from":"2025-06-10","until":"2025-06-05","kind":"Away""""),
            ))
        }

        // Saving without changes shows the sentence about the days, not an exception's text
        app.onNodeWithText("Save").performClick()
        waitFor("Back on has to be after you leave.")
        app.onNodeWithText("The day back must be after the first day.").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "en-rGB-w412dp-h400dp")
    fun anErrorIsBroughtIntoViewOnAShortScreen() {
        val model = model()
        show(model)
        model.openNew()
        waitFor("Add away or quiet time")

        // Scroll to the bottom where Save is, so the top of the form is out of view
        app.onNodeWithText("Save").performScrollTo()
        pump()

        // An error appears at the top; it is brought into view
        model.update { it.copy(until = it.from) }
        pump()
        app.onNodeWithText("Save").performClick()

        waitFor("Back on has to be after you leave.")
        app.onNodeWithText("Back on has to be after you leave.").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "en-rGB-w412dp-h300dp")
    fun theSameErrorIsBroughtIntoViewAgain() {
        val model = model()
        show(model)
        model.openNew()
        waitFor("Add away or quiet time")
        model.update { it.copy(kind = AwayKind.Quiet, length = QuietLength.Date, until = it.from) }
        pump()
        app.onNodeWithText("Save").performScrollTo().performClick()
        waitFor("The end has to be after the start.")
        app.waitForIdle()

        // The same wrong days again, from the bottom of the form
        app.onNodeWithText("Save").performScrollTo()
        app.waitForIdle()
        app.onNodeWithText("The end has to be after the start.").assertIsNotDisplayed()
        app.onNodeWithText("Save").performClick()
        app.waitForIdle()
        app.onNodeWithText("The end has to be after the start.").assertIsDisplayed()
    }

    @Test
    fun changeOpensTheFormFromWhatIsStoredNow() {
        val model = model()
        show(model, away(1, "2025-06-20"))

        // A sync moved the day back since the list was read
        show(model, away(1, "2025-06-25"), openEditId = id(1), openedFromToday = true, navId = 1)

        arrived(model, 1)
        assertEquals(LocalDate(2025, 6, 25), model.draft?.until)
    }

    @Test
    fun changeOpensAStretchThatCameAfterTheLastVisit() {
        val model = model()
        show(model, away(1, "2025-06-20"))

        show(model, away(2, "2025-07-08", from = "2025-07-01"), openEditId = id(2), openedFromToday = true, navId = 1)

        arrived(model, 1)
        assertEquals(id(2), model.draft?.id)
    }

    @Test
    fun anUntouchedFormLeftBehindIsOpenedAgainFromWhatIsStored() {
        val model = model()
        show(model, away(1, "2025-06-20"))
        arrived(model, 0)
        model.openEdit(model.data(space)!!.stretches.single())

        show(model, away(1, "2025-06-25"), openEditId = id(1), openedFromToday = true, navId = 1)

        arrived(model, 1)
        assertEquals(LocalDate(2025, 6, 25), model.draft?.until)
    }

    @Test
    fun aChangedFormLeftBehindStays() {
        val model = model()
        show(model, away(1, "2025-06-20"))
        arrived(model, 0)
        model.openEdit(model.data(space)!!.stretches.single())
        model.update { it.copy(kind = AwayKind.Quiet) }

        show(model, away(1, "2025-06-25"), openEditId = id(1), openedFromToday = true, navId = 1)

        arrived(model, 1)
        assertEquals(AwayKind.Quiet, model.draft?.kind)
    }

    @Test
    fun aChangedFormThatWasLeftWhileItWasNotDrawnIsNotOpenedAgain() {
        val model = model()
        show(model, away(1, "2025-06-20"))
        arrived(model, 0)
        model.openEdit(model.data(space)!!.stretches.single())
        model.update { it.copy(kind = AwayKind.Quiet) }

        show(model, openEditId = id(1), openedFromToday = true, navId = 1, guard = UnsavedForms({}))

        arrived(model, 1)
        assertEquals(AwayKind.Away, model.draft?.kind)
    }

    @Test
    fun retryingACommittedTripAfterTheSystemStopsTheAppDoesNotAddItAgain() {
        val handle = SavedStateHandle()
        val before = pinned(AwayViewModel(application, handle))
        show(before, navId = 1)
        arrived(before, 1)
        before.openNew()
        before.update { it.withFrom(LocalDate(2025, 6, 18)) }

        // Android kept the form in its last snapshot. The database write finished afterwards.
        val snapshot: Bundle = handle.savedStateProvider().saveState()
        before.save(view)
        app.waitUntil(10_000) { pump(); before.draft == null }
        val originalId = stretches().single().text("id")

        val restored = pinned(AwayViewModel(application, SavedStateHandle.createHandle(snapshot, null)))
        show(restored, navId = 1)
        waitForData(restored)
        if (restored.draft != null) restored.save(view)
        app.waitUntil(10_000) { pump(); restored.draft == null }
        assertEquals(listOf(originalId), stretches().map { it.text("id") })
    }

    @Test
    fun retryingAfterAStopAsksAboutWhatAnotherDeviceChangedOnTheTrip() {
        val snapshot = snapshotWhileSaving()
        val moved = JsonObject(stretches().single() + ("until" to JsonPrimitive("2025-06-30")))
        val other = RawRecord.read(space, "awayStretches", moved.toString())

        val restored = pinned(AwayViewModel(application, SavedStateHandle.createHandle(snapshot, null)))
        show(restored, other, navId = 1)
        waitForData(restored)
        restored.update { it.withFrom(LocalDate(2025, 6, 16)).copy(until = it.until) }
        restored.save(view)
        app.waitUntil(10_000) { pump(); !restored.busy }
        assertEquals("2025-06-15", stretches().single().text("from"))
        answer(restored, EditChoice.Newer)

        restored.save(view)
        app.waitUntil(10_000) { pump(); restored.draft == null }
        val trip = stretches().single()
        assertEquals("2025-06-15", trip.text("from"))
        assertEquals("2025-06-30", trip.text("until"))
    }

    /** The form asks about the days, which are chosen together. */
    private fun answer(model: AwayViewModel, choice: EditChoice) {
        val asked = model.question.question as EditQuestion.Newer
        model.question.pick(asked.conflicts.single(), choice)
    }

    /** What Android kept of the form while a new trip from 15 to 22 June was being stored, which then ended. */
    private fun snapshotWhileSaving(): Bundle {
        val handle = SavedStateHandle()
        val before = pinned(AwayViewModel(application, handle))
        val gate = CompletableDeferred<Unit>()
        before.openStore = { HeldSaveStore(application.records.open(), gate) }
        show(before, navId = 1)
        arrived(before, 1)
        before.openNew()
        before.save(view)
        // The write is held until here, or it could have ended and closed the form first
        val snapshot: Bundle = handle.savedStateProvider().saveState()
        gate.complete(Unit)
        app.waitUntil(10_000) { pump(); before.draft == null }
        return snapshot
    }

    /** A new trip from 15 to 22 June that was stored while Android stopped the app, so its form is still open. */
    private fun stoppedWhileSaving(from: String, until: String, fails: () -> Boolean = { false }): AwayViewModel {
        val snapshot = snapshotWhileSaving()
        // Another device has moved the trip since
        val moved = JsonObject(stretches().single() + mapOf("from" to JsonPrimitive(from), "until" to JsonPrimitive(until)))

        val restored = pinned(AwayViewModel(application, SavedStateHandle.createHandle(snapshot, null)))
        restored.openStore = { FailingStore(application.records.open(), fails) }
        show(restored, RawRecord.read(space, "awayStretches", moved.toString()), navId = 1)
        // The form is there at once, but it can't be saved until the records are open
        waitForData(restored)
        return restored
    }

    @Test
    fun savingAgainWithoutAnAnswerDoesNotDropWhatWasTyped() {
        val model = stoppedWhileSaving(from = "2025-06-24", until = "2025-06-30")
        model.update { it.copy(until = LocalDate(2025, 6, 23), untilTouched = true) }
        repeat(2) {
            model.save(view)
            app.waitUntil(10_000) { pump(); !model.busy }
            assertTrue(model.question.question is EditQuestion.Newer)
            assertEquals(LocalDate(2025, 6, 23), model.draft?.until)
        }
        assertEquals("2025-06-30", stretches().single().text("until"))

        answer(model, EditChoice.Mine)
        model.update { it.withFrom(LocalDate(2025, 6, 20)) }
        model.save(view)
        app.waitUntil(10_000) { pump(); model.draft == null }
        val trip = stretches().single()
        assertEquals("2025-06-20", trip.text("from"))
        assertEquals("2025-06-23", trip.text("until"))
    }

    @Test
    fun savingAgainAfterAFailedWriteStoresWhatWasTyped() {
        var fails = true
        val model = stoppedWhileSaving(from = "2025-06-15", until = "2025-06-25") { fails }
        model.update { it.copy(until = LocalDate(2025, 6, 28), untilTouched = true) }
        model.save(view)
        app.waitUntil(10_000) { pump(); !model.busy }
        answer(model, EditChoice.Mine)
        model.save(view)
        app.waitUntil(10_000) { pump(); !model.busy }
        assertEquals(AwayProblemKind.SaveFailed, model.problem?.kind)
        assertEquals("2025-06-25", stretches().single().text("until"))

        fails = false
        model.save(view)
        app.waitUntil(10_000) { pump(); model.draft == null }
        assertEquals("2025-06-28", stretches().single().text("until"))
    }

    @Test
    fun aFormThatIsBackBeforeTheRecordsAreOpenSaysItIsNotSaved() {
        val handle = SavedStateHandle()
        val before = pinned(AwayViewModel(application, handle))
        show(before, away(1, "2025-06-20"), navId = 1)
        arrived(before, 1)
        before.openEdit(before.data(space)!!.stretches.single())
        before.update { it.copy(kind = AwayKind.Quiet) }
        val snapshot: Bundle = handle.savedStateProvider().saveState()

        val restored = pinned(AwayViewModel(application, SavedStateHandle.createHandle(snapshot, null)))
        restored.openStore = { error("The database is not open") }
        show(restored, navId = 1)
        app.waitUntil(10_000) { pump(); restored.failed }

        restored.save(view)
        assertEquals(AwayProblemKind.SaveFailed, restored.problem?.kind)
        restored.remove(view)
        assertEquals(AwayProblemKind.DeleteFailed, restored.problem?.kind)
        assertEquals(AwayKind.Quiet, restored.draft?.kind)
        assertEquals("Away", stretches().single().text("kind"))
    }

    @Test
    fun aFormKeptByAnOlderVersionStillOpensAndSavesItsNewTrip() {
        val older = """{"from":"2025-06-18","until":"2025-06-25",""" +
            """"opened":{"kind":"Away","from":"2025-06-15","until":"2025-06-22","length":"Week"}}"""
        val kept = Bundle().apply {
            putString("draft", older)
            putInt("handled", 1)
        }
        val model = pinned(AwayViewModel(application, SavedStateHandle(mapOf("away" to kept))))
        show(model, navId = 1)
        waitForData(model)

        assertEquals(LocalDate(2025, 6, 18), model.draft?.from)
        val given = model.draft?.newId
        model.save(view)
        app.waitUntil(10_000) { pump(); model.draft == null }
        assertEquals(listOf(given), stretches().map { it.text("id") })
    }

    @Test
    fun twoNewTripsAfterEachOtherAreTwoTrips() {
        val model = model()
        show(model)
        waitForData(model)
        val given = List(2) {
            model.openNew()
            val id = model.draft?.newId
            model.save(view)
            app.waitUntil(10_000) { pump(); model.draft == null }
            id
        }

        assertEquals(2, given.toSet().size)
        assertEquals(given.toSet(), stretches().map { it.text("id") }.toSet())
    }

    @Test
    fun aStopBringsBackTheFormThatWasTypedIn() {
        val saved = SavedStateHandle()
        val before = pinned(AwayViewModel(application, saved))
        show(before, away(1, "2025-06-20"), away(2, "2025-07-08", from = "2025-07-01"),
            openEditId = id(1), openedFromToday = true, navId = 1)
        arrived(before, 1)
        // Then another one from the list, with something typed
        before.closeForm()
        before.openEdit(before.data(space)!!.stretches.first { it.id == id(2) })
        before.update { it.copy(kind = AwayKind.Quiet) }

        val stopped: Bundle = saved.savedStateProvider().saveState()
        val after = pinned(AwayViewModel(application, SavedStateHandle.createHandle(stopped, null)))
        show(after, openEditId = id(1), openedFromToday = true, navId = 1)

        app.waitForIdle()
        assertEquals(id(2), after.draft?.id)
        assertEquals(AwayKind.Quiet, after.draft?.kind)
    }

    @Test
    fun aStopKeepsThatTheFormCameFromToday() {
        val saved = SavedStateHandle()
        val before = pinned(AwayViewModel(application, saved))
        show(before, away(1, "2025-06-20"), openEditId = id(1), openedFromToday = true, navId = 1)
        arrived(before, 1)

        val stopped: Bundle = saved.savedStateProvider().saveState()
        val after = pinned(AwayViewModel(application, SavedStateHandle.createHandle(stopped, null)))
        var backCalls = 0
        show(after, onBack = { backCalls++ }, openEditId = id(1), openedFromToday = true, navId = 1)
        waitFor("Away or quiet time")

        app.onNodeWithText("Back").performClick()
        app.waitForIdle()
        assertEquals(1, backCalls)
    }

    @Test
    fun backFromAddShowsTheListAfterAFormFromToday() {
        val model = model()
        var backCalls = 0
        show(model, away(1, "2025-06-20"), onBack = { backCalls++ },
            openEditId = id(1), openedFromToday = true, navId = 1)
        arrived(model, 1)
        tap("Save", scroll = true)
        waitFor("on now")

        tap("Add")
        waitFor("Add away or quiet time")
        app.onNodeWithText("Back").performClick()

        waitFor("Away and quiet time")
        assertEquals(0, backCalls)
    }

    @Test
    fun aSlowSaveOfTheLengthLeavesTheFormAloneAndSaysSoByTheLength() {
        val gate = CompletableDeferred<Unit>()
        val model = model()
        model.openStore = { SlowSaveStore(application.records.open(), gate) }
        show(model, away(1, "2025-06-20"))

        tap("All")
        app.waitUntil(10_000) {
            pump()
            model.savingLength
        }
        tap("Away")
        waitFor("Away or quiet time")
        app.onNodeWithText("Save").assertIsEnabled()

        gate.complete(Unit)
        app.waitUntil(10_000) {
            pump()
            !model.savingLength
        }
        app.onNodeWithText("Couldn't save that. Try again.").assertDoesNotExist()
        app.onNodeWithText("Back").performClick()
        waitFor("Couldn't save that. Try again.")
    }

    @Test
    fun aFormClosesWhenTheRightToEditIsLost() {
        val model = model()
        show(model, away(1, "2025-06-20"))
        tap("Away")
        waitFor("Away or quiet time")

        app.runOnUiThread {
            shownAs.value = ActiveRecords(login = Login("synthetic"), role = CollectionRole.Viewer)
        }

        waitFor("Away and quiet time")
        assertEquals(null, model.draft)
    }

    @Test
    fun theListStaysWhereItWasWhenThePageStartsOver() {
        val days = (10..28).map { "2027-01-$it" } + (10..28).map { "2027-02-$it" }
        runBlocking {
            application.records.open().saveLocal(days.mapIndexed { n, day -> away(n + 1, day, from = day) })
        }
        application.collectionView.value = CollectionView(space, revision = System.nanoTime())
        app.waitUntil(10_000) { application.sync.state.value.active != null }
        var model: AwayViewModel? = null
        var gate = CompletableDeferred(Unit)
        val prepare: (ViewModelStoreOwner) -> Unit = { owner ->
            model = pinned(ViewModelProvider(owner, AwayViewModel.Factory)[AwayViewModel::class.java]).also {
                it.openStore = { gate.await(); application.records.open() }
            }
        }
        val restart = Restart(app)
        restart.show(prepare) { AwayScreen(application, model!!, view, ActiveRecords(), {}) }
        fun row(day: String) = hasText(day, substring = true)
        app.awaitNode(row("10 Jan 2027") or row("28 Feb 2027"))
        val far = app.scrollFar(row("10 Jan 2027"), row("28 Feb 2027"))

        // The records are held back, so the page is drawn without them first
        gate = CompletableDeferred()
        restart.stop()
        restart.start(prepare)
        app.settle()
        gate.complete(Unit)

        app.assertKept(far)
    }
}

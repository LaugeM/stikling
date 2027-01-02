package app.stikling.propagations

import androidx.activity.compose.setContent
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.lifecycle.ViewModelProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.stikling.core.measurements.MeasureDraft
import app.stikling.ActiveRecords
import app.stikling.awaitNode
import app.stikling.assertKept
import app.stikling.scrollFar
import app.stikling.Restart
import app.stikling.testStatus
import app.stikling.R
import app.stikling.plants.OpenPages
import app.stikling.StiklingApp
import app.stikling.SyncStatus
import app.stikling.today.TodayRecords
import app.stikling.today.TodayUi
import app.stikling.account.Login
import app.stikling.core.sync.CollectionRole
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.StiklingApplication
import app.stikling.edits.SheetCopy
import app.stikling.StiklingTheme
import app.stikling.core.care.TimelineKind
import app.stikling.core.edits.EditQuestion
import app.stikling.edits.deletedElsewhere
import kotlin.time.Instant
import app.stikling.core.model.GrowingMedium
import app.stikling.core.model.PropagationStage
import app.stikling.core.pots.LibraryColour
import app.stikling.core.propagations.BatchUnitAction
import app.stikling.core.propagations.OutcomeFailure
import app.stikling.core.propagations.BatchHistory
import app.stikling.core.propagations.PotUpStart
import app.stikling.core.propagations.entry
import app.stikling.core.propagations.Progress
import app.stikling.core.propagations.PropagationDate
import app.stikling.core.propagations.PropagationLoader
import app.stikling.core.storage.*
import app.stikling.pressBackInSheet
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.rooms.PlaceEntry
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PropagationActionsTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private val main = MainSpaces.collection
    private val id = "abcdef00-1234-4567-89ab-000000000001"

    @After
    fun closeStore() = runBlocking { app.records.close() }

    private fun batch(extra: String = "") = RawRecord.read(main, "propagations",
        """{"id":"$id","nickname":"Basil","type":"Cutting","medium":"Water","initialCount":3,
            "startedOn":"2026-03-01","stage":"Started"$extra}""")

    private fun list(kind: String) = runBlocking { app.records.open().list(main, kind).map { it.data } }

    private fun text(value: JsonElement?) = (value as? JsonPrimitive)?.contentOrNull

    private fun waitFor(text: String) {
        try {
            ui.waitUntil("Shows $text", 10_000) { ui.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
        } catch (timeout: ComposeTimeoutException) {
            throw AssertionError("Missing '$text' on screen:\n" + ui.onRoot().printToString(), timeout)
        }
    }

    /** The model the open sheet saves through. */
    private fun actions() =
        ViewModelProvider(ui.activity)[propagationActionsViewModelKey(main), PropagationActionsViewModel::class.java]

    /** Waits for every save the model started to finish, so a second tap's save can't still be running. */
    private fun awaitSaves() = ui.waitUntil(10_000) { !actions().hasActiveSave }

    private fun openProfile(record: RawRecord = batch()) {
        ui.onNodeWithText("Propagate").performClick()
        runBlocking { app.records.open().saveLocal(listOf(record)) }
        app.collectionView.value = CollectionView(revision = 1)
        ui.waitUntil("Shows Basil in the propagation list", 10_000) {
            runCatching { ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Basil")) }.isSuccess
        }
        waitFor("Basil")
        ui.onNodeWithText("Basil").performClick()
        waitFor("Care")
    }

    private fun openScrolledChoice(label: String) {
        ui.onNode(hasText(label) and hasClickAction()).performScrollTo().assertIsDisplayed().assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun press(label: String) = ui.onNode(hasText(label) and hasClickAction()).performScrollTo().performClick()

    @Test
    fun theStageSheetMovesTheBatchOnAndTellsAboutTheFirstRoot() {
        openProfile()
        ui.onNodeWithText("Add a photo").assertExists()
        ui.onNodeWithText("Rooting?").performClick()
        waitFor("How far along")
        ui.onNode(hasText("Rooting") and isSelectable()).performClick()
        waitFor("First root, day")
        ui.onNodeWithText("How far along").assertDoesNotExist()
        val saved = list("propagations").single()
        assertEquals("Rooting", text(saved["stage"]))
        assertNotNull(text(saved["firstRootOn"]))
        ui.onNodeWithText("Close").performClick()
        ui.onNodeWithText("First root, day", substring = true).assertDoesNotExist()
    }

    @Test
    fun aSeenRootNoticeDoesNotPullTheDiaryBackToTheTopAfterLabels() {
        runBlocking {
            app.records.open().saveLocal((1..25).map { day -> RawRecord.read(main, "timeline",
                """{"id":"${TodayRecords.id(day)}","subjectId":"$id","subjectType":"Propagation","kind":"Note",
                    "occurredAt":"2026-03-${day.toString().padStart(2, '0')}T12:00:00Z","text":"Diary $day"}""") })
        }
        openProfile()
        ui.scrollFar(hasText("Diary 1"))
        // A newly saved first root must still bring its notice into view, even from the far row.
        ui.onNodeWithText("Rooting?").performClick()
        waitFor("How far along")
        ui.onNode(hasText("Rooting") and isSelectable()).performClick()
        waitFor("First root, day")
        ui.onNodeWithText("First root, day", substring = true).assertIsDisplayed()
        assertNotNull(text(list("propagations").single()["firstRootOn"]))

        // Leave the notice open, scroll away from it, and cover the profile with a label page.
        val far = ui.scrollFar(hasText("Diary 1"))
        fun labelAndBack(turned: Boolean) {
            ui.onNodeWithContentDescription("More for this propagation").performClick()
            press("Print a label")
            waitFor("Leave out Basil")
            if (turned) {
                ui.activityRule.scenario.recreate()
                waitFor("Leave out Basil")
            }
            ui.onNodeWithText("Back").performClick()
            ui.assertKept(far)
        }
        labelAndBack(turned = false)
        labelAndBack(turned = true)
        // The notice is still there; only the automatic jump is consumed.
        ui.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("First root, day", substring = true))
        ui.onNodeWithText("First root, day", substring = true).assertIsDisplayed()
        ui.scrollFar(hasText("Diary 1"))

        // Consuming the old notice must not suppress the next actual action's notice.
        ui.onNodeWithText("Rooted?").performClick()
        waitFor("Mark failed")
        press("Mark failed")
        waitFor("It stays in the history")
        ui.onNode(hasSetTextAction() and hasText("How many (3 left)")).performScrollTo().performTextReplacement("2")
        press("Mark 2 as failed")
        waitFor("Marked 2 as failed")
        ui.onNodeWithText("Marked 2 as failed.").assertIsDisplayed()
        assertEquals("2", text(list("propagations").single()["failedCount"]))
    }

    @Test
    fun aDateIsAddedOnTheStageSheetAndRemovedAgain() {
        openProfile()
        ui.onNodeWithText("Rooting?").performClick()
        waitFor("Saw a new leaf")
        press("Saw a new leaf")
        press("Save")
        ui.waitUntil(10_000) { text(list("propagations").single()["firstLeafOn"]) != null }
        waitFor("First leaf, day")
        ui.waitUntil(10_000) {
            ui.onAllNodes(hasContentDescription("First leaf: ", substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNode(hasContentDescription("First leaf: ", substring = true)).performScrollTo().performClick()
        press("Remove")
        ui.waitUntil(10_000) { text(list("propagations").single()["firstLeafOn"]) == null }
    }

    @Test
    fun aNoteSurvivesTurningThePhoneAndADoubleTapSavesItOnce() {
        openProfile()
        ui.onNodeWithText("Note").performClick()
        waitFor("Add a note")
        ui.onNode(hasSetTextAction()).performTextInput("Roots showing")
        ui.activityRule.scenario.recreate()
        waitFor("Roots showing")
        ui.onNodeWithText("Add note").performScrollTo().assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick) {
                it()
                it()
            }
        ui.waitUntil(10_000) { list("timeline").isNotEmpty() }
        ui.waitForIdle()
        awaitSaves()
        assertEquals(listOf("Roots showing"), list("timeline").map { text(it["text"]) })
        waitFor("Roots showing")
        ui.onNodeWithText("Add a note").assertDoesNotExist()
    }

    @Test
    fun aMeasurementAloneSurvivesTurningThePhoneAndADoubleTapSavesItOnce() {
        openProfile()
        ui.onNodeWithText("Note").performClick()
        waitFor("Add a note")
        press("Measure")
        ui.onNode(hasSetTextAction() and hasText("Height (cm)")).performScrollTo().performTextInput("12.5")
        ui.activityRule.scenario.recreate()
        waitFor("Height (cm)")
        ui.waitUntil(10_000) {
            ui.onAllNodes(hasText("Add measurements") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText("Add measurements").performScrollTo().performSemanticsAction(SemanticsActions.OnClick) {
            it()
            it()
        }
        awaitSaves()
        assertEquals(listOf("Measured"), list("timeline").map { text(it["event"]) })
        assertEquals(listOf("12.5"), list("measurements").map { text(it["value"]) })
        waitFor("12.5 cm tall")
    }

    @Test
    fun careIsLoggedFromTheSheetAndCanBeRemovedThere() {
        openProfile()
        ui.onNodeWithText("Care").performClick()
        waitFor("Changed the water today")
        press("Changed the water today")
        ui.waitUntil(10_000) { list("propagationCareLogs").isNotEmpty() }
        ui.waitUntil(10_000) { ui.onAllNodesWithText("Changed the water today").fetchSemanticsNodes().isEmpty() }
        assertEquals("ChangedWater", text(list("propagationCareLogs").single()["kind"]))

        ui.waitUntil(10_000) {
            ui.onAllNodes(hasText("Care") and hasClickAction()).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNode(hasText("Care") and hasClickAction()).performClick()
        waitFor("Changed the water today")
        ui.waitUntil(10_000) {
            ui.onAllNodes(hasContentDescription("Remove Changed the water", substring = true))
                .fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNode(hasContentDescription("Remove Changed the water", substring = true)).performScrollTo().performClick()
        ui.waitUntil(10_000) { text(list("propagationCareLogs").single()["deletedAt"]) != null }
    }

    @Test
    fun pottingUpTwoStaysOnTheProfileAndLinksToThePlants() {
        openProfile()
        ui.onNodeWithText("Rooting?").performClick()
        waitFor("How far along")
        press("Pot up")
        waitFor("How they are potted")
        ui.onNode(hasSetTextAction() and hasText("How many (3 left)")).performScrollTo().performTextReplacement("2")
        ui.onNode(hasSetTextAction() and hasText("Nickname")).assertTextContains("Basil")
        press("+ New room")
        ui.onNode(hasSetTextAction() and hasText("New room")).performScrollTo().performTextInput("Kitchen")
        press("Pot up 2")
        waitFor("Potted up 2:")
        ui.onNodeWithText("Now 2 plants").assertExists()
        assertEquals(listOf("Basil 1", "Basil 2"), list("plants").map { text(it["nickname"]) }.sortedBy { it })
        assertEquals("Kitchen", text(list("places").single()["name"]))
        assertEquals("2", text(list("propagations").single()["pottedUpCount"]))

        ui.onNodeWithText("Basil 1").performClick()
        ui.waitUntil(10_000) { ui.onAllNodesWithText("How they are potted").fetchSemanticsNodes().isEmpty() }
        waitFor("Basil 1")
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitFor("Potted up 2:")
    }

    @Test
    fun aPotUpWithNoNameIsRefusedAndKeepsWhatWasPicked() {
        openProfile(batch(""","genus":"""""))
        ui.onNodeWithText("Rooting?").performClick()
        waitFor("How far along")
        press("Pot up")
        waitFor("How they are potted")
        ui.onNode(hasSetTextAction() and hasText("Nickname")).performScrollTo().performTextClearance()
        press("Pot up")
        waitFor("Give the plant a nickname or a genus.")
        assertTrue(list("plants").isEmpty())
        ui.onNodeWithText("How they are potted").assertExists()
    }

    @Test
    fun aDatabaseErrorIsShownAndTheNoteStays() {
        openProfile()
        ui.onNodeWithText("Note").performClick()
        waitFor("Add a note")
        ui.onNode(hasSetTextAction()).performTextInput("Keep me")
        ui.waitUntil(10_000) {
            ui.onAllNodes(hasText("Add note") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        runBlocking { app.records.close() }
        press("Add note")
        waitFor("Couldn't save that. Try again.")
        ui.onNode(hasSetTextAction()).assertTextContains("Keep me")
        assertTrue(list("timeline").isEmpty())
    }

    @Test
    fun aSwitchOfCollectionClosesTheSheetAndSavesNothing() {
        openProfile()
        ui.onNodeWithText("Note").performClick()
        waitFor("Add a note")
        ui.onNode(hasSetTextAction()).performTextInput("Not for the other one")
        app.collectionView.value = CollectionView(RecordSpace(RecordOwner.Collection, "other"), 2)
        ui.waitUntil(10_000) { ui.onAllNodesWithText("Add a note").fetchSemanticsNodes().isEmpty() }
        app.collectionView.value = CollectionView(revision = 3)
        waitFor("Propagations")
        ui.onNodeWithText("Add a note").assertDoesNotExist()
        assertTrue(list("timeline").isEmpty())
    }

    @Test
    fun theDockOffersOnlyWhatThePersonMayDo() {
        val store = MemoryRecordStore()
        val row = runBlocking {
            store.saveLocal(listOf(batch()))
            PropagationLoader(store, main, TimeZone.UTC).load(LocalDate(2026, 12, 22), "en").filter(Progress.All).single()
        }
        var canLog = false
        var canEdit = false
        fun show() = ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme {
                    BatchProfile(row, BatchHistory(emptyList(), emptyList()), PropagationText(LocalResources.current),
                        LocalPhotos(app.media, main, TimeZone.UTC) { false },
                        ProfileActions(canLog, canEdit, null, {}, {}, {}))
                }
            }
        }
        show()
        ui.waitForIdle()
        ui.onNodeWithText("Note").assertDoesNotExist()
        ui.onNodeWithText("Care").assertDoesNotExist()
        ui.onNodeWithText("Rooting?").assertDoesNotExist()

        canLog = true
        show()
        ui.waitForIdle()
        ui.onNodeWithText("Note").assertExists()
        ui.onNodeWithText("Care").assertExists()
        ui.onNodeWithText("Rooting?").assertDoesNotExist()

        canEdit = true
        show()
        ui.waitForIdle()
        ui.onNodeWithContentDescription("Stage: Started. Change stage or pot up").assertExists()
    }

    @Test
    fun markingFailedFromTheStageSheetSavesOnceAndCloses() {
        openProfile()
        ui.onNodeWithText("Rooting?").performClick()
        waitFor("Mark failed")
        press("Mark failed")
        waitFor("It stays in the history")
        ui.onNode(hasSetTextAction() and hasText("How many (3 left)")).performScrollTo().performTextReplacement("2")
        ui.onNodeWithText("Rotted").performScrollTo().performClick()
        ui.onNodeWithText("Mark 2 as failed").performScrollTo()
            .performSemanticsAction(SemanticsActions.OnClick) {
                it()
                it()
            }
        awaitSaves()
        assertEquals(1, list("timeline").size)
        assertEquals("2", text(list("propagations").single()["failedCount"]))
        assertEquals("Rotted", text(list("timeline").single()["failReason"]))
        ui.onNodeWithText("How far along").assertDoesNotExist()
    }

    @Test
    fun givingAwayWithAPriceFromTheStageSheetSavesThePrice() {
        openProfile()
        ui.onNodeWithText("Rooting?").performClick()
        waitFor("Gave some away")
        press("Gave some away")
        waitFor("Who got it?")
        ui.onNode(hasSetTextAction() and hasText("How many (3 left)")).performScrollTo().performTextReplacement("2")
        ui.onNode(hasSetTextAction() and hasText("Who got it?", substring = true))
            .performScrollTo().performTextInput("Mette")
        press("They were sold")
        ui.onNode(hasSetTextAction() and hasText("Price for all of them", substring = true))
            .performScrollTo().performTextInput("125,50")
        press("Mark 2 as given away")
        ui.waitUntil(10_000) { list("timeline").isNotEmpty() }
        assertEquals("2", text(list("propagations").single()["givenAwayCount"]))
        val line = list("timeline").single()
        assertEquals("GaveAway", text(line["event"]))
        assertEquals("125.50", text(line["price"]))
        assertTrue(text(line["text"])!!.contains("Mette"))
        ui.onNodeWithText("How far along").assertDoesNotExist()
    }

    @Test
    fun aSplitFromTheStageSheetOpensTheNewPropagation() {
        openProfile()
        ui.onNodeWithText("Rooting?").performClick()
        waitFor("Move some to a new batch")
        press("Move some to a new batch")
        waitFor("One or more got ahead")
        ui.onNode(hasSetTextAction() and hasText("How many (up to 2)")).performScrollTo().performTextReplacement("2")
        press("Rooted")
        press("Split off 2")
        ui.waitUntil(10_000) { list("propagations").size == 2 }
        waitFor("Split off from")
        val batches = list("propagations")
        val child = batches.single { text(it["splitFromId"]) != null }
        assertEquals("2", text(child["initialCount"]))
        assertEquals("Rooted", text(child["stage"]))
        assertEquals("2", text(batches.single { text(it["splitFromId"]) == null }["splitOffCount"]))
        ui.onNodeWithText("How far along").assertDoesNotExist()
    }

    @Test
    fun backFromAnEndFormWritesNothing() {
        openProfile()
        ui.onNodeWithText("Rooting?").performClick()
        waitFor("Mark failed")
        press("Mark failed")
        waitFor("It stays in the history")
        ui.onNode(hasSetTextAction() and hasText("How many (3 left)")).performScrollTo().performTextReplacement("2")
        // The profile behind the sheet has its own Back button at the top, so the sheet's is the lower one
        val backs = ui.onAllNodes(hasText("Back") and hasClickAction()).fetchSemanticsNodes()
        assertEquals(2, backs.size)
        val lower = backs.indices.maxBy { backs[it].boundsInRoot.bottom }
        ui.onAllNodes(hasText("Back") and hasClickAction())[lower].performScrollTo().performClick()
        waitFor("Leave without saving?")
        ui.onNodeWithText("Leave").performClick()
        waitFor("How far along")
        assertTrue(list("timeline").isEmpty())
        assertNull(text(list("propagations").single()["failedCount"]))
        press("Mark failed")
        waitFor("It stays in the history")
    }

    @Test
    fun markingFailedShowsANoticeOnTheProfile() {
        openProfile()
        ui.onNodeWithText("Rooting?").performClick()
        waitFor("Mark failed")
        press("Mark failed")
        waitFor("It stays in the history")
        ui.onNode(hasSetTextAction() and hasText("How many (3 left)")).performScrollTo().performTextReplacement("2")
        press("Mark 2 as failed")
        ui.waitUntil(10_000) { list("timeline").isNotEmpty() }
        waitFor("Marked 2 as failed")
        ui.onNodeWithText("How far along").assertDoesNotExist()
        ui.onNodeWithText("Close").performClick()
        ui.onNodeWithText("Marked 2 as failed").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "en-rGB-w907dp-h412dp-land")
    fun aFormOpensAtItsTopAlsoWhenTheChoiceWasFurtherDown() {
        openProfile()
        ui.onNodeWithText("Rooting?").performClick()
        waitFor("Gave some away")
        openScrolledChoice("Gave some away")
        waitFor("Who got it?")
        ui.onNode(hasSetTextAction() and hasText("How many (3 left)")).assertIsDisplayed()
    }

    @Test
    fun givingAwayShowsANoticeOnTheProfile() {
        openProfile()
        ui.onNodeWithText("Rooting?").performClick()
        waitFor("Gave some away")
        press("Gave some away")
        waitFor("Who got it?")
        ui.onNode(hasSetTextAction() and hasText("How many (3 left)")).performScrollTo().performTextReplacement("2")
        press("Mark 2 as given away")
        ui.waitUntil(10_000) { list("timeline").isNotEmpty() }
        waitFor("Marked 2 as given away")
        ui.onNodeWithText("How far along").assertDoesNotExist()
    }

    @Test
    fun aPropagationDeletedWhileAFormIsOpenShowsOnlyTheMessage() {
        openProfile()
        ui.onNodeWithText("Rooting?").performClick()
        waitFor("Mark failed")
        press("Mark failed")
        waitFor("It stays in the history")
        // A sync elsewhere deletes the propagation
        runBlocking {
            app.records.open().saveLocal(listOf(batch(",\"deletedAt\":\"2026-03-02T00:00:00Z\"")))
        }
        app.collectionView.value = CollectionView(revision = 2)
        waitFor("doesn't exist or was deleted")
        // The list behind the sheet reloads too; wait for its Loading to clear
        ui.waitUntil(10_000) { ui.onAllNodesWithText("Loading…").fetchSemanticsNodes().isEmpty() }
        waitFor("doesn't exist or was deleted")
        // The form is gone; only the message stays
        ui.onNodeWithText("It stays in the history").assertDoesNotExist()
        ui.onNodeWithText("Mark 2 as failed").assertDoesNotExist()
    }

    @Test
    fun aPropagationFinishedWhileAFormIsOpenClosesTheSheet() {
        openProfile()
        ui.onNodeWithText("Rooting?").performClick()
        waitFor("Mark failed")
        press("Mark failed")
        waitFor("It stays in the history")
        // A sync elsewhere finishes the propagation, so the ending actions are no longer offered
        runBlocking {
            app.records.open().saveLocal(listOf(batch(",\"stage\":\"Done\"")))
        }
        app.collectionView.value = CollectionView(revision = 2)
        ui.waitUntil(10_000) { ui.onAllNodesWithText("It stays in the history").fetchSemanticsNodes().isEmpty() }
        ui.onNodeWithText("How far along").assertDoesNotExist()
    }

    @Test
    fun twoSplitsReturnThroughBothBatchesAfterRecreation() {
        openProfile(batch(",\"notes\":\"Original batch history\""))
        ui.onNodeWithText("Rooting?").performClick()
        waitFor("Move some to a new batch")
        press("Move some to a new batch")
        waitFor("One or more got ahead")
        ui.onNode(hasSetTextAction() and hasText("How many (up to 2)")).performScrollTo().performTextReplacement("2")
        press("Split off 2")
        waitFor("Rooted?")
        ui.onNodeWithText("Rooted?").performClick()
        waitFor("Move some to a new batch")
        press("Move some to a new batch")
        waitFor("One or more got ahead")
        press("Split off")
        waitFor("Pot up")
        ui.activityRule.scenario.recreate()
        waitFor("Pot up")
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitFor("Rooted?")
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitFor("Original batch history")
        ui.onNodeWithText("Rooting?").assertIsDisplayed()
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitFor("Search propagations")
        assertEquals(3, list("propagations").size)
    }

    @Test
    fun backFromASplitGoesToThePropagationItCameFrom() {
        openProfile()
        ui.onNodeWithText("Rooting?").performClick()
        waitFor("Move some to a new batch")
        press("Move some to a new batch")
        waitFor("One or more got ahead")
        press("Split off")
        ui.waitUntil(10_000) { list("propagations").size == 2 }
        // The new propagation is shown
        waitFor("Split off from")
        // Back goes to the propagation it was split from, not to the list
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitFor("Care")
        ui.onNodeWithText("Split off from").assertDoesNotExist()
        // A second back goes to the list
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitFor("Propagations")
    }

    @Test
    @Config(qualifiers = "en-rGB-w907dp-h412dp-land")
    fun backFromAFormLeadsToWhereTheChoicesWere() {
        openProfile()
        ui.onNodeWithText("Rooting?").performClick()
        waitFor("Mark failed")
        ui.onNodeWithText("Mark failed").assertIsNotDisplayed()
        openScrolledChoice("Mark failed")
        waitFor("It stays in the history")
        // The profile behind the sheet has a Back button too
        ui.onNode(hasText("Back") and hasClickAction() and hasAnyAncestor(hasAnyDescendant(hasText("It stays in the history", substring = true))))
            .performScrollTo().performClick()
        waitFor("How far along")
        ui.onNodeWithText("Mark failed").assertIsDisplayed()
    }

    @Test
    fun backAsksBeforeWhatWasPickedOnAFormIsDropped() {
        openProfile()
        ui.onNodeWithText("Rooting?").performClick()
        waitFor("Mark failed")
        press("Mark failed")
        waitFor("It stays in the history")
        press("Rotted")
        val formsBack = hasText("Back") and hasClickAction() and
            hasAnyAncestor(hasAnyDescendant(hasText("It stays in the history", substring = true)))
        // The form's own button and Android's Back both ask
        ui.onNode(formsBack).performScrollTo().performClick()
        waitFor("Leave without saving?")
        ui.onNodeWithText("Keep editing").performClick()
        ui.onNodeWithText("Leave without saving?").assertDoesNotExist()
        ui.pressBackInSheet()
        waitFor("Leave without saving?")
        ui.onNodeWithText("Keep editing").performClick()

        ui.onNode(formsBack).performScrollTo().performClick()
        waitFor("Leave without saving?")
        ui.onNodeWithText("Leave").performClick()
        waitFor("How far along")
        // What was dropped isn't asked about again
        ui.pressBackInSheet()
        ui.waitUntil(10_000) { ui.onAllNodesWithText("How far along").fetchSemanticsNodes().isEmpty() }
        assertNull(text(list("propagations").single()["outcome"]))
    }

    @Test
    fun aDayThatWasPickedIsAskedAboutBeforeAStageOrTheOtherDateAndKeptByTheForms() {
        openProfile()
        ui.onNodeWithText("Rooting?").performClick()
        waitFor("Saw a new leaf")
        val model = ViewModelProvider(ui.activity)[propagationActionsViewModelKey(main), PropagationActionsViewModel::class.java]
        val input = model.sheet!!.stage
        val picked = LocalDate(2026, 3, 9)
        press("Add the date")
        ui.runOnUiThread { input.pick(picked) }

        press("Saw a new leaf")
        waitFor("Leave without saving?")
        ui.onNodeWithText("Keep editing").performClick()
        ui.runOnIdle { assertEquals(PropagationDate.FirstRoot to picked, input.editing to input.draft) }

        // The forms don't take its place, so it is there again on the way back
        press("Pot up")
        ui.waitUntil(10_000) { model.sheet!!.potUp != null }
        ui.onNodeWithText("Leave without saving?").assertDoesNotExist()
        ui.runOnUiThread { model.backFromPotUp() }
        waitFor("Mark failed")
        press("Mark failed")
        waitFor("It stays in the history")
        ui.onNodeWithText("Leave without saving?").assertDoesNotExist()
        ui.runOnUiThread { model.backFromEnd() }
        waitFor("How far along")
        ui.runOnIdle { assertEquals(PropagationDate.FirstRoot to picked, input.editing to input.draft) }

        press("Rooted")
        waitFor("Leave without saving?")
        assertEquals("Started", text(list("propagations").single()["stage"]))
        ui.onNodeWithText("Leave").performClick()
        ui.waitUntil(10_000) { text(list("propagations").single()["stage"]) == "Rooted" }
    }

    @Test
    fun whateverIsPickedInASheetCounts() {
        val today = LocalDate(2026, 12, 17)
        fun potUp(change: PotUpInput.() -> Unit) = PotUpInput(PotUpStart(null, GrowingMedium.Soil, null, null, null, mediumChosen = false), today).also {
            assertFalse(it.isChanged)
            it.change()
        }.isChanged
        assertTrue(potUp { pickMedium(GrowingMedium.Leca) })
        assertTrue(potUp { room = PlaceEntry("Kitchen") })
        assertTrue(potUp { intoPlantId = id })
        assertTrue(potUp { date = LocalDate(2026, 12, 16) })
        assertTrue(potUp { mode = PotMode.Into })
        assertFalse(potUp { changeMedium = true })

        val stage = StageInput()
        stage.edit(PropagationDate.FirstRoot, today)
        assertFalse(stage.isChanged)
        stage.pick(LocalDate(2026, 12, 16))
        assertTrue(stage.isChanged)
    }

    @Test
    fun backAsksBeforeATypedNoteIsDropped() {
        openProfile()
        ui.onNodeWithText("Note").performClick()
        waitFor("Add a note")
        ui.onNode(hasSetTextAction()).performTextInput("Roots showing")
        ui.pressBackInSheet()
        waitFor("Leave without saving?")
        ui.onNodeWithText("Keep editing").performClick()
        ui.onNode(hasSetTextAction()).assertTextContains("Roots showing")

        ui.pressBackInSheet()
        waitFor("Leave without saving?")
        ui.onNodeWithText("Leave").performClick()
        ui.waitUntil(10_000) { ui.onAllNodesWithText("Add a note").fetchSemanticsNodes().isEmpty() }
        assertTrue(list("timeline").isEmpty())
    }

    private val entryId = "abcdef00-1234-4567-89ab-000000000070"

    private fun entry(extra: String = "", kind: String = "Note", on: String = "2026-03-05") = RawRecord.read(main, "timeline",
        """{"id":"$entryId","subjectType":"Propagation","subjectId":"$id","kind":"$kind","text":"Roots showing",
            "occurredAt":"${on}T12:00:00Z","createdAt":"2026-03-05T12:00:00Z","updatedAt":"2026-03-05T12:00:00Z"$extra}""")

    private fun save(record: RawRecord) = runBlocking { app.records.open().saveLocal(listOf(record)) }

    /** Opens the menu of the history's one entry and picks [item]. */
    private fun entryMenu(item: String) {
        val dots = hasContentDescription("More about this entry", substring = true)
        ui.waitUntil(10_000) { ui.onAllNodes(dots).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(dots).performScrollTo().performClick()
        ui.onNodeWithText(item).performClick()
    }

    /** The sheet can be saved once it has read what is stored. */
    private fun waitToSave() = ui.waitUntil(10_000) {
        ui.onAllNodes(hasText("Save") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
    }

    // The sheet's button stays put while its fields scroll, so there is nothing to scroll to it
    private fun pressSave() {
        ui.onNode(hasText("Save") and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick) { it() }
    }

    private fun openCorrection() {
        save(entry())
        openProfile()
        entryMenu("Correct entry")
        ui.waitUntil(10_000) { ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun aDiscardedCorrectionCannotFollowAnotherOpeningOfTheSameBatch() {
        save(entry())
        save(batch())
        var visiting by mutableStateOf(true)
        val application = app
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme {
                    if (visiting) PropagationRoute(CollectionView(), start = id) { _, _ -> }
                }
            }
        }
        waitFor("Care")
        entryMenu("Correct entry")
        ui.waitUntil(10_000) { ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasSetTextAction()).performTextReplacement("Discard me")
        // A discarded page no longer has a drawn guard to call the model when it goes away.
        ui.runOnIdle { visiting = false }
        ui.runOnIdle { visiting = true }
        waitFor("Care")
        ui.onNodeWithText("Discard me").assertDoesNotExist()
        assertEquals("Roots showing", text(list("timeline").single()["text"]))
    }

    @Test
    fun reviewMilestoneKeepsTheTypedDayAndComparesEveryRetryWithTheValueItActuallyFound() {
        fun row(day: String) = batch(""","firstLeafOn":"$day"""")
        openProfile(row("2026-03-05"))
        ui.onNodeWithText("Rooting?").performClick()
        waitFor("How far along")
        fun edit() = ui.onNode(hasContentDescription("First leaf: ", substring = true)).performScrollTo().performClick()
        edit()
        val target = LocalDate(2026, 3, 9)
        ui.runOnIdle { actions().sheet!!.stage.pick(target) }
        fun changed(day: LocalDate, remove: Boolean = false) = app.getString(
            if (remove) R.string.cutting_remove_changed else R.string.cutting_date_changed, PropagationText(app.resources).date(day))
        save(row("2026-03-06")); press("Save"); waitFor(changed(LocalDate(2026, 3, 6)))
        save(row("2026-03-07")); press("Save"); waitFor(changed(LocalDate(2026, 3, 7)))
        assertEquals(target, ui.runOnIdle { actions().sheet!!.stage.draft })
        // A conscious third tap may now replace March 7; not while it was March 6.
        press("Save")
        ui.waitUntil(10_000) { text(list("propagations").single()["firstLeafOn"]) == target.toString() }
        waitFor("How far along")
        ui.waitUntil(10_000) { !actions().busy && actions().sheet?.data?.firstLeafOn == target }
        edit()
        save(row("2026-03-08")); press("Remove"); waitFor(changed(LocalDate(2026, 3, 8), true))
        save(batch()); press("Remove") // Already removed elsewhere: succeeds, no second conflict.
        ui.waitUntil(10_000) { !actions().busy && actions().sheet?.stage?.editing == null }
        assertNull(text(list("propagations").single()["firstLeafOn"]))
    }

    @Test
    fun reviewRemainderRequiresAConsciousRetryAndLetsAnOversizedPotUpCountBeCorrected() {
        openProfile()
        ui.onNodeWithText("Rooting?").performClick(); waitFor("How far along"); press("Pot up"); waitFor("How they are potted")
        val nick = hasSetTextAction() and hasText("Nickname")
        ui.onNode(nick).performScrollTo().performTextReplacement("Fictional survivor")
        ui.onNode(hasSetTextAction() and hasText("How many (3 left)")).performScrollTo().performTextReplacement("2")
        save(batch(""","failedCount":2""")); press("Pot up 2"); waitFor(app.getString(R.string.cutting_count_changed, 1))
        val amount = hasSetTextAction() and hasText("How many (1 left)")
        ui.awaitNode(amount); ui.onNode(amount).assertTextContains("2")
        ui.onNode(hasText("Pot up") and hasClickAction()).assertIsNotEnabled()
        ui.onNode(nick).assertTextContains("Fictional survivor")
        assertTrue(list("plants").isEmpty())
        ui.onNode(amount).performScrollTo().performTextReplacement("1"); press("Pot up")
        ui.waitUntil(10_000) { list("plants").size == 1 }
        assertEquals("Fictional survivor", text(list("plants").single()["nickname"]))
        assertEquals("2", text(list("propagations").single()["failedCount"]))
    }

    @Test
    fun reviewLossKeepsNoteAndReasonUntilRetryAfterAChangedRemainder() {
        openProfile()
        ui.onNodeWithText("Rooting?").performClick(); waitFor("Mark failed"); press("Mark failed"); waitFor("It stays in the history")
        ui.onNodeWithText("Rotted").performScrollTo().performClick()
        ui.onNode(hasSetTextAction() and hasText("Note", substring = true)).performScrollTo().performTextReplacement("Fictional brown leaf")
        val label = app.resources.getQuantityString(R.plurals.batch_end_mark_failed, 1, 1)
        save(batch(""","failedCount":1""")); press(label); waitFor(app.getString(R.string.cutting_count_changed, 2))
        ui.onNode(hasSetTextAction() and hasText("Fictional brown leaf")).assertExists()
        ui.onNode(hasText("Rotted") and isSelected()).assertExists()
        press(label); ui.waitUntil(10_000) { text(list("propagations").single()["failedCount"]) == "2" }
        assertEquals(1, list("timeline").size)
    }

    @Test
    fun reviewReadOnlyCopySpellsOutThePotsColourAndTheCuttingsFailureReason() {
        val day = LocalDate(2026, 3, 4)
        val pot = PotUpInput(PotUpStart(null, GrowingMedium.Soil, null, null, null, false), day).apply {
            newPot = CuttingPotDraft(id, "Fictional red pot", "7,5", LibraryColour.Pink)
        }
        val d = CuttingActionDraft(SheetKind.Stage, pot = pot.saveDraft())
        val copied = d.lines(app.resources)
        assertTrue(copied.any { it.contains("Pink") }); assertTrue(copied.any { it.contains("7,5") })
        assertTrue(copied.any { it.contains("Fictional red pot") })
        val loss = CuttingEndDraft(BatchUnitAction.Failed, id, "2",
            OutcomeFailure.Rotted, "Fictional loss", "", false, "",
            PropagationStage.Started, day, 3)
        val endLines = d.copy(pot = null, end = loss).lines(app.resources)
        assertTrue(endLines.any { it.contains("Rotted") }); assertTrue(endLines.any { it.contains("Fictional loss") })
    }

    @Test
    fun reviewASelectedFeedRemainsReadableOnlyForTheSamePersonWithoutAnyWriteControls() {
        val application = app
        val status = application.testStatus()
        val helper = ActiveRecords(Login(id), id, null, CollectionRole.Helper)
        save(RawRecord.read(main, "feeds", """{"id":"fa240000-0000-4000-8000-000000000034","name":"Fictional leaf feed"}"""))
        ui.runOnIdle { status.value = SyncStatus(active = helper) }
        openProfile()
        ui.onNodeWithText("Care").performClick(); waitFor("Fictional leaf feed")
        ui.onNode(hasText("Fictional leaf feed") and hasClickAction()).performScrollTo().performClick()
        ui.runOnIdle { status.value = SyncStatus(active = helper.copy(role = CollectionRole.Viewer)) }
        waitFor("Feed: Fictional leaf feed")
        assertTrue(ui.runOnIdle { actions().sheet?.readOnly == true && actions().sheet?.session == null })
        ui.onAllNodes(hasText("Fictional leaf feed") and hasClickAction()).assertCountEquals(0)
        assertTrue(list("propagationCareLogs").isEmpty())
        ui.runOnIdle { status.value = SyncStatus(active = helper.copy(personId = entryId, login = Login(entryId))) }
        ui.waitUntil(10_000) { ui.onAllNodesWithText("Feed: Fictional leaf feed").fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun newPotDraftSurvivesAColdStartAndOnlyExplicitAddSavesIt() {
        val application = app
        save(batch())
        save(RawRecord.read(main, "plants", """{"id":"fa240000-0000-4000-8000-000000000033","nickname":"Fictional host"}"""))
        var handle = SavedStateHandle()
        val restart = Restart(ui)
        val prepare: (ViewModelStoreOwner) -> Unit = { owner ->
            val factory = viewModelFactory { initializer { PropagationActionsViewModel(application, handle) } }
            ViewModelProvider(owner, factory)[propagationActionsViewModelKey(main), PropagationActionsViewModel::class.java]
        }
        restart.show(prepare) {
            StiklingApp(application.account, TodayUi.Loading, SyncStatus(active = ActiveRecords()), refresh = {},
                collection = CollectionView(), plants = { _, _ -> }, onStartRound = {}, systemColours = false,
                systemColoursAvailable = false, onSystemColoursChanged = {})
        }
        ui.onNodeWithText("Propagate").performClick()
        waitFor("Basil")
        ui.onNodeWithText("Basil").performClick()
        waitFor("Rooting?")
        ui.onNodeWithText("Rooting?").performClick() // in the dock, which does not scroll
        waitFor("How far along")
        press("Pot up")
        waitFor("How they are potted")
        press("In with a plant you have")
        val picker = hasContentDescription("Which plant's pot:", substring = true) and hasClickAction()
        ui.onNode(picker).performScrollTo().performClick()
        ui.onNode(hasText("Fictional host") and hasClickAction()).performClick()
        ui.onNode(picker).performScrollTo().performClick()
        ui.onNode(hasText("Pick a plant") and hasClickAction()).performClick()
        ui.onNode(hasText("Pot up") and hasClickAction()).assertIsNotEnabled()
        press("Each in its own pot")
        press("+ New pot")
        val name = hasSetTextAction() and hasText("Pot name")
        val size = hasSetTextAction() and hasText("Across the top, outside (cm)")
        ui.onNode(name).performScrollTo().performTextReplacement("Fictional clay cup")
        ui.onNode(size).performScrollTo().performTextReplacement("invalid")
        press("In with a plant you have")
        waitFor(app.getString(R.string.cutting_discard_pot))
        ui.onNode(hasText("Keep editing") and hasClickAction()).performClick() // a dialog, which does not scroll
        ui.onNode(name).assertTextContains("Fictional clay cup")
        ui.onNode(hasText("Add pot") and hasClickAction()).assertIsNotEnabled()
        val saved = ui.runOnIdle { handle.savedStateProvider().saveState() }
        restart.stop()
        handle = SavedStateHandle.createHandle(saved, null)
        restart.start(prepare)
        waitFor("Fictional clay cup")
        ui.onNode(size).performScrollTo().assertTextContains("invalid").performTextReplacement("7,5")
        assertTrue(list("pots").isEmpty())
        press("Add pot")
        waitFor("Fictional clay cup, 7.5 cm")
        val pot = list("pots").single()
        assertEquals("Fictional clay cup", text(pot["name"]))
        assertEquals("7.5", text(pot["topCm"]))
        assertEquals("Fictional host", text(list("plants").single()["nickname"]))
        assertEquals("Started", text(list("propagations").single()["stage"]))
        press("+ New pot"); ui.onNode(name).performScrollTo().performTextReplacement("Do not create this")
        press("In with a plant you have"); waitFor(app.getString(R.string.cutting_discard_pot))
        ui.onNode(hasText(app.getString(R.string.cutting_discard)) and hasClickAction()).performClick()
        ui.onNode(picker).performScrollTo().performClick()
        ui.onNode(hasText("Fictional host") and hasClickAction()).performClick()
        // A was picked in the own-pot branch; B must still be a valid host when sync removes A.
        save(RawRecord.read(main, "pots", JsonObject(pot + ("deletedAt" to JsonPrimitive("2026-12-31T00:00:00Z"))).toString()))
        press("Pot up")
        ui.waitUntil(10_000) { list("plants").size == 2 }
        val child = list("plants").single { text(it["fromPropagationId"]) == id }
        assertEquals("fa240000-0000-4000-8000-000000000033", text(child["pottedWithPlantId"]))
        assertNull(text(child["innerPotId"]))
        assertEquals(1, list("pots").size)
    }

    @Test
    fun thePropagateTabSurvivesAColdStartWhileTheCollectionIsLoading() {
        val application = app
        save(batch())
        var active by mutableStateOf<ActiveRecords?>(ActiveRecords())
        val restart = Restart(ui)
        restart.show {
            StiklingApp(application.account, TodayUi.Loading, SyncStatus(active = active), refresh = {},
                collection = CollectionView(), plants = { _, _ -> }, onStartRound = {}, systemColours = false,
                systemColoursAvailable = false, onSystemColoursChanged = {})
        }
        ui.onNodeWithText("Propagate").performClick()
        waitFor("Basil")
        ui.onNodeWithText("Basil").performClick()
        waitFor("Care")
        restart.stop()
        active = null
        restart.start()
        ui.waitForIdle()
        ui.runOnIdle { active = ActiveRecords() }
        waitFor("Care")
    }

    @Test
    fun aRestoredDraftCanBeKeptOrDiscardedBeforeTheProfileIsDrawn() = restoreDraft(false)

    @Test
    fun backAsksAboutAnUndrawnDraft() = restoreDraft(true)

    @Test
    fun aDeletedBatchLeavesTheDraftAvailableToCopy() = restoreDraft(false, deleted = true)

    @Test
    fun aDraftCoveredByTodayCanBeOpenedAgain() = restoreDraft(false, today = true)

    @Test
    fun aCoveredDraftCanBeOpenedAfterVisitingPlants() = restoreDraft(false, today = true, plants = true)

    @Test
    fun aDeletedBatchKeepsMeasurementsAvailableToCopy() = restoreDraft(false, deleted = true, measure = true)

    private fun restoreDraft(back: Boolean, deleted: Boolean = false, today: Boolean = false, measure: Boolean = false, plants: Boolean = false) {
        val application = app
        save(batch())
        save(entry())
        var active by mutableStateOf<ActiveRecords?>(ActiveRecords())
        val restart = Restart(ui)
        var handle = SavedStateHandle()
        val prepare: (ViewModelStoreOwner) -> Unit = { owner ->
            val factory = viewModelFactory { initializer { PropagationActionsViewModel(application, handle) } }
            ViewModelProvider(owner, factory)[propagationActionsViewModelKey(main), PropagationActionsViewModel::class.java]
        }
        restart.show(prepare) {
            StiklingApp(application.account, TodayUi.Loading, SyncStatus(active = active), refresh = {},
                collection = CollectionView(), plants = { _, _ -> }, onStartRound = {}, systemColours = false,
                systemColoursAvailable = false, onSystemColoursChanged = {})
        }
        ui.onNodeWithText("Propagate").performClick()
        waitFor("Basil")
        ui.onNodeWithText("Basil").performClick()
        waitFor("Care")
        entryMenu("Correct entry")
        ui.waitUntil(10_000) { ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasSetTextAction()).performTextReplacement("Two roots")
        if (measure) {
            press("Measure")
            ui.onNode(hasSetTextAction() and hasText("Height (cm)")).performScrollTo().performTextInput("12.5")
        }
        if (today) {
            val saved = ui.runOnIdle { handle.savedStateProvider().saveState() }
            restart.stop()
            restart.returnToToday()
            handle = SavedStateHandle.createHandle(saved, null)
            restart.start(prepare)
            if (plants) ui.onNodeWithText("Plants").performClick()
            ui.onNodeWithText("Propagate").performClick()
            waitFor("Two roots")
            return
        }
        fun restartWhileLoading() {
            val saved = ui.runOnIdle { handle.savedStateProvider().saveState() }
            restart.stop()
            handle = SavedStateHandle.createHandle(saved, null)
            active = null
            restart.start(prepare)
            ui.waitForIdle()
            if (back) ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            else ui.onNodeWithText("Today").performClick()
            waitFor("Leave without saving?")
        }
        restartWhileLoading()
        ui.onNodeWithText("Keep editing").performClick()
        if (deleted) save(batch(""","deletedAt":"2026-03-06T12:00:00Z""""))
        ui.runOnIdle { active = ActiveRecords() }
        if (deleted) {
            waitFor("doesn't exist or was deleted")
            ui.onNodeWithText("Two roots").assertExists()
            if (measure) ui.onNodeWithText("12.5", substring = true).assertExists()
            ui.onAllNodes(hasText("Save") and isEnabled()).assertCountEquals(0)
            return
        }
        waitFor("Two roots")
        restartWhileLoading()
        ui.onNodeWithText("Leave").performClick()
        ui.runOnIdle { active = ActiveRecords() }
        ui.onNodeWithText("Propagate").performClick()
        waitFor("Basil")
        ui.onNodeWithText("Basil").performClick()
        waitFor("Care")
        ui.onNodeWithText("Two roots").assertDoesNotExist()
        assertEquals("Roots showing", text(list("timeline").single()["text"]))
    }

    @Test
    fun aPendingDraftSurvivesAnEmptyListBeforeTheAccountLoads() {
        val application = app
        save(batch())
        save(entry())
        val restart = Restart(ui)
        var handle = SavedStateHandle()
        val prepare: (ViewModelStoreOwner) -> Unit = { owner ->
            val factory = viewModelFactory { initializer { PropagationActionsViewModel(application, handle) } }
            ViewModelProvider(owner, factory)[propagationActionsViewModelKey(main), PropagationActionsViewModel::class.java]
        }
        restart.show(prepare) {
            OpenPages(application, CollectionView(), listOf("propagation:$id"), R.string.back) {}
        }
        waitFor("Care")
        entryMenu("Correct entry")
        ui.waitUntil(10_000) { ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasSetTextAction()).performTextReplacement("Two roots")
        val saved = ui.runOnIdle { handle.savedStateProvider().saveState() }
        restart.stop()
        handle = SavedStateHandle.createHandle(saved, null)
        save(batch(""","deletedAt":"2026-03-06T12:00:00Z""""))
        val status = application.testStatus()
        val before = status.value
        status.value = before.copy(active = null)
        restart.start(prepare)
        waitFor("doesn't exist or was deleted")
        ui.waitForIdle()
        ui.runOnIdle { status.value = before }
        waitFor("Two roots")
        ui.onAllNodes(hasText("Save") and isEnabled()).assertCountEquals(0)
    }

    @Test
    fun onlyTheSamePersonCanCopyADraftAfterLosingWriteAccess() {
        val application = app
        openProfile()
        val status = application.testStatus()
        val editor = ActiveRecords(Login(id), id, entryId, CollectionRole.Editor)
        val handle = SavedStateHandle()
        ui.runOnIdle {
            application.collectionView.value = CollectionView(editor.space)
            status.value = SyncStatus(active = editor)
            val model = PropagationActionsViewModel(application, handle)
            model.open(SheetKind.Correct, id, editor.space, entryId)
            model.sheet!!.correct.text = "Private draft"
        }
        val saved = ui.runOnIdle { handle.savedStateProvider().saveState() }
        val restored = ui.runOnIdle {
            status.value = SyncStatus(active = editor.copy(personId = entryId, login = Login(entryId)))
            PropagationActionsViewModel(application, SavedStateHandle.createHandle(saved, null))
        }
        ui.runOnIdle {
            assertNull(restored.sheet)
            status.value = SyncStatus(active = editor.copy(role = CollectionRole.Viewer))
        }
        ui.runOnIdle {
            assertEquals("Private draft", restored.sheet?.correct?.text)
            assertEquals(ActionError.Refused, restored.sheet?.error)
            assertNull(restored.sheet?.session)
        }
    }

    @Test
    fun theHistoryPreviewIsNotEditableUntilTheSourceIsRead() {
        save(entry())
        openProfile()
        val application = app
        val preview = runBlocking {
            PropagationLoader(application.records.open(), main, TimeZone.UTC)
                .entry(id, entryId, false, null, CollectionRole.Editor)!!
        }
        val model = ui.runOnIdle {
            val model = PropagationActionsViewModel(application)
            runBlocking {
                application.records.open().withPullLock {
                    model.open(SheetKind.Correct, id, main, entryId, preview.copy(text = "Old preview"))
                    assertNull(model.sheet!!.openedEntry)
                    assertNull(model.sheet!!.entry)
                }
            }
            model
        }
        ui.waitUntil(10_000) {
            ui.onAllNodes(isRoot()).fetchSemanticsNodes()
            model.sheet?.openedEntry != null
        }
        ui.runOnIdle { assertEquals("Roots showing", model.sheet!!.entry!!.text) }
    }

    @Test
    fun aHelperCanCopyADraftAfterTheLiveEntryChangesCreator() {
        val application = app
        openProfile()
        val helper = ActiveRecords(Login(id), id, entryId, CollectionRole.Helper)
        fun ownedBy(person: String) = RawRecord.read(helper.space, "timeline", entry(""","createdBy":"$person"""").json)
        save(RawRecord.read(helper.space, "propagations", batch().json))
        save(ownedBy(id))
        val model = ui.runOnIdle {
            application.collectionView.value = CollectionView(helper.space)
            application.testStatus().value = SyncStatus(active = helper)
            PropagationActionsViewModel(application).also { it.open(SheetKind.Correct, id, helper.space, entryId) }
        }
        ui.waitUntil(10_000) {
            ui.onAllNodes(isRoot()).fetchSemanticsNodes()
            model.sheet?.entry != null
        }
        ui.runOnIdle { model.sheet!!.correct.change(model.sheet!!.entry!!, text = "Private draft") }
        val newer = ownedBy(entryId)
        save(newer)
        ui.runOnIdle { model.reload() }
        ui.waitUntil(10_000) {
            ui.onAllNodes(isRoot()).fetchSemanticsNodes()
            model.sheet?.entry == null
        }
        ui.runOnIdle {
            assertEquals("Private draft", model.sheet?.correct?.text)
            assertEquals(ActionError.Refused, model.sheet?.error)
            model.correctEntry()
            assertFalse(model.busy)
        }
        assertEquals(newer.json, runBlocking { application.records.open().find(newer.key)!!.json })
    }

    @Test
    fun aCreatorChangeRefusesTheCorrectionAndKeepsTheDraft() {
        save(entry())
        openProfile()
        val application = app
        val model = ui.runOnIdle { PropagationActionsViewModel(application) }
        ui.runOnIdle { model.open(SheetKind.Correct, id, main, entryId) }
        ui.waitUntil(10_000) {
            ui.onAllNodes(isRoot()).fetchSemanticsNodes()
            model.sheet?.data != null
        }
        val helper = ActiveRecords(Login(id), id, entryId, CollectionRole.Helper)
        val store = MemoryRecordStore()
        runBlocking {
            store.saveLocal(listOf(RawRecord.read(helper.space, "propagations", batch().json),
                RawRecord.read(helper.space, "timeline", entry(""","createdBy":"$id"""").json)))
        }
        val session = PropagationSession(store, helper, model.clock, TimeZone.UTC, "en", { true }, { fail("Unexpected write") })
        val opened = runBlocking { session.openedEntry(id, entryId)!! }
        val tombstone = RawRecord.read(helper.space, "timeline",
            """{"id":"$entryId","createdBy":"$entryId","deletedAt":"2026-03-07T12:00:00Z"}""")
        runBlocking { store.saveLocal(listOf(tombstone)) }
        ui.runOnIdle {
            val sheet = model.sheet!!
            sheet.session = session
            sheet.openedEntry = opened
            sheet.correct.change(opened.entry, text = "Keep this")
            model.correctEntry()
        }
        ui.waitUntil(10_000) {
            ui.onAllNodes(isRoot()).fetchSemanticsNodes()
            !model.busy
        }
        assertEquals(ActionError.Refused, model.sheet!!.error)
        assertEquals("Keep this", model.sheet!!.correct.text)
        assertEquals(tombstone.json, runBlocking { store.find(tombstone.key)!!.json })
    }

    @Test
    fun aNewPropagationNoteWithMeasurementsCannotBePartlySavedAsAHelper() {
        val application = app
        openProfile()
        val status = application.testStatus()
        val editor = ActiveRecords(Login(id), id, entryId, CollectionRole.Editor)
        val handle = SavedStateHandle()
        ui.runOnIdle {
            application.collectionView.value = CollectionView(editor.space)
            status.value = SyncStatus(active = editor)
            val model = PropagationActionsViewModel(application, handle)
            model.open(SheetKind.Note, id, editor.space)
            model.sheet!!.note.measure = MeasureDraft(typed = mapOf("Height" to "12.5"))
        }
        val saved = ui.runOnIdle { handle.savedStateProvider().saveState() }
        val restored = ui.runOnIdle {
            status.value = SyncStatus(active = editor.copy(role = CollectionRole.Helper))
            PropagationActionsViewModel(application, SavedStateHandle.createHandle(saved, null))
        }
        ui.runOnIdle {
            assertEquals("12.5", restored.sheet!!.note.measure.typed["Height"])
            assertTrue(restored.sheet!!.readOnly)
        }
    }

    @Test
    fun aRestoredBatchLetsTheCorrectionSaveAgain() {
        openProfile()
        save(entry())
        val application = app
        val model = ui.runOnIdle { PropagationActionsViewModel(application, SavedStateHandle()) }
        fun waitUntil(ready: () -> Boolean) = ui.waitUntil(10_000) {
            ui.onAllNodes(isRoot()).fetchSemanticsNodes()
            ready()
        }
        ui.runOnIdle { model.open(SheetKind.Correct, id, main, entryId) }
        waitUntil { model.sheet?.entry != null }
        ui.runOnIdle { model.sheet!!.run { correct.change(entry!!, text = "Two roots") } }
        save(batch(""","deletedAt":"2026-03-06T12:00:00Z""""))
        ui.runOnIdle { model.reload() }
        waitUntil { model.sheet?.error == ActionError.Gone }
        save(batch())
        ui.runOnIdle { model.reload() }
        waitUntil { model.sheet?.data != null }
        ui.runOnIdle {
            assertNull(model.sheet!!.error)
            model.correctEntry()
        }
        waitUntil { model.sheet == null }
        assertEquals("Two roots", text(list("timeline").single()["text"]))
    }

    @Test
    fun aShortCorrectionCanStillBeCopiedWhenTheLargeOriginalDoesNotFit() {
        openProfile()
        save(RawRecord.read(main, "timeline", entry().json.replace("Roots showing", "x".repeat(40_000))))
        val handle = SavedStateHandle()
        val application = app
        val first = ui.runOnIdle { PropagationActionsViewModel(application, handle) }
        ui.runOnIdle { first.open(SheetKind.Correct, id, main, entryId) }
        ui.waitUntil(10_000) {
            ui.onAllNodes(isRoot()).fetchSemanticsNodes()
            first.sheet?.entry != null
        }
        val saved = ui.runOnIdle {
            val sheet = first.sheet!!
            sheet.correct.change(sheet.entry!!, text = "Short correction")
            val folder = SheetCopy.folder(application.noBackupFilesDir, sheet.owner.person)
            val blocked = java.io.File(folder, "${sheet.copy!!.token}.draft")
            assertTrue(blocked.mkdirs())
            try {
                handle.savedStateProvider().saveState()
            } finally {
                blocked.delete()
            }
        }
        val restored = ui.runOnIdle {
            PropagationActionsViewModel(application, SavedStateHandle.createHandle(saved, null))
        }
        ui.runOnIdle {
            assertEquals("Short correction", restored.sheet!!.correct.text)
            assertTrue(restored.sheet!!.readOnly)
            assertNull(restored.sheet!!.session)
        }
    }

    @Test
    fun aNewModelRecoversTheCorrectionAfterSyncStrippedTheEntry() {
        val history = "unknown field"
        val original = "x".repeat(300_000)
        val typed = original + "!"
        openProfile()
        val raw = entry(""","future":"$history"""")
        save(RawRecord.read(main, "timeline", raw.json.replace("Roots showing", original)))
        val handle = SavedStateHandle()
        val application = app
        fun waitForModel(ready: () -> Boolean) = ui.waitUntil(10_000) {
            ui.onAllNodes(isRoot()).fetchSemanticsNodes()
            ready()
        }
        val first = ui.runOnIdle { PropagationActionsViewModel(application, handle) }
        ui.runOnIdle { first.open(SheetKind.Correct, id, main, entryId) }
        waitForModel { first.sheet?.data != null }
        ui.runOnIdle {
            val sheet = first.sheet!!
            sheet.correct.change(sheet.entry!!, text = typed)
        }
        val saved = ui.runOnIdle { handle.savedStateProvider().saveState() }
        val parcel = android.os.Parcel.obtain()
        try {
            parcel.writeBundle(saved)
            assertTrue(parcel.dataSize() < 4096)
        } finally {
            parcel.recycle()
        }
        val reloaded = SavedStateHandle.createHandle(saved, null)
        assertTrue(reloaded.get<android.os.Bundle>("openNote")!!.getString("note")!!.startsWith("@"))
        runBlocking {
            app.records.open().deletedElsewhere(mapOf("timeline" to entryId), by = id, at = Instant.parse("2026-03-07T12:00:00Z"))
        }
        val second = ui.runOnIdle { PropagationActionsViewModel(application, reloaded) }
        waitForModel { second.sheet?.data != null }
        ui.runOnIdle {
            assertEquals(typed, second.sheet!!.correct.text)
            assertEquals(original, second.sheet!!.entry!!.text)
            assertEquals(original, second.sheet!!.correct.shown.text)
            second.correctEntry()
        }
        waitForModel { second.sheet?.question?.question == EditQuestion.Deleted && !second.busy }
        assertNotNull(text(list("timeline").single()["deletedAt"]))
        ui.runOnIdle {
            second.sheet!!.question.bringBack()
            second.correctEntry()
        }
        waitForModel { second.sheet == null }
        val restored = list("timeline").single()
        assertEquals(typed, text(restored["text"]))
        assertEquals(history, text(restored["future"]))
    }

    @Test
    fun anEntryIsCorrectedAndWhatWasTypedSurvivesTurningThePhone() {
        openCorrection()
        ui.onNode(hasSetTextAction()).assertTextContains("Roots showing").performTextReplacement("Two roots")
        ui.activityRule.scenario.recreate()
        waitFor("Two roots")
        waitToSave()
        // A sync elsewhere gives it another day in the meantime, which the correction of its text keeps
        save(entry(on = "2026-03-06"))
        pressSave()
        ui.waitUntil(10_000) { text(list("timeline").single()["text"]) == "Two roots" }
        assertTrue(text(list("timeline").single()["occurredAt"])!!.startsWith("2026-03-06"))
        ui.waitUntil(10_000) { ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isEmpty() }
        waitFor("Two roots")
    }

    @Test
    fun anEntryChangedElsewhereWhileItIsCorrectedIsAskedAbout() {
        openCorrection()
        ui.onNode(hasSetTextAction()).performTextReplacement("Two roots")
        waitToSave()
        save(RawRecord.read(main, "timeline", entry().json.replace("Roots showing", "Three roots")))
        pressSave()
        waitFor("There is a newer version")
        assertEquals("Three roots", text(list("timeline").single()["text"]))
        press("What you typed")
        pressSave()
        ui.waitUntil(10_000) { text(list("timeline").single()["text"]) == "Two roots" }
        ui.waitUntil(10_000) { ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun aMeasurementRemovedElsewhereIsOfferedWhenTheTextWasCleared() {
        fun height(more: String = "") = RawRecord.read(main, "measurements",
            """{"id":"abcdef00-1234-4567-89ab-000000000071","entryId":"$entryId","subjectType":"Propagation","subjectId":"$id","kind":"Height",
                "value":10,"measuredAt":"2026-03-05T12:00:00Z","updatedAt":"2026-03-05T12:00:00Z"$more}""")
        save(height())
        openCorrection()
        ui.onNode(hasSetTextAction() and hasText("Roots showing")).performTextReplacement("")
        waitToSave()
        save(height(""","deletedAt":"2026-03-07T00:00:00Z""""))
        pressSave()
        waitFor("There is a newer version")
        press("As it was when you opened it")
        waitToSave()
        pressSave()
        ui.waitUntil(10_000) { list("measurements").any { text(it["deletedAt"]) == null } }
        assertEquals("10", text(list("measurements").single { text(it["deletedAt"]) == null }["value"]))
        assertEquals("Measured", text(list("timeline").single()["event"]))
    }

    @Test
    fun aTextThatIsKeptKeepsItsMention() {
        val mention = """{"type":"Plant","id":"$entryId","name":"Moss"}"""
        fun written(text: String, more: String = "") =
            save(RawRecord.read(main, "timeline", entry(more).json.replace("Roots showing", text)))
        written("Roots by @Moss", ""","mentions":[$mention]""")
        openProfile()
        entryMenu("Correct entry")
        ui.waitUntil(10_000) { ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasSetTextAction()).performTextReplacement("Two roots by @Moss")
        waitToSave()
        written("Roots")
        pressSave()
        waitFor("There is a newer version")
        press("What you typed")
        pressSave()
        ui.waitUntil(10_000) { text(list("timeline").single()["text"]) == "Two roots by @Moss" }
        assertEquals(Json.parseToJsonElement("[$mention]"), list("timeline").single()["mentions"])
    }

    @Test
    fun anEntryDeletedElsewhereWhileItIsCorrectedComesBackOnlyWhenAskedTo() {
        openCorrection()
        ui.onNode(hasSetTextAction()).performTextReplacement("Two roots")
        waitToSave()
        save(entry(""","deletedAt":"2026-03-07T00:00:00Z""""))
        pressSave()
        waitFor("This was deleted somewhere else")
        val stored = list("timeline").single()
        assertEquals("Roots showing", text(stored["text"]))
        assertEquals("2026-03-07T00:00:00Z", text(stored["deletedAt"]))
        press("Undo the deletion and save")
        ui.waitUntil(10_000) { text(list("timeline").single()["deletedAt"]) == null }
        assertEquals("Two roots", text(list("timeline").single()["text"]))
    }

    @Test
    fun aCorrectionThatCanNotBeSavedKeepsWhatWasTyped() {
        openCorrection()
        ui.onNode(hasSetTextAction()).performTextReplacement("Two roots")
        waitToSave()
        runBlocking { app.records.close() }
        pressSave()
        waitFor("What you wrote is still here")
        ui.onNode(hasSetTextAction()).assertTextContains("Two roots")
    }

    @Test
    fun deletingAnEntryFirstSaysThatTheFirstRootGoesWithIt() {
        // Linked to a plant, so it is more than a quiet line and can be deleted, though not corrected
        save(entry(
            ""","lines":[{"key":"FirstRootOnDay","args":[{"number":4}]}],"relatedId":"$entryId","relatedType":"Plant"""",
            kind = "Change",
        ))
        openProfile(batch(""","firstRootOn":"2026-03-05""""))
        entryMenu("Delete entry")
        waitFor("The first root date goes too.")
        ui.onNodeWithText("Correct entry").assertDoesNotExist()
        ui.activityRule.scenario.recreate()
        waitFor("The first root date goes too.")
        ui.onNodeWithText("Delete").performClick()
        ui.waitUntil(10_000) { text(list("timeline").single()["deletedAt"]) != null }
        assertNull(text(list("propagations").single()["firstRootOn"]))
        ui.waitUntil(10_000) {
            ui.onAllNodesWithText("The first root date goes too.", substring = true).fetchSemanticsNodes().isEmpty()
        }
    }
}

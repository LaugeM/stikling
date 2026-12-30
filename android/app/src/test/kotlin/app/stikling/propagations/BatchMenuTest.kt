package app.stikling.propagations

import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.account.Login
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.plants.OpenPages
import app.stikling.plants.SaveProblem
import app.stikling.pressBackInSheet
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.TodayRecords
import app.stikling.today.TodayRecords.day
import app.stikling.today.TodayRecords.id
import java.io.IOException
import kotlin.time.Clock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The menu on a propagation's page, its sheets and what it marks. Today is 17 December 2026, except in the tests of the whole app. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BatchMenuTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private val memory = MemoryRecordStore()
    private var broken = false
    /** Holds a save back until it is completed. */
    private var held: CompletableDeferred<Unit>? = null
    private var saves = 0
    /** The page is there and the propagation isn't in the list. */
    private var missing by mutableStateOf(false)
    private val store = object : RecordStore by memory {
        override suspend fun saveLocal(records: List<RawRecord>) {
            held?.await()
            if (broken) throw IOException("The disk is full.")
            saves++
            memory.saveLocal(records)
        }
    }
    private var active by mutableStateOf(ActiveRecords())
    private lateinit var model: BatchMenuViewModel
    private var left = 0
    private var revision by mutableLongStateOf(0)

    @After
    fun closeStore() = runBlocking { app.records.close() }

    private fun record(more: String = "") = RawRecord.read(active.space, "propagations",
        """{"id":"${id(1)}","nickname":"Basil","type":"Cutting","medium":"Water","stage":"Started","initialCount":3,"startedOn":"2026-03-01","future":{"kept":true}$more}""")

    private fun put(more: String = "") = runBlocking { memory.saveLocal(listOf(record(more))) }

    /** The menu and the marks of one propagation, with the real rules behind them. */
    private fun show(more: String = "") {
        // Nothing can be saved before the app knows whose collection it is
        awaitState { app.sync.state.value.active != null }
        put(more)
        model = BatchMenuViewModel(app, id(1), active, object : Clock { override fun now() = TodayRecords.now }) { store }
        ui.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    val doing = rememberBatchDoing(model, active, revision) { left++ }
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        BatchMenuButton(doing)
                        if (doing.hasMarks) BatchMarks(doing)
                        BatchStatusLine(doing)
                        if (missing) BatchMissing(doing)
                    }
                    BatchMenuSheets(doing)
                }
            }
        }
        awaitState { model.state.value.reading != BatchReading.Loading }
    }

    /** What was read is only known once the main thread has run. */
    private fun awaitState(isSo: () -> Boolean) = ui.waitUntil(10_000) {
        ui.waitForIdle()
        isSo()
    }

    private fun batch() = runBlocking { memory.list(active.space, "propagations") }.single().data
    private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
    private fun await(what: SemanticsMatcher) = ui.waitUntil(15_000) { ui.onAllNodes(what).fetchSemanticsNodes().isNotEmpty() }
    private fun says(text: String) = await(hasText(text, substring = true))
    private fun gone(text: String) = ui.waitUntil(15_000) { ui.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty() }
    private fun tappable(text: String) = ui.onNode(hasText(text) and hasClickAction())
    private fun tap(text: String) {
        await(hasText(text) and hasClickAction())
        tappable(text).performScrollTo().performClick()
        ui.waitForIdle()
    }
    /** The button at the bottom of a sheet, which doesn't scroll. */
    private fun save(text: String = "Save") {
        tappable(text).performClick()
        ui.waitForIdle()
    }
    private fun menu(row: String) {
        ui.waitForIdle()
        ui.onNodeWithContentDescription("More for this propagation").performClick()
        tap(row)
    }

    @Test
    fun aFlagIsRaisedChangedAndDone() {
        show()
        menu("Flag it")
        tappable("Flag it").assertIsNotEnabled()
        tap("Ready to pot up")
        save("Flag it")
        says("It's saved.")
        says("Needs attention")
        assertEquals("Ready to pot up", batch()["attention"]!!.jsonObject.text("reason"))
        assertEquals("${day(0)}", batch()["attention"]!!.jsonObject.text("since"))
        assertEquals("""{"kept":true}""", batch()["future"].toString())

        tap("Change")
        tap("Later")
        save()
        says("from January 2027")
        assertEquals("2027-01", batch()["attentionLater"]!!.jsonObject.text("from"))
        tap("Remove")
        gone("Ready to pot up")
        assertEquals(JsonNull, batch()["attention"])
    }

    @Test
    fun itIsJudgedOfferedAndRested() {
        show()
        menu("Keep or pass")
        tap("Keep")
        tap("4")
        save()
        says("Kept · 4 of 5")
        assertEquals("Keep", batch().text("verdict"))

        menu("For swap")
        ui.onNode(hasSetTextAction()).assertTextContains("0").performTextReplacement("4")
        says("Write a number from 0 to 3.")
        tappable("Save").assertIsNotEnabled()
        ui.onNode(hasSetTextAction()).performTextReplacement("2")
        save()
        says("For swap · 2 offered")
        assertEquals("2", batch().text("spareCount"))

        menu("Dormant")
        save("Mark as dormant")
        says("Dormant · Since today")
        assertEquals("${day(0)}", batch().text("dormantSince"))
        menu("It's woken up")
        gone("Dormant · Since today")
        assertNull(batch().text("dormantSince"))
    }

    @Test
    fun whatAnotherDeviceWroteIsShownBeforeItIsReplaced() {
        show(""","attention":{"reason":"Look closer","since":"${day(-3)}"}""")
        tap("Change")
        ui.onNode(hasSetTextAction()).performTextReplacement("New roots")
        put(""","attention":{"reason":"Spots on a leaf","since":"${day(-3)}"}""")
        save()
        says("It now says: Spots on a leaf. If you save, yours replaces it.")
        says("because the propagation has changed")
        assertEquals("Spots on a leaf", batch()["attention"]!!.jsonObject.text("reason"))
        ui.onNode(hasSetTextAction()).assertTextContains("New roots")
        save()
        says("It's saved.")
        assertEquals("New roots", batch()["attention"]!!.jsonObject.text("reason"))
    }

    /** The save is refused before the screen has drawn that it was under way. */
    private fun saveRefusedAtOnce() {
        // What was typed has to reach the button first
        ui.waitForIdle()
        ui.mainClock.autoAdvance = false
        tappable("Save").performSemanticsAction(SemanticsActions.OnClick)
        ui.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            !model.state.value.busy
        }
        assertEquals(SaveProblem.BatchChanged, model.state.value.problem)
        ui.mainClock.autoAdvance = true
        ui.waitForIdle()
    }

    @Test
    fun twoChangesFromElsewhereInARowAreShownAndCanBeReplaced() {
        fun flag(reason: String) = ""","attention":{"reason":"$reason","since":"${day(-3)}"}"""
        show(flag("Look closer"))
        tap("Change")
        ui.onNode(hasSetTextAction()).performTextReplacement("New roots")
        for (reason in listOf("Spots on a leaf", "Dry moss")) {
            put(flag(reason))
            saveRefusedAtOnce()
            says("It now says: $reason. If you save, yours replaces it.")
        }
        save()
        says("It's saved.")
        assertEquals("New roots", batch()["attention"]!!.jsonObject.text("reason"))
    }

    @Test
    fun aNumberFromElsewhereIsShownBeforeItIsReplaced() {
        show()
        menu("For swap")
        ui.onNode(hasSetTextAction()).performTextReplacement("2")
        put(""","spareCount":1""")
        save()
        says("It now says: 1 offered.")
        says("because the propagation has changed")
        assertEquals("1", batch().text("spareCount"))
        ui.onNode(hasSetTextAction()).assertTextContains("2")
        save()
        says("It's saved.")
        assertEquals("2", batch().text("spareCount"))
    }

    @Test
    fun fewerThanWereTypedForSwapSaysHowManyAreLeft() {
        show()
        menu("For swap")
        ui.onNode(hasSetTextAction()).performTextReplacement("2")
        put(""","failedCount":2""")
        save()
        says("There is 1 left now.")
        ui.onNodeWithText("It now says", substring = true).assertDoesNotExist()
        tappable("Save").assertIsNotEnabled()
        ui.onNode(hasSetTextAction()).performTextReplacement("1")
        save()
        says("It's saved.")
        assertEquals("1", batch().text("spareCount"))
    }

    @Test
    fun aRatingPickedHereIsSavedWithTheReasonOnTheSheet() {
        show(""","verdict":"Keep","verdictReason":"Dark leaves","verdictRating":4""")
        menu("Keep or pass")
        tap("5")
        put(""","verdict":"Keep","verdictReason":"Weak roots","verdictRating":2""")
        save()
        says("It now says: Kept · 2 of 5")
        assertEquals("2", batch().text("verdictRating"))
        save()
        says("It's saved.")
        assertEquals(listOf("Dark leaves", "5"), listOf("verdictReason", "verdictRating").map { batch().text(it) })
    }

    @Test
    fun whatAnotherDeviceRemovedIsSaidBeforeItIsPutBack() {
        show(""","attention":{"reason":"Look closer","since":"${day(-3)}"}""")
        menu("Change the flag")
        ui.onNode(hasSetTextAction()).performTextReplacement("New roots")
        put()
        save()
        says("Another device has removed it in the meantime.")
        assertNull(batch()["attention"])
        save("Flag it")
        says("It's saved.")
        assertEquals("New roots", batch()["attention"]!!.jsonObject.text("reason"))
    }

    @Test
    fun aMonthFromElsewhereIsShownBeforeTheFlagStopsWaiting() {
        fun flag(from: String) = ""","attention":{"reason":"Look closer","since":"${day(-3)}"},"attentionLater":{"flagSince":"${day(-3)}","from":"$from"}"""
        show(flag("2027-01"))
        menu("Change the flag")
        tap("Now")
        put(flag("2027-03"))
        save()
        says("It now says: Look closer, from March 2027.")
        assertEquals("2027-03", batch()["attentionLater"]!!.jsonObject.text("from"))
        save()
        says("It's saved.")
        assertNull(batch()["attentionLater"] as? JsonObject)
    }

    @Test
    fun aRestFromElsewhereIsShownAndCanBeReplaced() {
        show()
        menu("Dormant")
        put(""","dormantSince":"${day(-4)}"""")
        save("Mark as dormant")
        says("It now says: Dormant · Since")
        assertEquals("${day(-4)}", batch().text("dormantSince"))
        save("Mark as dormant")
        says("It's saved.")
        assertEquals("${day(0)}", batch().text("dormantSince"))
    }

    @Test
    fun doneOnAFlagThatWasRewordedElsewhereLeavesIt() {
        show(""","attention":{"reason":"Look closer","since":"${day(-3)}"}""")
        put(""","attention":{"reason":"Spots on a leaf","since":"${day(-3)}"}""")
        tap("Done")
        says("because the propagation has changed")
        says("Spots on a leaf")
        assertEquals("Spots on a leaf", batch()["attention"]!!.jsonObject.text("reason"))
    }

    @Test
    fun twoTapsOnDeleteDeleteItOnce() {
        show()
        menu("Delete propagation")
        await(hasText("Delete the propagation?"))
        ui.onNodeWithText("Delete").performSemanticsAction(SemanticsActions.OnClick) {
            it()
            it()
        }
        awaitState { left == 1 }
        gone("Delete the propagation?")
        assertEquals(1, saves)
        assertNotNull(batch().text("deletedAt"))
        ui.onNodeWithText("That propagation doesn't exist or was deleted.").assertDoesNotExist()
    }

    @Test
    fun aDeleteThatFailedIsSaidAndTheQuestionStays() {
        show()
        menu("Delete propagation")
        await(hasText("Delete the propagation?"))
        broken = true
        ui.onNodeWithText("Delete").performClick()
        says("It couldn't be saved. Try again.")
        ui.onNodeWithText("Delete the propagation?").assertExists()
        assertNull(batch().text("deletedAt"))
        assertEquals(0, left)
        broken = false
        ui.onNodeWithText("Delete").performClick()
        awaitState { left == 1 }
        assertNotNull(batch().text("deletedAt"))
    }

    @Test
    fun aPageThatIsAboutToBeLeftDoesNotSayThePropagationIsMissing() {
        val message = "That propagation doesn't exist or was deleted."
        missing = true
        show()
        ui.onNodeWithText(message).assertExists()
        menu("Delete propagation")
        await(hasText("Delete the propagation?"))
        val hold = CompletableDeferred<Unit>()
        held = hold
        ui.onNodeWithText("Delete").performClick()
        ui.waitForIdle()
        ui.onNodeWithText(message).assertDoesNotExist()
        assertEquals(0, left)
        hold.complete(Unit)
        awaitState { left == 1 }
        ui.onNodeWithText(message).assertDoesNotExist()
    }

    @Test
    fun aSaveThatFailedIsSaidAndKeepsWhatWasTyped() {
        show()
        menu("Flag it")
        ui.onNode(hasSetTextAction()).performTextInput("Needs a stake")
        broken = true
        save("Flag it")
        says("It couldn't be saved. What you wrote is still here")
        assertNull(batch()["attention"])
        ui.onNode(hasSetTextAction()).assertTextContains("Needs a stake")
        broken = false
        save("Flag it")
        says("It's saved.")
        assertEquals("Needs a stake", batch()["attention"]!!.jsonObject.text("reason"))

        broken = true
        tap("Done")
        says("It couldn't be saved. Try again.")
        ui.onNodeWithText("Needs a stake").assertExists()
    }

    @Test
    fun backAsksBeforeWhatWasTypedIsDropped() {
        show()
        menu("Flag it")
        ui.onNode(hasSetTextAction()).performTextInput("Needs a stake")
        ui.pressBackInSheet()
        ui.onNodeWithText("Leave without saving?").assertExists()
        ui.onNodeWithText("Leave").performClick()
        ui.waitUntil(5_000) { ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isEmpty() }
        assertNull(batch()["attention"])
    }

    @Test
    fun aFinishedOneCanOnlyBeJudgedOrDeleted() {
        show(""","failedCount":3,"stage":"Failed","finishedOn":"${day(-1)}"""")
        ui.onNodeWithContentDescription("More for this propagation").performClick()
        await(hasText("Delete propagation"))
        ui.onNodeWithText("Keep or pass").assertExists()
        for (row in listOf("Flag it", "For swap", "Dormant", "It's woken up")) ui.onNodeWithText(row).assertDoesNotExist()
    }

    @Test
    fun aSheetClosesWhenTheLastOneIsGoneElsewhere() {
        show()
        menu("For swap")
        await(hasSetTextAction())
        put(""","failedCount":3,"stage":"Failed","finishedOn":"${day(0)}"""")
        ui.runOnUiThread { revision++ }
        ui.waitUntil(15_000) { ui.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun theMenuClosesForSomeoneWhoBecomesAHelperOrAViewer() {
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
            active = ActiveRecords(Login(id(900)), id(900), id(901), CollectionRole.Editor)
            show()
            ui.onNodeWithContentDescription("More for this propagation").performClick()
            await(hasText("Delete propagation"))
            ui.runOnUiThread { active = ActiveRecords(Login(id(900)), id(900), id(901), role) }
            gone("Delete propagation")
        }
    }

    /** On a phone on its side with large text, the question scrolls to its [end] and both buttons stay. */
    private fun assertTheQuestionIsReadToTheEnd(end: String) {
        val scrolls = ui.onNode(hasScrollAction() and hasAnyDescendant(hasText(end, substring = true)))
        scrolls.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 100_000f) }
        ui.waitForIdle()
        val box = scrolls.fetchSemanticsNode().boundsInRoot
        val text = ui.onNodeWithText(end, substring = true).fetchSemanticsNode()
        assertTrue(box.height > 0 && text.positionInRoot.y + text.size.height <= box.bottom + 1)
        ui.onNodeWithText("Delete").assertIsDisplayed()
        ui.onNodeWithText("Cancel").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "en-rGB-w907dp-h412dp-land", fontScale = 2.0f)
    fun theQuestionBeforeADeleteCanBeReadToTheEnd() {
        show()
        menu("Delete propagation")
        await(hasText("Delete the propagation?"))
        assertTheQuestionIsReadToTheEnd("You can put it back from Recently removed under More within 30 days.")
    }

    @Test
    fun oneFromANewerVersionIsNotChanged() {
        show(""","type":"SomethingNew"""")
        ui.onNodeWithContentDescription("More for this propagation").performClick()
        says("This version of the app can't change this propagation.")
        ui.onNodeWithText("Delete propagation").assertDoesNotExist()
    }

    @Test
    fun someoneWhoOnlyReadsOrHelpsSeesTheMarksWithoutTheMenu() {
        for (role in listOf(CollectionRole.Viewer, CollectionRole.Helper)) {
            active = ActiveRecords(Login(id(900)), id(900), id(901), role)
            show(""","attention":{"reason":"Look closer","since":"${day(-3)}"},"verdict":"Pass"""")
            says("Look closer")
            ui.onNodeWithText("Passed").assertExists()
            ui.onNodeWithText("Change").assertDoesNotExist()
            ui.onNodeWithText("Done").assertDoesNotExist()
            ui.onNodeWithContentDescription("More for this propagation").assertDoesNotExist()
        }
    }

    @Test
    fun onlyAnAccountIsAskedAboutThePublicPage() {
        show()
        ui.onNodeWithContentDescription("More for this propagation").performClick()
        await(hasText("Delete propagation"))
        ui.onNodeWithText("On your public page").assertDoesNotExist()
        ui.pressBackInSheet()

        active = ActiveRecords(Login(id(900)), id(900), id(901), CollectionRole.Editor)
        show()
        ui.onNodeWithContentDescription("More for this propagation").performClick()
        await(hasText("On your public page"))
        ui.onNode(hasText("On your public page") and isToggleable()).assertIsOn()
    }

    /** The app with its own database, on a phone without an account. */
    private fun openPage(more: String = "") {
        ui.onNodeWithText("Propagate").performClick()
        runBlocking {
            app.records.open().saveLocal(listOf(record(more), RawRecord.read(MainSpaces.collection, "propagations",
                """{"id":"${id(2)}","nickname":"Mint","type":"Cutting","medium":"Water","initialCount":1,"startedOn":"2026-03-01","stage":"Started"}""")))
        }
        app.collectionView.value = CollectionView(revision = 1)
        tap("Basil")
        await(hasContentDescription("More for this propagation"))
    }

    @Test
    fun aSheetKeepsWhatWasTypedWhenThePhoneIsTurned() {
        openPage()
        menu("Flag it")
        ui.onNode(hasSetTextAction()).performTextInput("Needs a stake")
        ui.activityRule.scenario.recreate()
        await(hasSetTextAction() and hasText("Needs a stake"))
        save("Flag it")
        await(hasText("Needs attention"))
        val stored = runBlocking { app.records.open().list(MainSpaces.collection, "propagations") }.first { it.key.id == id(1) }.data
        assertEquals("Needs a stake", stored["attention"]!!.jsonObject.text("reason"))
    }

    @Test
    fun whatAnotherDeviceRemovedIsStillSaidWhenThePhoneIsTurned() {
        openPage(""","attention":{"reason":"Look closer","since":"${day(-3)}"}""")
        menu("Change the flag")
        ui.onNode(hasSetTextAction()).performTextReplacement("New roots")
        runBlocking { app.records.open().saveLocal(listOf(record())) }
        save()
        says("Another device has removed it in the meantime.")
        ui.activityRule.scenario.recreate()
        await(hasSetTextAction() and hasText("New roots"))
        ui.waitForIdle()
        ui.onNodeWithText("Another device has removed it in the meantime.", substring = true).assertExists()
    }

    @Test
    fun aDeletedOneLeavesTheList() {
        openPage()
        menu("Delete propagation")
        says("Delete Basil?")
        ui.onNodeWithText("Cancel").performClick()
        gone("Delete the propagation?")
        menu("Delete propagation")
        await(hasText("Delete the propagation?"))
        ui.onNodeWithText("Delete").performClick()
        await(hasText("Mint"))
        gone("Basil")
        ui.onNodeWithText("That propagation doesn't exist or was deleted.").assertDoesNotExist()
        val stored = runBlocking { app.records.open().list(MainSpaces.collection, "propagations") }.first { it.key.id == id(1) }.data
        assertNotNull(stored.text("deletedAt"))
    }

    @Test
    fun deletingTheOnlyOneFromAPlantsPageGoesBackToThePlant() {
        var pages by mutableStateOf(listOf("plant:${id(3)}", "propagation:${id(1)}"))
        awaitState { app.sync.state.value.active != null }
        runBlocking {
            app.records.open().saveLocal(listOf(record(""","parentPlantId":"${id(3)}""""),
                RawRecord.read(MainSpaces.collection, "plants", """{"id":"${id(3)}","nickname":"Fern"}""")))
        }
        ui.activityRule.scenario.onActivity {
            it.setContent {
                val view by app.collectionView.collectAsState()
                StiklingTheme { OpenPages(app, view, pages, R.string.plants_back) { next -> pages = next } }
            }
        }
        await(hasContentDescription("More for this propagation"))
        menu("Delete propagation")
        await(hasText("Delete the propagation?"))
        ui.onNodeWithText("Delete").performClick()
        await(hasContentDescription("More about this plant"))
        assertEquals(listOf("plant:${id(3)}"), pages)
    }

    @Test
    fun deletingWhatWasJustSplitOffGoesBackToTheOneItCameFrom() {
        openPage()
        await(hasText("Rooting?"))
        ui.onNodeWithText("Rooting?").performClick()
        tap("Move some to a new batch")
        says("One or more got ahead")
        tap("Split off")
        says("Split off from")
        menu("Delete propagation")
        await(hasText("Delete the propagation?"))
        ui.onNodeWithText("Delete").performClick()
        ui.waitUntil(15_000) { ui.onAllNodesWithText("Split off from", substring = true).fetchSemanticsNodes().isEmpty() }
        await(hasContentDescription("More for this propagation"))
        val stored = runBlocking { app.records.open().list(MainSpaces.collection, "propagations") }.map { it.data }
        assertNotNull(stored.single { it.text("splitFromId") != null }.text("deletedAt"))
        assertNull(stored.single { it.text("id") == id(1) }.text("deletedAt"))
    }
}

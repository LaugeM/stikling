package app.stikling.stocktake

import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.*
import app.stikling.R
import app.stikling.account.Login
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.plants.SaveProblem
import app.stikling.plants.inForm
import kotlin.time.Clock
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.coroutines.runBlocking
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
class StocktakeScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private val space = MainSpaces.collection
    private val plantId = "abcdef00-1234-4567-89ab-000000000001"
    private fun seed() = runBlocking {
        app.records.open().saveLocal(listOf(RawRecord.read(space, "plants",
            """{"id":"$plantId","nickname":"Garden mint","futureField":"stays"}""")))
    }
    private fun waitForText(label: String) {
        ui.waitUntil(12_000) { ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
    }
    private fun page(owner: ActiveRecords, store: RecordStore? = null, back: () -> Unit = {}) {
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent { StiklingTheme {
                StocktakeScreen(CollectionView(space), owner, openStore = store?.let { { it } }, back = back)
            } }
        }
    }
    private fun systemBack() = ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }

    /** The screen as Android can restore it: only what was saved comes back. */
    private inner class Restorable(private val openStore: suspend () -> RecordStore, private val back: () -> Unit = {}) {
        private var drawn by mutableStateOf(true)
        private var registry by mutableStateOf(SaveableStateRegistry(null) { true })
        init {
            ui.activityRule.scenario.onActivity { activity ->
                activity.setContent {
                    if (drawn) CompositionLocalProvider(LocalSaveableStateRegistry provides registry) {
                        StiklingTheme { StocktakeScreen(CollectionView(space), ActiveRecords(), openStore, back) }
                    }
                }
            }
        }
        fun restore() {
            val saved = ui.runOnIdle { registry.performSave() }
            ui.runOnIdle { drawn = false }
            ui.waitForIdle()
            ui.runOnIdle { registry = SaveableStateRegistry(saved) { true }; drawn = true }
        }
    }

    private val markId = "abcdef00-1234-4567-89ab-000000000002"
    /** Another device answers after the room was read, so the tap on Here is refused. */
    private fun tapAnAnswerThatChangedElsewhere() {
        waitForText("No room")
        ui.onNodeWithText("No room").performClick()
        waitForText("Here")
        val day = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
        runBlocking {
            app.records.open().saveLocal(listOf(RawRecord.read(space, "stocktakeEntries",
                """{"id":"$markId","plantId":"$plantId","on":"$day","answer":"NotFound"}""")))
        }
        ui.onNodeWithText("Here").performClick()
        waitForText(app.getString(SaveProblem.Changed.inForm))
    }
    private fun tryingAgainReloadsAndSendsNothing() {
        ui.onNodeWithText("Try again").performClick()
        ui.waitUntil(12_000) {
            ui.onAllNodesWithText("Try again").fetchSemanticsNodes().isEmpty() &&
                ui.onAllNodes(hasScrollToIndexAction()).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText(app.getString(SaveProblem.Changed.inForm)).assertDoesNotExist()
        val stored = runBlocking { app.records.open().list(space, "stocktakeEntries") }.single()
        assertEquals(JsonPrimitive("NotFound"), stored.data["answer"])
    }

    @Test fun backAfterARefusedAnswerStillSaysWhyAndReloadsInsteadOfSendingItAgain() {
        seed()
        page(ActiveRecords())
        tapAnAnswerThatChangedElsewhere()
        ui.onNodeWithText(app.getString(R.string.today_stocktake)).performClick()
        waitForText(app.getString(R.string.stocktake_intro))
        ui.onNodeWithText(app.getString(SaveProblem.Changed.inForm)).assertExists()
        tryingAgainReloadsAndSendsNothing()
        ui.onNodeWithText("No room").performClick()
        waitForText("Here")
        ui.onNodeWithText("Here").assertIsEnabled()
    }

    @Test fun aRefusedAnswerIsStillRefusedAfterRestoringOnlySavedScreenState() {
        seed()
        val real = runBlocking { app.records.open() }
        val screen = Restorable({ real })
        tapAnAnswerThatChangedElsewhere()
        screen.restore()
        waitForText("Try again")
        ui.onNodeWithText(app.getString(SaveProblem.Changed.inForm)).assertExists()
        ui.onNodeWithText(app.getString(R.string.plant_page_problem_failed)).assertDoesNotExist()
        tryingAgainReloadsAndSendsNothing()
    }

    @Test fun aRoomThatEmptiesShowsTheRoomListAndOneBackLeaves() {
        seed()
        var backs = 0
        page(ActiveRecords(), back = { backs++ })
        waitForText("No room")
        ui.onNodeWithText("No room").performClick()
        waitForText("Here")
        val window = "abcdef00-1234-4567-89ab-000000000003"
        runBlocking {
            val store = app.records.open()
            store.saveLocal(listOf(RawRecord.read(space, "places", """{"id":"$window","name":"Window"}""")))
            store.saveLocal(listOf(RawRecord.read(space, "plants",
                """{"id":"$plantId","nickname":"Garden mint","placeId":"$window"}""")))
        }
        ui.onNodeWithText("Here").performClick()
        waitForText(app.getString(SaveProblem.Changed.inForm))
        assertTrue(runBlocking { app.records.open().list(space, "stocktakeEntries") }.isEmpty())
        ui.onNodeWithText("Try again").performClick()
        waitForText("Window")
        ui.onNodeWithText(app.getString(R.string.more)).assertExists()
        systemBack()
        ui.waitForIdle()
        assertEquals(1, backs)
    }

    @Test fun markingTheLastPlantAsGoneShowsTheEmptyPageNotTheResults() {
        seed()
        var backs = 0
        page(ActiveRecords(), back = { backs++ })
        waitForText("See results")
        ui.onNodeWithText("See results").performClick()
        waitForText("Mark as gone")
        ui.onNodeWithText("Mark as gone").performScrollTo().performClick()
        waitForText("Sold")
        ui.onNodeWithText("Sold").performClick()
        ui.onNodeWithText("Mark as sold").assertIsDisplayed().performClick()
        waitForText("Add a plant")
        ui.onNodeWithText(app.getString(R.string.stocktake_empty_body)).assertExists()
        ui.onNodeWithText(app.getString(R.string.stocktake_results_empty)).assertDoesNotExist()
        systemBack()
        ui.waitForIdle()
        assertEquals(1, backs)
    }

    @Test fun backAsksBeforeDroppingAChosenDepartureThatCannotBeDrawnYet() {
        seed()
        val real = runBlocking { app.records.open() }
        var broken = false
        var backs = 0
        val screen = Restorable({ if (broken) error("The records can't be read yet.") else real }, { backs++ })
        waitForText("See results")
        ui.onNodeWithText("See results").performClick()
        waitForText("Mark as gone")
        ui.onNodeWithText("Mark as gone").performScrollTo().performClick()
        waitForText("Sold")
        ui.onNodeWithText("Sold").performClick()
        val buyer = app.getString(R.string.plant_form_optional, app.getString(R.string.plant_form_gone_bought))
        ui.onNode(hasSetTextAction() and hasText(buyer)).performScrollTo().performTextInput("A friend")
        broken = true
        screen.restore()
        waitForText(app.getString(R.string.plants_failed))
        val leave = app.getString(R.string.plant_form_leave_title)
        val stay = app.getString(R.string.plant_form_leave_no)

        systemBack()
        waitForText(leave)
        ui.onNodeWithText(stay).performClick()
        ui.onNodeWithText(app.getString(R.string.today_stocktake)).performClick()
        waitForText(leave)
        ui.onNodeWithText(stay).performClick()
        assertEquals(0, backs)

        // What was chosen is still there once the page can be read.
        broken = false
        ui.onNodeWithText("Try again").performClick()
        waitForText("A friend")
    }

    @After fun finish() = runBlocking { app.records.close() }

    @Test fun standaloneEntryOpensTheEmptyPageAndAddOpensTheRealPlantForm() {
        page(ActiveRecords())
        waitForText("There are no plants in your collection yet, so there is nothing to check.")
        ui.onNodeWithText("Add a plant").performClick()
        waitForText(app.getString(R.string.plant_form_add))
    }

    @Test fun theWalkRecordsOneAnswerForADoubleTap() {
        seed()
        page(ActiveRecords())
        waitForText("No room")
        ui.onNodeWithText("No room").performClick()
        waitForText("Here")
        ui.onNodeWithText("Here").performTouchInput { down(center); up(); down(center); up() }
        waitForText("Garden mint marked here")
        val stored = runBlocking { app.records.open().list(space, "stocktakeEntries") }
        assertEquals(1, stored.size)
        assertEquals(JsonPrimitive("Here"), stored.single().data["answer"])
        assertEquals(JsonNull, stored.single().data["deletedAt"])
    }

    @Test fun anUnacknowledgedAnswerCanBeRetriedWithoutClearingIt() {
        seed()
        val real = runBlocking { app.records.open() }
        var saves = 0
        val gated = object : RecordStore by real {
            override suspend fun saveRestore(records: List<RawRecord>, originals: Map<RecordKey, RawRecord?>,
                batch: RestoreBatch?, checkActive: () -> Unit) {
                real.saveRestore(records, originals, batch, checkActive)
                saves++
                error("The write committed before the acknowledgement failed.")
            }
        }
        page(ActiveRecords(), gated)
        waitForText("No room")
        ui.onNodeWithText("No room").performClick()
        ui.onNodeWithText("Here").performClick()
        waitForText(app.getString(R.string.plant_page_problem_failed))
        ui.onNodeWithText("Try again").performClick()
        waitForText("Garden mint marked here")
        assertEquals(1, saves)
        assertEquals(1, runBlocking { real.list(space,"stocktakeEntries") }.size)
    }

    @Test fun thePendingClearOfAnExistingAnswerSurvivesRestoringOnlySavedScreenState() {
        seed()
        val day = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
        val real = runBlocking { app.records.open() }
        val markId = "abcdef00-1234-4567-89ab-000000000002"
        runBlocking { real.saveLocal(listOf(RawRecord.read(space, "stocktakeEntries",
            """{"id":"$markId","plantId":"$plantId","on":"$day","answer":"Here"}"""))) }
        var attempts = 0
        val store = object : RecordStore by real {
            override suspend fun saveRestore(records: List<RawRecord>, originals: Map<RecordKey, RawRecord?>,
                batch: RestoreBatch?, checkActive: () -> Unit) {
                if (++attempts == 1) error("Try again before the clear is committed.")
                real.saveRestore(records, originals, batch, checkActive)
            }
        }
        var drawn by mutableStateOf(true)
        var registry by mutableStateOf(SaveableStateRegistry(null) { true })
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                if (drawn) CompositionLocalProvider(LocalSaveableStateRegistry provides registry) {
                    StiklingTheme { StocktakeScreen(CollectionView(space), ActiveRecords(), openStore = { store }) {} }
                }
            }
        }
        waitForText("No room")
        ui.onNodeWithText("No room").performClick()
        waitForText("Here")
        ui.onNodeWithText("Here").performClick()
        waitForText(app.getString(R.string.plant_page_problem_failed))
        val saved = ui.runOnIdle { registry.performSave() }
        ui.runOnIdle { drawn = false }
        ui.waitForIdle()
        ui.runOnIdle { registry = SaveableStateRegistry(saved) { true }; drawn = true }
        waitForText("Try again")
        ui.onNodeWithText(app.getString(R.string.plant_page_problem_failed)).assertExists()
        ui.onNodeWithText("Try again").performClick()
        waitForText("Garden mint no longer marked today")
        assertEquals(2, attempts)
        val mark = runBlocking { real.find(RecordKey(space,"stocktakeEntries",markId)) }!!
        assertTrue(mark.data["deletedAt"] is JsonPrimitive && mark.data["deletedAt"] != JsonNull)
    }

    @Test fun rotatingThePhoneKeepsTheDepartureChoiceAndTypedBuyer() {
        seed()
        fun hosted(registry: SaveableStateRegistry) {
            ui.activityRule.scenario.onActivity { activity ->
                activity.setContent {
                    CompositionLocalProvider(LocalSaveableStateRegistry provides registry) {
                        StiklingTheme { StocktakeScreen(CollectionView(space), ActiveRecords()) {} }
                    }
                }
            }
        }
        // The menu is intentionally outside this change. Recreate the real host activity and
        // supply the standalone entry with only the values Android was allowed to save.
        val registry = SaveableStateRegistry(null) { true }
        hosted(registry)
        waitForText("See results")
        ui.onNodeWithText("See results").performClick()
        waitForText("Mark as gone")
        ui.onNodeWithText("Mark as gone").performScrollTo().performClick()
        waitForText("Sold")
        ui.onNodeWithText("Sold").performClick()
        val buyer = app.getString(R.string.plant_form_optional, app.getString(R.string.plant_form_gone_bought))
        ui.onNode(hasSetTextAction() and hasText(buyer)).performScrollTo().performTextInput("A friend")
        val savedState = ui.runOnIdle { registry.performSave() }
        ui.activityRule.scenario.recreate()
        hosted(SaveableStateRegistry(savedState) { true })
        waitForText("A friend")
        // This portrait layout pins the save button below the scrolling fields.
        ui.onNodeWithText("Mark as sold").assertIsDisplayed().assertIsEnabled().performClick()
        waitForText("Garden mint marked as gone")
        val savedPlant = runBlocking { app.records.open().find(RecordKey(space, "plants", plantId)) }!!
        assertEquals(JsonPrimitive("Sold"), savedPlant.data["status"])
        assertEquals(JsonPrimitive("A friend"), savedPlant.data["leftTo"])
    }

    @Test fun theDepartureSheetShowsACompetingValueAndKeepingItDoesNotAnnounceGone() {
        seed()
        page(ActiveRecords())
        waitForText("See results")
        ui.onNodeWithText("See results").performClick()
        waitForText("Mark as gone")
        ui.onNodeWithText("Mark as gone").performScrollTo().performClick()
        waitForText("Sold")
        ui.onNodeWithText("Sold").performClick()
        val buyer = app.getString(R.string.plant_form_optional, app.getString(R.string.plant_form_gone_bought))
        ui.onNode(hasSetTextAction() and hasText(buyer)).performScrollTo().performTextInput("A friend")
        val key = RecordKey(space, "plants", plantId)
        runBlocking {
            val store = app.records.open()
            val before = store.find(key)!!
            store.saveLocal(listOf(RawRecord.read(space, key.kind,
                JsonObject(before.data + ("leftTo" to JsonPrimitive("Newer words"))).toString())))
        }
        ui.onNodeWithText("Mark as sold").assertIsDisplayed().performClick()
        waitForText(app.getString(R.string.newer_title))
        ui.onNodeWithText(app.getString(R.string.newer_theirs)).performScrollTo().performClick()
        ui.onNodeWithText("Mark as sold").assertIsDisplayed().performClick()
        ui.waitUntil(12_000) { ui.onAllNodesWithText("Mark as sold").fetchSemanticsNodes().isEmpty() }
        ui.onNodeWithText("Garden mint marked as gone").assertDoesNotExist()
        val actual = runBlocking { app.records.open().find(key) }!!
        assertNotEquals(JsonPrimitive("Sold"), actual.data.webField("status"))
        assertEquals(JsonPrimitive("Newer words"), actual.data["leftTo"])
        assertEquals(JsonPrimitive("stays"), actual.data["futureField"])
    }

    @Test fun neitherAHelperNorAViewerSeesTheWalkOrOpensTheStore() {
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
            val owner = ActiveRecords(login = Login(null), role = role)
            var opens = 0
            ui.activityRule.scenario.onActivity { activity ->
                activity.setContent { StiklingTheme {
                    StocktakeScreen(CollectionView(space), owner, openStore = { opens++; error("Do not read.") }) {}
                } }
            }
            waitForText(app.getString(R.string.plant_form_not_allowed))
            ui.onNodeWithText("See results").assertDoesNotExist()
            assertEquals(0, opens)
        }
    }
    @Test fun theResultUsesPersonalYearFirstStyleRatherThanTheEnglishPhoneOrder() {
        seed()
        val day = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
        runBlocking {
            val store = app.records.open()
            store.saveLocal(listOf(RawRecord.read(MainSpaces.person, "settings",
                """{"id":"abcdef00-1234-4567-89ab-000000000090","dates":"YearFirst","updatedAt":"${Clock.System.now()}"}""")))
            store.saveLocal(listOf(RawRecord.read(space, "stocktakeEntries",
                """{"id":"abcdef00-1234-4567-89ab-000000000091","plantId":"$plantId","on":"$day","answer":"NotFound"}""")))
        }
        page(ActiveRecords())
        waitForText("See results")
        ui.onNodeWithText("See results").performClick()
        waitForText("marked $day")
        ui.onNodeWithText("marked $day").assertIsDisplayed()
    }

    @Test fun backButtonsSpeakTheirVisibleDestinationAndReturnToTheRoomList() {
        seed()
        page(ActiveRecords())
        val stocktake = app.getString(R.string.today_stocktake)
        val more = app.getString(R.string.more)
        val room = app.getString(R.string.ci_room_no_room)
        val result = app.getString(R.string.stocktake_see_results)
        val button = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        waitForText(result)
        ui.onNodeWithText(more).assert(button).assertHasClickAction().assertHeightIsAtLeast(48.dp)
        for (next in listOf(room, result)) {
            ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(next))
            ui.onNodeWithText(next).performClick()
            waitForText(stocktake)
            ui.onNode(hasText(stocktake) and button).assertHasClickAction().assertHeightIsAtLeast(48.dp).performClick()
            waitForText(app.getString(R.string.stocktake_intro))
            ui.onNodeWithText(more).assert(button)
        }
    }

    private fun theWalkLabelsFit() {
        seed()
        page(ActiveRecords())
        val room = app.getString(R.string.ci_room_no_room)
        waitForText(app.getString(R.string.stocktake_intro))
        fun bringIntoView(label: String) {
            ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(label))
        }
        fun checkText(label: String) {
            bringIntoView(label)
            val layout = mutableListOf<TextLayoutResult>()
            ui.onNodeWithText(label, useUnmergedTree = true).fetchSemanticsNode()
                .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layout)
            val text = layout.single()
            assertFalse("$label: height", text.didOverflowHeight)
            assertTrue("$label: no measured lines", text.lineCount > 0)
            for (i in 0 until text.lineCount) {
                assertFalse("$label: ellipsis on line $i", text.isLineEllipsized(i))
                assertTrue("$label: line $i too wide",
                    text.getLineRight(i) - text.getLineLeft(i) <= text.size.width + 1)
            }
        }
        checkText(app.getString(R.string.stocktake_intro))
        checkText(app.getString(R.string.stocktake_see_results))
        bringIntoView(room)
        ui.onNodeWithText(room).performClick()
        waitForText(app.getString(R.string.stocktake_filter_unchecked))
        checkText(app.getString(R.string.stocktake_filter_unchecked))
        checkText("Garden mint")
        checkText(app.getString(R.string.stocktake_not_found))
        checkText(app.getString(R.string.stocktake_label_lost))
    }

    @Test @Config(qualifiers = "en-rGB-w320dp-h640dp", fontScale = 2.0f)
    fun longWalkLabelsWrapAtDoubleSizeInEnglish() = theWalkLabelsFit()

    @Test @Config(qualifiers = "da-rDK-w320dp-h640dp", fontScale = 2.0f)
    fun longWalkLabelsWrapAtDoubleSizeInDanish() = theWalkLabelsFit()

}

package app.stikling.plants

import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.account.Login
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.pressBackInSheet
import app.stikling.testStatus
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.record
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlantRowHoldTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private val space = MainSpaces.collection
    private val hasHold = SemanticsMatcher.keyIsDefined(SemanticsActions.OnLongClick)
    private fun await(text: String) = ui.waitUntil("Shows $text", 10_000) {
        ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }
    private fun seed(records: RecordSpace = space) = runBlocking {
        app.records.open().saveLocal(listOf(
            record("plants", """{"id":"${id(1)}","nickname":"Aloe"}""", records),
            record("plants", """{"id":"${id(2)}","nickname":"Mint"}""", records),
        ))
    }
    private fun openList() {
        seed()
        ui.onNodeWithText("Plants").performClick()
        await("Aloe")
    }
    private fun hold(name: String) {
        // Press the text itself, not the existing three-dot button. A release must not open the profile too.
        ui.onNode(hasText(name) and hasHold).performScrollTo()
        ui.onNodeWithText(name, useUnmergedTree = true).performTouchInput { longClick() }
        await("Add a note")
        ui.onNodeWithText("Water").assertExists()
        ui.onNodeWithText("Open plant").assertExists()
    }
    private fun logs(kind: String, records: RecordSpace = space) = runBlocking { app.records.open().list(records, kind) }

    @After fun closeStore() = runBlocking { app.records.close() }

    @Test fun listHoldOpensWaterButOnlySavingWritesTheOnePlant() {
        openList()
        hold("Aloe")
        ui.onNodeWithText("Open plant").performClick()
        await("About this plant")
        ui.onNodeWithContentDescription("Back to plants").performClick()
        await("Search plants")
        hold("Aloe")
        ui.onNodeWithText("Water").performClick()
        await("Log it")
        assertEquals(0, logs("careLogs").size)
        ui.pressBackInSheet()
        ui.waitUntil("The unsaved watering was dismissed", 10_000) {
            ui.onAllNodesWithText("Log it").fetchSemanticsNodes().isEmpty()
        }
        await("Search plants")
        assertEquals(0, logs("careLogs").size)
        hold("Mint")
        ui.onNodeWithText("Water").performClick()
        await("Log it")
        ui.onNodeWithText("Log it").performClick()
        ui.waitUntil("Exactly one care entry", 10_000) { logs("careLogs").size == 1 }
        val log = logs("careLogs").single()
        assertEquals(JsonPrimitive("Watered"), log.data["kind"])
        assertEquals(JsonPrimitive(id(2)), log.data["plantId"])
        ui.onNodeWithText("About this plant").assertDoesNotExist()
    }

    @Test fun gridHoldOpensANoteAndTheDraftAndTargetSurviveRecreation() {
        openList()
        ui.onNodeWithText("Grid view").performClick()
        await("List view")
        hold("Mint")
        ui.onNodeWithText("Add a note").performClick()
        await("Save")
        ui.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput("Two new leaves")
        ui.activityRule.scenario.recreate()
        await("Two new leaves")
        assertEquals(0, logs("timeline").size)
        ui.onNodeWithText("Save").performClick()
        ui.waitUntil("Exactly one note", 10_000) { logs("timeline").size == 1 }
        val note = logs("timeline").single()
        assertEquals(JsonPrimitive(id(2)), note.data["subjectId"])
        assertEquals(JsonPrimitive("Two new leaves"), note.data["text"])
        assertEquals(0, logs("careLogs").size)
    }

    @Test fun selectingAndViewersHaveNoHoldAndAShortTapStillOpensThePlant() {
        val application = app
        val editor = ActiveRecords(Login(id(7)), id(7), id(8), CollectionRole.Editor)
        val state = application.testStatus()
        seed(editor.space)
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent { StiklingTheme { PlantsScreen(application, CollectionView(editor.space)) } }
        }
        state.value = state.value.copy(active = editor)
        await("Select")
        ui.onNodeWithText("Select").performClick()
        await("Select all shown")
        ui.onNodeWithText("Mint").assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnLongClick)).performClick()
        await("Actions for selected plants (1)")
        state.value = state.value.copy(active = editor.copy(role = CollectionRole.Helper))
        ui.waitUntil("Helper no longer selecting and may log", 10_000) {
            ui.onAllNodes(hasText("Mint") and hasHold).fetchSemanticsNodes().isNotEmpty()
        }
        hold("Mint")
        state.value = state.value.copy(active = editor.copy(role = CollectionRole.Viewer))
        ui.waitUntil("Viewer cannot keep the sheet", 10_000) {
            ui.onAllNodesWithText("Add a note").fetchSemanticsNodes().isEmpty() &&
                ui.onAllNodes(hasText("Mint") and hasHold).fetchSemanticsNodes().isEmpty()
        }
        ui.onNodeWithContentDescription("Log care or a note for Mint").assertDoesNotExist()
        ui.onNodeWithText("Mint").performClick()
        await("About this plant")
        assertEquals(0, logs("timeline", editor.space).size)
        assertEquals(0, logs("careLogs", editor.space).size)
    }
}

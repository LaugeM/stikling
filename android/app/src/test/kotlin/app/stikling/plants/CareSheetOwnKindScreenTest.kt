package app.stikling.plants

import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.account.Login
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.webField
import app.stikling.core.sync.CollectionRole
import app.stikling.testStatus
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.record
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Start with the actual profile or selection, then check only the synthetic collection on this test device. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CareSheetOwnKindScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private fun text(id: Int) = app.getString(id)
    private fun await(label: String) = ui.waitUntil("Shows $label", 10_000) {
        ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
    }
    private fun button(label: String) = ui.onNode(hasText(label) and hasClickAction())
    private fun field(label: String) = ui.onNode(hasText(label) and hasSetTextAction())
    private fun seed(space: RecordSpace = MainSpaces.collection, withKind: Boolean = false) = runBlocking {
        val records = listOf(
            record("plants", """{"id":"${id(1)}","nickname":"Aloe"}""", space),
            record("plants", """{"id":"${id(2)}","nickname":"Mint"}""", space),
        )
        app.records.open().saveLocal(if (!withKind) records else records + record("ownCareKinds",
            """{"id":"${id(7)}","name":"Mist","countsAs":"Watered","onHistory":false,"futureField":42}""", space))
        app.collectionView.value = app.collectionView.value.copy(revision = app.collectionView.value.revision + 1)
    }
    private fun rows(kind: String, space: RecordSpace = MainSpaces.collection) =
        runBlocking { app.records.open().list(space, kind) }

    @After fun closeStore() = runBlocking { app.records.close() }

    private fun fromPlant() {
        seed()
        ui.onNodeWithText(text(R.string.plants)).performClick()
        await("Aloe")
        ui.onNodeWithText("Aloe").performClick()
        openCare()
    }

    /** Straight to the plant, for the small screen where the list starts below the fold. */
    private fun fromPlantPage() {
        seed()
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                StiklingTheme { OpenPages(app, CollectionView(), listOf("plant:${id(1)}"), R.string.plants_back) {} }
            }
        }
        await("Aloe")
        openCare()
    }

    private fun openCare() {
        val care = text(R.string.plant_page_care)
        await(care)
        button(care).performClick()
        await(text(R.string.plant_page_log_it))
    }
    private fun openAdd() = button(text(R.string.care_sheet_add_your_own)).performScrollTo().performClick()

    @Test fun cancelKeepsThePreviousCareAndAddingSelectsTheNewKindButDoesNotLogIt() {
        fromPlant()
        button("Pruned").performScrollTo().performClick()
        field("Notes").performScrollTo().performTextInput("A draft note")
        openAdd()
        button("Add").assertIsNotEnabled()
        field("Name").performTextInput("Unfinished")
        button("Cancel").performScrollTo().performClick()
        field("Notes").assertTextContains("A draft note")
        assertTrue(rows("ownCareKinds").isEmpty())
        button("Pruned").assertIsSelected()

        openAdd()
        field("Name").assertTextContains("Unfinished").performTextReplacement("Fine mist")
        button("Feed").performScrollTo().performClick()
        button("Put it on the plant's history").performScrollTo().performClick()
        ui.activityRule.scenario.recreate()
        await("Fine mist")
        button("Put it on the plant's history").assertIsOn()
        button("Feed").assertIsSelected()
        assertTrue(rows("ownCareKinds").isEmpty())
        val submit = button("Add").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        ui.runOnIdle { submit(); submit() }
        await("Log it")
        button("Fine mist").assertIsSelected()
        field("Notes").assertTextContains("A draft note")
        field("Notes").performTextClearance()
        ui.onNodeWithText(text(R.string.plant_page_hint_fertilised)).assertExists()
        field("Notes").performTextInput("A draft note")
        val own = rows("ownCareKinds").single()
        assertEquals(JsonPrimitive("Fertilised"), own.data.webField("countsAs"))
        assertEquals(JsonPrimitive(true), own.data.webField("onHistory"))
        assertTrue(rows("careLogs").isEmpty())
        assertTrue(rows("timeline").isEmpty())
        button("Log it").performClick()
        ui.waitUntil("Care saved", 10_000) { rows("careLogs").size == 1 }
        val log = rows("careLogs").single()
        assertEquals(JsonPrimitive(own.key.id), log.data.webField("ownKindId"))
        assertEquals(JsonPrimitive("Fine mist"), log.data.webField("ownKindName"))
        assertEquals(JsonPrimitive("Fertilised"), log.data.webField("kind"))
        assertEquals(JsonPrimitive("A draft note"), log.data.webField("notes"))
    }

    @Test fun selectedPlantsUseTheExistingKindsRealNameAndRuleInsteadOfTheFieldsTypedInAdd() {
        seed(withKind = true)
        val before = rows("ownCareKinds").single().json
        ui.onNodeWithText("Plants").performClick()
        await("Aloe")
        button("Select").performClick()
        button("Select all shown").performClick()
        button("Actions for selected plants (2)").performClick()
        button("Log care").performClick()
        await("Log it")
        openAdd()
        field("Name").performTextInput("  mIST  ")
        button("Feed").performScrollTo().performClick()
        button("Add").performClick()
        await("Log it")
        button("Mist").assertIsSelected()
        assertTrue(rows("careLogs").isEmpty())
        button("Log it").performClick()
        ui.waitUntil("Only the two selected plants were logged", 10_000) { rows("careLogs").size == 2 }
        assertEquals(before, rows("ownCareKinds").single().json)
        val logged = rows("careLogs")
        assertEquals(setOf(JsonPrimitive(id(1)), JsonPrimitive(id(2))), logged.map { it.data.webField("plantId") }.toSet())
        for (row in logged) {
            assertEquals(JsonPrimitive(id(7)), row.data.webField("ownKindId"))
            assertEquals(JsonPrimitive("Mist"), row.data.webField("ownKindName"))
            assertEquals(JsonPrimitive("Watered"), row.data.webField("kind"))
        }
    }

    @Test fun helpersCanPickButNotAddAndViewersCannotOpenTheCareForm() {
        val application = app
        val editor = ActiveRecords(Login(id(19)), id(19), id(28), CollectionRole.Editor)
        seed(editor.space, withKind = true)
        val status = application.testStatus()
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent { StiklingTheme { PlantsScreen(application, CollectionView(editor.space)) } }
        }
        status.value = status.value.copy(active = editor)
        await("Aloe")
        ui.onNodeWithContentDescription("Log care or a note for Aloe").performClick()
        button("Water").performClick()
        await("Add your own…")
        status.value = status.value.copy(active = editor.copy(role = CollectionRole.Helper))
        ui.waitUntil("Add withdrawn", 10_000) { ui.onAllNodesWithText("Add your own…").fetchSemanticsNodes().isEmpty() }
        button("Mist").performScrollTo().performClick()
        button("Log it").performClick()
        ui.waitUntil("Helper logged the existing kind", 10_000) { rows("careLogs", editor.space).size == 1 }
        status.value = status.value.copy(active = editor.copy(role = CollectionRole.Viewer))
        ui.waitUntil("Viewer has no care action", 10_000) {
            ui.onAllNodesWithContentDescription("Log care or a note for Aloe").fetchSemanticsNodes().isEmpty()
        }
        assertEquals(JsonPrimitive(id(7)), rows("careLogs", editor.space).single().data.webField("ownKindId"))
        assertEquals(1, rows("ownCareKinds", editor.space).size)
    }

    @Test fun kindsUnderMoreHasOnePrimaryAddAndAMoreBackButton() {
        seed(withKind = true)
        ui.onNodeWithText("More").performClick()
        ui.onNodeWithText("Kinds of care").performScrollTo().performClick()
        await("Mist")
        ui.onAllNodesWithText("+ Add a kind of care").assertCountEquals(1)
        button("Mist").assertExists()
        ui.onNode(hasText("More") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)).performClick()
        await("Kinds of care")
        ui.onNodeWithText("+ Add a kind of care").assertDoesNotExist()
    }

    private fun doubleSize() {
        fromPlantPage()
        fun fits(id: Int) {
            val label = text(id)
            val node = ui.onNodeWithText(label, useUnmergedTree = true)
            node.performScrollTo()
            val layout = mutableListOf<TextLayoutResult>()
            node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layout)
            val result = layout.single()
            assertFalse(label, result.didOverflowHeight)
            assertTrue(label, result.lineCount > 0)
            for (i in 0 until result.lineCount) {
                assertFalse(label, result.isLineEllipsized(i))
                assertTrue(label, result.getLineRight(i) - result.getLineLeft(i) <= result.size.width + 1)
            }
        }
        fits(R.string.care_sheet_add_your_own)
        openAdd()
        fits(R.string.own_kinds_care_counts_as_hint)
        fits(R.string.own_kinds_care_on_history)
        button(text(R.string.own_kinds_care_on_history)).assertIsOff()
        assertTrue(rows("ownCareKinds").isEmpty())
    }

    @Test @Config(qualifiers = "en-rGB-w320dp-h640dp", fontScale = 2.0f)
    fun careKindFieldsFitInEnglish() = doubleSize()

    @Test @Config(qualifiers = "da-rDK-w320dp-h640dp", fontScale = 2.0f)
    fun careKindFieldsFitInDanish() = doubleSize()
}

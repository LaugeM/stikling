package app.stikling.problems

import android.os.Looper
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import app.stikling.ActiveRecords
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.plantform.FormPlace
import app.stikling.plantform.LocalFormPlace
import app.stikling.plantform.LocalUnsavedForms
import app.stikling.plantform.UnsavedFormsDialog
import app.stikling.plantform.rememberUnsavedForms
import app.stikling.problems.ProblemRecords.collection
import app.stikling.core.storage.MainSpaces
import app.stikling.today.TodayRecords.day
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The notes of a treatment take mentions, and a treatment on several plants can tick them off one by one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TreatmentNotesScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private val many = id(710)
    private val switch = "Tick off plants as I go"

    @Before
    fun seed() = runBlocking {
        val store = app.records.open()
        store.collection()
        // A case on two plants, for ticking them off one by one
        store.put(
            "pestCases",
            """{"id":"$many","pest":"Aphids","startedOn":"${day(-3)}","status":"Active","scope":"PickedPlants","plantIds":["${ProblemRecords.fern}","${ProblemRecords.fig}"],"foundOnPlantIds":["${ProblemRecords.fern}"],"intervalDays":7}""",
        )
    }

    @After
    fun closeStore() = runBlocking { app.records.close() }

    private fun open(page: String) {
        // The checklist and the plant page open only while the collection on screen is the open one
        app.collectionView.value = CollectionView(revision = 1)
        ui.waitUntil(20_000) { app.sync.state.value.active?.space == MainSpaces.collection }
        ui.activityRule.scenario.onActivity {
            it.setContent {
                StiklingTheme {
                    val forms = rememberUnsavedForms()
                    UnsavedFormsDialog(forms)
                    CompositionLocalProvider(LocalUnsavedForms provides forms, LocalFormPlace provides FormPlace.Problems) {
                        ProblemsRoute(page, ActiveRecords(), CollectionView(revision = 1)) {}
                    }
                }
            }
        }
    }

    private fun await(text: String) = ui.waitUntil("Shows $text", 20_000) {
        shadowOf(Looper.getMainLooper()).idle()
        ui.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    }

    private fun tap(text: String) {
        await(text)
        ui.onNode(hasText(text) and hasClickAction()).performScrollTo().performClick()
    }

    private fun treatments() = runBlocking { app.records.open().list(MainSpaces.collection, "pestTreatments") }

    @Test
    fun aPlantPickedInTheNotesOfATreatmentIsSavedAndShownAsALinkInTheCaseHistory() {
        open("case:${ProblemRecords.thrips}")
        await("Delete case")
        tap("Log treatment")
        await("What you used")
        val notes = hasSetTextAction() and hasText("Notes")
        ui.onNode(notes).performScrollTo().performTextInput("Beside @fe")
        // The picker offers the plant, and picking it keeps its name in the words
        await("Fern")
        ui.onNode(hasText("Fern") and hasClickAction()).performScrollTo().performClick()
        // The case is on one plant, so there is no checklist to tick off
        ui.onNodeWithText(switch).assertDoesNotExist()
        tap("Log treatment")

        await("Delete case")
        ui.waitUntil(20_000) {
            shadowOf(Looper.getMainLooper()).idle()
            treatments().isNotEmpty()
        }
        val saved = treatments().single().data
        assertEquals("\"Beside @Fern\"", saved["notes"].toString())
        assertEquals(
            listOf(ProblemRecords.fern),
            saved["mentions"]!!.jsonArray.map { it.jsonObject.getValue("id").jsonPrimitive.content },
        )
        // The history shows the note with its mention as a link
        val words = "Beside @Fern"
        await(words)
        val paragraph = ui.onNodeWithText(words, useUnmergedTree = true)
        val layouts = mutableListOf<TextLayoutResult>()
        ui.waitUntil(20_000) {
            layouts.clear()
            paragraph.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            layouts.single().layoutInput.text.getLinkAnnotations(0, words.length).isNotEmpty()
        }
        assertEquals(1, layouts.single().layoutInput.text.getLinkAnnotations(0, words.length).size)
        // The link opens the plant's page
        val point = layouts.single().getBoundingBox(words.indexOf("@Fern") + 2).center
        paragraph.performScrollTo()
        paragraph.performTouchInput { click(point) }
        // The heading can be below the edge of the screen, where the list hasn't drawn it yet
        ui.waitUntil("The page of the plant opens", 20_000) {
            shadowOf(Looper.getMainLooper()).idle()
            runCatching { ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("About this plant")) }.isSuccess
        }
    }

    @Test
    fun tickingOffPlantsIsOffUntilTurnedOnAndThenSavingOpensTheChecklistOfThePlants() {
        // An older treatment on the same case, which the checklist and its save must leave as it was
        val older = id(711)
        runBlocking {
            app.records.open().put(
                "pestTreatments",
                """{"id":"$older","caseId":"$many","kind":"Treated","occurredOn":"${day(-2)}","what":"Old spray"}""",
            )
        }
        val before = treatments().single().data
        open("case:$many")
        await("Delete case")
        tap("Log a treatment")
        await("What you used")
        val row = ui.onNode(hasText(switch) and isToggleable())
        row.performScrollTo().assertIsOff()
        row.performClick().assertIsOn()
        ui.onNodeWithText("What you used").performScrollTo().performTextReplacement("Soap spray")
        tap("Log treatment")

        // The treatment is saved first, with an empty list of plants to tick off on its checklist
        ui.waitUntil(20_000) {
            shadowOf(Looper.getMainLooper()).idle()
            treatments().size == 2
        }
        val saved = treatments().single { it.key.id != older }
        assertEquals("[]", saved.data["treatedPlantIds"].toString())
        // The checklist for ticking off the plants takes the form's place, with the treatment that was just saved
        await("0 of 2 plants")
        ui.onNodeWithText("Fern").assertExists()

        // Ticking a plant changes only the treatment the checklist is for, and not the one that was there first
        ui.onNodeWithText("Fern").performScrollTo().performClick()
        ui.waitUntil(20_000) {
            shadowOf(Looper.getMainLooper()).idle()
            treatments().single { it.key.id != older }.data["treatedPlantIds"].toString() != "[]"
        }
        val both = treatments()
        assertEquals(before, both.single { it.key.id == older }.data)
        assertEquals(
            listOf(ProblemRecords.fern),
            both.single { it.key.id != older }.data["treatedPlantIds"]!!.jsonArray.map { it.jsonPrimitive.content },
        )
    }

    @Test
    fun aTreatmentThatTicksOffNothingCoversTheWholeCase() {
        open("case:$many")
        await("Delete case")
        tap("Log a treatment")
        await("What you used")
        ui.onNode(hasText(switch) and isToggleable()).performScrollTo().assertIsOff()
        ui.onNodeWithText("What you used").performScrollTo().performTextInput("Soap spray")
        tap("Log treatment")

        await("Delete case")
        ui.waitUntil(20_000) {
            shadowOf(Looper.getMainLooper()).idle()
            treatments().isNotEmpty()
        }
        assertEquals("null", treatments().single().data["treatedPlantIds"].toString())
    }
}

package app.stikling.propagations

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.MainActivity
import app.stikling.Restart
import app.stikling.core.storage.webField
import kotlinx.serialization.json.jsonPrimitive
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.propagations.PropagationLoader
import app.stikling.core.propagations.history
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.CollectionRole
import app.stikling.storage.contract.MemoryRecordStore
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w320dp-h740dp", fontScale = 2f)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BatchLinksScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    @After fun closeStore() = runBlocking { app.records.close() }
    private fun id(n: Int) = "dc220000-0000-4000-8000-" + n.toString().padStart(12, '0')
    private fun row(kind: String, n: Int, fields: String) =
        RawRecord.read(MainSpaces.collection, kind, """{"id":"${id(n)}",$fields}""")
    private var opened = ""

    private fun show(role: CollectionRole, mother: Boolean, guess: Boolean = false) {
        val store = MemoryRecordStore()
        val loader = PropagationLoader(store, MainSpaces.collection, TimeZone.UTC)
        val language = app.getString(R.string.today_language)
        val parent = if (mother) """"${id(2)}"""" else "null"
        val (batch, history) = runBlocking {
            store.saveLocal(listOf(
                row("propagations", 1, """"stage":"Done","type":"Seed","startedOn":"2026-03-01","finishedOn":"2026-03-11",
                    "firstGerminatedOn":"2026-03-04","parentPlantId":$parent,"parentIsGuess":$guess,"experiment":"Trial X","collectionNumber":"12",
                    "placeId":"${id(3)}","sellerId":"${id(6)}""""),
                row("plants", 2, """"nickname":"Mother","collectionNumber":"12""""),
                row("places", 3, """"name":"Hall","windows":["South"]"""),
                row("placeReadings", 4, """"placeId":"${id(3)}","day":"2026-03-08","lux":824,"humidityPercent":65"""),
                row("propagations", 5, """"nickname":"Twin","collectionNumber":"12""""),
                row("sellers", 6, """"name":"Nursery""""),
            ))
            val batch = requireNotNull(loader.load(LocalDate(2026, 3, 12), language).batch(id(1)))
            batch to loader.history(batch, language == "da", role = role)
        }
        val actions = ProfileActions(role != CollectionRole.Viewer, role == CollectionRole.Editor, null, {},
            { opened = "plant:$it" }, {}, openPage = { opened = it })
        ui.activityRule.scenario.onActivity { activity -> activity.setContent {
            MaterialTheme { Column(Modifier.verticalScroll(rememberScrollState())) {
                BatchOutcome(batch, history.profile, actions)
                BatchLinks(batch, history.profile, PropagationText(activity.resources), actions)
            } }
        } }
    }

    private fun tap(text: String, route: String) {
        opened = ""
        ui.onNode(hasText(text, substring = true) and hasClickAction()).performScrollTo().performClick()
        ui.runOnIdle { assertEquals(route, opened) }
    }

    @Test fun viewerCanOpenBothClashesTheMotherTheTrialAndTheRoom() {
        show(CollectionRole.Viewer, true)
        ui.onNodeWithText("Ran for 10 days").assertExists()
        ui.onNodeWithText("First seedling on day 3").assertExists()
        tap("Mother also has #12", "plant:${id(2)}")
        tap("Twin also has #12", "propagation:${id(5)}")
        ui.onNodeWithText("Mother").performScrollTo().performClick()
        ui.runOnIdle { assertEquals("plant:${id(2)}", opened) }
        tap("Trial X", "results:")
        tap("Hall", "room:${id(3)}")
        tap("824", "room:${id(3)}")
        ui.onNodeWithText("South", substring = true).assertHasClickAction()
    }

    @Test @Config(qualifiers = "da-rDK-w320dp-h740dp", fontScale = 2f)
    fun helperCanOpenSellerAndReadingInDanish() {
        show(CollectionRole.Helper, false)
        ui.onNodeWithText("Varede i 10 dage").assertExists()
        ui.onNodeWithText("Første kimplante på dag 3").assertExists()
        tap("Nursery", "batch-seller:${id(6)}")
        tap("Hvor den står", "room:${id(3)}")
    }

    @Test @Config(qualifiers = "da-rDK-w320dp-h740dp", fontScale = 2f)
    fun guessedMotherStaysUncertainOnTheLink() {
        show(CollectionRole.Editor, true, guess = true)
        ui.onNodeWithText("Taget fra").assertDoesNotExist()
        tap("Sandsynligvis fra Mother", "plant:${id(2)}")
    }

    private fun seedPair() {
        val records = listOf(
            row("sellers", 1, """"name":"Aster Nursery""""),
            row("sellers", 2, """"name":"Birch Nursery""""),
            row("propagations", 3, """"nickname":"Amber","sellerId":"${id(1)}","collectionNumber":"12","startedOn":"2026-03-01""""),
            row("propagations", 4, """"nickname":"Blue","sellerId":"${id(2)}","collectionNumber":"12","startedOn":"2026-03-02""""),
        )
        runBlocking { app.records.open().saveLocal(records) }
    }

    private fun findRow(label: String) {
        val target = hasText(label, substring = true) and hasClickAction()
        ui.waitUntil(15_000) {
            runCatching { ui.onAllNodes(hasScrollToIndexAction())[0].performScrollToNode(target) }.isSuccess
        }
        ui.onNode(target).performScrollTo().performClick()
    }

    private fun await(label: String) {
        ui.waitUntil(15_000) { ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun back() = ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }

    @Test fun noteOnSecondCuttingSurvivesRecreationAndSavesOnThatCutting() {
        seedPair()
        ui.onNodeWithText("Propagate").performClick()
        await("Search propagations")
        findRow("Amber")
        findRow("Blue also has #12")
        await("Note")
        ui.onNodeWithText("Note").performClick()
        await("Add a note")
        ui.onNode(hasSetTextAction()).performTextInput("Two new roots")
        ui.activityRule.scenario.recreate()
        await("Two new roots")
        ui.onNodeWithText("Add note").performScrollTo().performClick()
        ui.waitUntil(15_000) { ui.onAllNodesWithText("Add a note").fetchSemanticsNodes().isEmpty() }
        val note = runBlocking { app.records.open().list(MainSpaces.collection, "timeline").single() }
        assertEquals(id(4), note.data.webField("subjectId")?.jsonPrimitive?.content)
        assertEquals("Two new roots", note.data.webField("text")?.jsonPrimitive?.content)
        back()
        findVisible("Blue also has #12")
    }

    @Test fun backThroughTwoCuttingsReturnsToTheFirstSellerAfterATurn() {
        seedPair()
        val restart = Restart(ui)
        restart.show(app, listOf("batch-seller:${id(1)}"))
        findRow("Amber")
        findRow("Blue also has #12")
        findRow("Birch Nursery")
        await("Birch Nursery")
        restart.turn()
        await("Birch Nursery")
        back()
        findVisible("Amber also has #12")
        back()
        findVisible("Blue also has #12")
        back()
        findVisible("Aster Nursery")
    }

    private fun findVisible(label: String) {
        ui.waitUntil(15_000) {
            runCatching { ui.onAllNodes(hasScrollToIndexAction())[0].performScrollToNode(hasText(label, substring = true)) }.isSuccess
        }
    }
}

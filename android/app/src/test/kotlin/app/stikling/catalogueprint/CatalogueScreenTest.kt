package app.stikling.catalogueprint

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.*
import app.stikling.R
import app.stikling.account.Login
import app.stikling.plants.PlantsScreen
import app.stikling.today.TodayUi
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.CollectionRole
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CatalogueScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private val space = MainSpaces.collection
    private val room = "abcdef00-1234-4567-89ab-000000000001"
    private val sent = AtomicReference<CataloguePrint>()
    private val restart by lazy { Restart(ui) }

    @After fun close() = runBlocking { app.records.close() }

    private fun seed(count: Int) = runBlocking {
        val records = (1..count).map { n ->
            val id = "abcdef00-1234-4567-89ab-${n.toString().padStart(12, '0')}"
            RawRecord.read(space, "plants",
                """{"id":"$id","nickname":"Plant $n","genus":"Hoya","placeId":"$room","collectionNumber":"$n","pricePaid":25.25}""")
        }
        app.records.open().saveLocal(records + RawRecord.read(space, "places", """{"id":"$room","name":"Kitchen"}"""))
    }

    private fun show(active: ActiveRecords = ActiveRecords(), roomId: String? = null) {
        app.testStatus().value = SyncStatus(active = active)
        restart.show {
            CompositionLocalProvider(LocalCataloguePrint provides { _, _, adapter -> sent.set(adapter) }) {
                CatalogueScreen(CollectionView(space, 1), active, roomId, R.string.more, {}, {})
            }
        }
        await(app.getString(R.string.catalogueprint_columns))
    }

    private fun await(text: String) {
        ui.waitUntil(15000) { ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun printRows(): List<CataloguePaperLine.Row> {
        sent.set(null)
        ui.onNodeWithText("Print or save as PDF").performScrollTo().performClick()
        ui.waitUntil(15000) { sent.get() != null }
        return sent.get().lines.filterIsInstance<CataloguePaperLine.Row>()
    }

    @Test fun printUsesReviewedColumnsAndChoicesSurviveARotation() {
        seed(2)
        show()
        ui.onNodeWithText("Print a catalogue").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        ui.onNodeWithText("More").assertHasClickAction()
        val rows = printRows()
        Assert.assertEquals(2, rows.size)
        Assert.assertTrue(rows.all { it.price == null && it.botanical == "Hoya" && it.number != null })
        for (label in listOf("Price", "Number", "Botanical name")) {
            ui.onNode(hasText(label) and isToggleable()).performScrollTo().performClick()
        }
        restart.turn()
        await("Columns")
        ui.onNode(hasText("Price") and isToggleable()).assertIsOn()
        Assert.assertTrue(printRows().all { it.price == "25.25" && it.number == null && it.botanical == null })
        Assert.assertEquals(2, sent.get().lines.filterIsInstance<CataloguePaperLine.Total>().size)
    }

    @Test fun aRoomCatalogueWithAnOldNullEntryNeverSendsOtherRoomsToThePrinter() {
        seed(1)
        val privateRoom = "abcdef00-1234-4567-89ab-000000000033"
        val privatePlant = "abcdef00-1234-4567-89ab-000000000057"
        runBlocking {
            app.records.open().saveLocal(listOf(
                RawRecord.read(space, "places", """{"id":"$room","name":"Kitchen","RoundOrder":[null,"$privatePlant"]}"""),
                RawRecord.read(space, "places", """{"id":"$privateRoom","name":null,"roundOrder":[null]}"""),
                RawRecord.read(space, "plants", """{"id":"$privatePlant","nickname":"Private office plant","placeId":"$privateRoom"}"""),
            ))
        }
        show(roomId = room)
        restart.turn()
        await("Columns")
        Assert.assertEquals(listOf("Plant 1"), printRows().map { it.name })
        restart.stop()
        restart.start()
        await("Columns")
        Assert.assertEquals(listOf("Plant 1"), printRows().map { it.name })
    }

    @Test fun aPlantThatBecameUnreadableCannotBeLeftOutOfThePrintSilently() {
        seed(1)
        val application = app
        ui.waitUntil(15000) {
            ui.onAllNodes(isRoot()).fetchSemanticsNodes()
            application.sync.state.value.active?.space == space
        }
        restart.show {
            val sync by application.sync.state.collectAsState()
            val view by application.collectionView.collectAsState()
            CompositionLocalProvider(LocalCataloguePrint provides { _, _, adapter -> sent.set(adapter) }) {
                StiklingApp(application.account, TodayUi.Loading, sync, {}, view,
                    plants = { add, added -> PlantsScreen(application, view, add, added) },
                    onStartRound = {}, systemColours = false, systemColoursAvailable = false, onSystemColoursChanged = {})
            }
        }
        ui.onNodeWithText("More").performClick()
        ui.onNodeWithText("Print a catalogue").performScrollTo().performClick()
        await("Columns")
        // The store changes after the preview. Exercise the reread at the real Print button.
        val changed = RawRecord.read(space, "plants",
            """{"id":"abcdef00-1234-4567-89ab-000000000057","nickname":"Still mine","status":"future-status"}""")
        runBlocking { app.records.open().saveLocal(listOf(changed)) }
        ui.onNodeWithText("Print or save as PDF").performScrollTo().performClick()
        await(app.getString(R.string.catalogueprint_print_failed))
        Assert.assertNull(sent.get())
    }

    @Test fun viewerCanPrintButCannotAdd() {
        val viewer = ActiveRecords(login = Login("synthetic"), role = CollectionRole.Viewer)
        show(viewer)
        ui.onNodeWithText("No plants in the collection yet.").assertExists()
        ui.onNodeWithText("Add a plant").assertDoesNotExist()
        restart.stop()
        seed(1)
        restart.start()
        await("Columns")
        Assert.assertEquals("Plant 1", printRows().single().name)
    }

    @Test @Config(sdk = [34], qualifiers = "da-rDK-w320dp-h720dp", fontScale = 2f)
    fun roomAndLastPlantAreReachableInDanishAtDoubleSize() {
        seed(200)
        show(roomId = room)
        ui.onNodeWithText(app.getString(R.string.catalogueprint_heading)).assertExists()
        ui.onNodeWithTag("catalogue-preview").performScrollToIndex(202)
        ui.onNodeWithText("Plant 200").assertExists()
    }
}

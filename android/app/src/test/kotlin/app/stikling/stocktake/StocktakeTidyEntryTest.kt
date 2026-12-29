package app.stikling.stocktake

import android.view.ViewGroup
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.*
import app.stikling.R
import app.stikling.account.Login
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import kotlinx.serialization.json.JsonPrimitive
import app.stikling.core.sync.CollectionRole
import app.stikling.plants.PlantsScreen
import app.stikling.today.*
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Exercise the real tab host and page routes, with a made-up seasonal board and collection. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StocktakeTidyEntryTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private val space = MainSpaces.collection
    private val plantId = "abcdef00-1234-4567-89ab-000000000001"
    private val button = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
    private fun text(id: Int) = app.getString(id)
    private fun waitFor(label: String) = ui.waitUntil(12_000) {
        ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
    }
    private fun row(id: Int) = ui.onNode(hasText(text(id)) and button)
    private fun tap(id: Int) = row(id).performScrollTo().performClick()
    private fun tab(id: Int) = ui.onNodeWithText(text(id)).performClick()
    private fun goBack() = ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }
    private fun todayCard() = ui.onNodeWithContentDescription(text(R.string.today_stocktake), substring = true)

    private fun start(role: CollectionRole? = null, restore: StateRestorationTester? = null) {
        ui.waitUntil(12_000) {
            ui.onAllNodes(isRoot()).fetchSemanticsNodes()
            app.sync.state.value.localLoaded
        }
        runBlocking {
            app.records.open().saveLocal(listOf(RawRecord.read(space, "plants",
                """{"id":"$plantId","nickname":"Garden mint","futureField":"stays"}""")))
        }
        val label = text(R.string.today_stocktake)
        // The real host must also hide a stale seasonal board if access changes before its reload.
        val board = TodayUi.Ready("Today", "1 plant", null, null, null,
            listOf(SectionUi("stocktake", "", rows = listOf(
                RowUi("stocktake", label, thumb = Thumb(ThumbKind.Stocktake), description = label)
            ))), null)
        val owner = if (role == null) ActiveRecords() else ActiveRecords(Login(null), role = role)
        val application = app
        val content: @Composable () -> Unit = {
            val sync by application.sync.state.collectAsState()
            val view = CollectionView(space)
            StiklingTheme {
                StiklingApp(application.account, board, sync, refresh = {}, collection = view,
                    plants = { add, added -> PlantsScreen(application, view, add, added) },
                    onStartRound = {}, systemColours = false, systemColoursAvailable = false,
                    onSystemColoursChanged = {})
            }
        }
        ui.activityRule.scenario.onActivity { activity ->
            application.testStatus().value = SyncStatus(signedIn = role != null, localLoaded = true, active = owner)
            if (restore == null) activity.setContent(content = content)
            // MainActivity drew its own content; let the tester install the same host with the seasonal fixture.
            else activity.findViewById<ViewGroup>(android.R.id.content).removeAllViews()
        }
        restore?.setContent(content)
    }

    // Just navigating or going Back must not create marks or change the plant, including its unknown field.
    private fun noPlantWrite() = runBlocking {
        val records = app.records.open()
        assertTrue(records.list(space, "stocktakeEntries").isEmpty())
        val plant = checkNotNull(records.find(RecordKey(space, "plants", plantId)))
        assertEquals(JsonPrimitive("Garden mint"), plant.data["nickname"])
        assertEquals(JsonPrimitive("stays"), plant.data["futureField"])
    }

    @After fun finish() = runBlocking { app.records.close() }

    @Test fun seasonalCardAndPlantsOpenTheWalkAndBackReturnsToTheSameTab() {
        start()
        todayCard().assertHasClickAction().performClick()
        waitFor(text(R.string.stocktake_intro))
        row(R.string.today).performClick()
        todayCard().assertHasClickAction().assertIsDisplayed()
        tab(R.string.plants)
        waitFor("Garden mint")
        row(R.string.today_stocktake).performScrollTo().performClick()
        waitFor(text(R.string.stocktake_intro))
        row(R.string.plants).performClick()
        waitFor("Garden mint")
        row(R.string.today_stocktake).assertIsDisplayed()
        row(R.string.today_stocktake).performClick()
        waitFor(text(R.string.stocktake_intro))
        goBack()
        waitFor("Garden mint")
        row(R.string.today_stocktake).assertIsDisplayed()
        noPlantWrite()
    }

    @Test fun savedTodayWalkFindsItsPlantRowAndThenItsRoomRowWithoutScrolling() {
        val restore = StateRestorationTester(ui)
        start(restore = restore)
        fun id(n: Int) = TodayRecords.id(n)
        fun room(n: Int) = "Room " + n.toString().padStart(2, '0')
        val rooms = (1..25).map { n -> RawRecord.read(space, "places",
            """{"id":"${id(n)}","name":"${room(n)}"}""") }
        val each = (1..25).map { n -> RawRecord.read(space, "plants",
            """{"id":"${id(100+n)}","nickname":"One fern $n","placeId":"${id(n)}"}""") }
        val longRoom = (1..30).map { n -> RawRecord.read(space, "plants",
            """{"id":"${id(200+n)}","nickname":"Mint ${n.toString().padStart(2, '0')}","placeId":"${id(25)}"}""") }
        runBlocking { app.records.open().saveLocal(rooms + each + longRoom) }

        todayCard().performClick()
        waitFor(text(R.string.stocktake_intro))
        val roomRow = ui.scrollFar(hasText(room(25)))
        ui.onNode(roomRow).performClick()
        waitFor(text(R.string.stocktake_filter_unchecked))
        val plantRow = ui.scrollFar(hasText("Mint 30"))
        ui.onNode(plantRow).performClick()
        val plantMenu = hasContentDescription(text(R.string.plant_form_actions))
        ui.awaitNode(plantMenu)
        restore.emulateSavedInstanceStateRestore()
        ui.awaitNode(plantMenu)
        goBack()
        ui.assertKept(plantRow)
        goBack()
        ui.assertKept(roomRow)
        goBack()
        todayCard().assertIsDisplayed()
        noPlantWrite()
    }

    @Test fun moreAndSettingsOpenTheRealPagesAndReturnToTheirOwnRows() {
        start()
        tab(R.string.more)
        tap(R.string.today_stocktake)
        waitFor(text(R.string.stocktake_intro))
        row(R.string.more).performClick()
        ui.waitUntil(12_000) {
            ui.onAllNodes(hasText(text(R.string.today_stocktake)) and button).fetchSemanticsNodes().isNotEmpty()
        }
        row(R.string.today_stocktake).assertIsDisplayed()

        tap(R.string.tidy_up_title)
        waitFor(text(R.string.tidy_up_intro))
        tap(R.string.tidy_up_removed_title)
        waitFor(text(R.string.recently_removed_removed_empty))
        row(R.string.tidy_up_title).performClick()
        waitFor(text(R.string.tidy_up_intro))
        row(R.string.more).performClick()
        ui.waitUntil(12_000) {
            ui.onAllNodes(hasText(text(R.string.tidy_up_title)) and button).fetchSemanticsNodes().isNotEmpty()
        }
        row(R.string.tidy_up_title).assertIsDisplayed()

        tap(R.string.settings)
        tap(R.string.tidy_up_title)
        waitFor(text(R.string.tidy_up_intro))
        row(R.string.settings).performClick()
        waitFor(text(R.string.tidy_screen_your_data))
        row(R.string.tidy_up_title).assertIsDisplayed()

        tap(R.string.recently_removed_removed_title)
        waitFor(text(R.string.recently_removed_removed_empty))
        row(R.string.settings).performClick()
        waitFor(text(R.string.tidy_screen_your_data))
        row(R.string.recently_removed_removed_title).assertIsDisplayed()
        noPlantWrite()
    }

    @Test fun aHelperHasNoEditorEntry() = noEditorEntry(CollectionRole.Helper)
    @Test fun aViewerHasNoEditorEntry() = noEditorEntry(CollectionRole.Viewer)

    private fun noEditorEntry(role: CollectionRole) {
        start(role)
        todayCard().assertDoesNotExist()
        tab(R.string.plants)
        waitFor("Garden mint")
        row(R.string.today_stocktake).assertDoesNotExist()
        tab(R.string.more)
        // Every row of More is composed, even those below the fold.
        ui.onNodeWithText(text(R.string.rooms_title)).assertExists()
        row(R.string.today_stocktake).assertDoesNotExist()
        row(R.string.tidy_up_title).assertDoesNotExist()
        tap(R.string.settings)
        waitFor(text(R.string.appearance))
        row(R.string.tidy_up_title).assertDoesNotExist()
        row(R.string.recently_removed_removed_title).assertDoesNotExist()
        noPlantWrite()
    }
}

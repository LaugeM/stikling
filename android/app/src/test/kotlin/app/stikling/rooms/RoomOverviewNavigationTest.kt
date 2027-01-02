package app.stikling.rooms

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import app.stikling.*
import app.stikling.R
import app.stikling.core.model.SETTINGS_ID
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.CollectionRole
import app.stikling.plantform.KeepPage
import app.stikling.plants.PlantsScreen
import app.stikling.pots.PotHelperApplication
import app.stikling.pots.PotRoleApplication
import app.stikling.pots.PotViewerApplication
import app.stikling.reminders.reminderScope
import app.stikling.settings.LocalUnits
import app.stikling.settings.unitsOf
import app.stikling.today.TodayUi
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

internal class RoomOverviewEditorApplication : PotRoleApplication(CollectionRole.Editor)

/** The real tab host, room menu, plant filters and return stack. The member applications use offline fakes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RoomOverviewNavigationTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private fun text(id: Int) = app.getString(id)
    private fun id(n: Int) = "c0000000-0000-4000-8000-" + n.toString().padStart(12, '0')
    private val place = "Garden room / Upper shelf"

    @After fun finish() = runBlocking {
        app.sync.hidden()
        app.account.signOut()
        withTimeout(10_000) { reminderScope.coroutineContext[Job]!!.children.toList().forEach { it.join() } }
        app.records.close()
    }

    private fun start(role: CollectionRole? = null, inches: Boolean = false): Restart {
        val application = app
        ui.waitUntil(20_000) {
            ui.onAllNodes(isRoot()).fetchSemanticsNodes()
            application.sync.state.value.active?.let { it.role == role } == true
        }
        val active = requireNotNull(application.sync.state.value.active)
        fun record(kind: String, n: Int, fields: String) = RawRecord.read(active.space, kind, """{"id":"${id(n)}",$fields}""")
        val units = runBlocking {
            val store = application.records.open()
            if (inches) store.saveLocal(listOf(RawRecord.read(active.person, "settings",
                """{"id":"$SETTINGS_ID","lengths":"Inches","temperatures":"Fahrenheit","updatedAt":"2026-11-07T08:00:00Z"}""")))
            store.saveLocal(listOf(
                record("places", 1, """"name":"Garden room""""), record("places", 2, """"name":"Upper shelf","roomId":"${id(1)}""""),
                record("places", 3, """"name":"Empty room""""),
                record("plants", 11, """"nickname":"Sill fern","placeId":"${id(2)}""""),
                record("propagations", 11, """"nickname":"Sill cutting","placeId":"${id(2)}","startedOn":"2026-11-01""""),
                record("plants", 12, """"nickname":"Floor fern","placeId":"${id(1)}""""),
                record("plants", 13, """"nickname":"Gone fern","placeId":"${id(2)}","status":"Died""""),
                record("placeReadings", 14, """"placeId":"${id(1)}","day":"2026-11-07","time":"16:41","temperatureC":19.5,"lux":8000"""),
                record("placeReadings", 15, """"placeId":"${id(2)}","day":"2026-11-06","time":"13:05","lux":1076"""),
            ))
            application.unitsOf(active)
        }
        return Restart(ui).also { restart ->
            restart.show {
                val sync by application.sync.state.collectAsState()
                val view by application.collectionView.collectAsState()
                val plantTab = rememberSaveableStateHolder()
                CompositionLocalProvider(LocalUnits provides units) {
                    StiklingApp(application.account, TodayUi.Loading, sync, {}, view,
                        plants = { add, added -> plantTab.KeepPage(view.space.id) { PlantsScreen(application, view, add, added) } },
                        onStartRound = {}, systemColours = false, systemColoursAvailable = false, onSystemColoursChanged = {})
                }
            }
        }
    }

    private fun waitFor(matcher: SemanticsMatcher) = ui.awaitNode(matcher)
    private fun tab(title: Int) = ui.onNode(hasText(text(title)) and
        SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).performClick()
    private fun openRooms() {
        tab(R.string.more)
        val rooms = hasText(text(R.string.rooms_title)) and hasClickAction()
        waitFor(rooms)
        ui.onNode(rooms).performScrollTo().performClick()
        waitFor(hasText(text(R.string.map_home_title)) and hasClickAction())
    }
    private fun openRoom(name: String) {
        val row = hasText(name) and hasClickAction()
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(row)
        ui.onNode(row).performClick()
        waitFor(hasContentDescription(app.getString(R.string.rooms_more_about, if (name == "Upper shelf") place else name)))
    }
    private fun menu(name: String) {
        val more = hasContentDescription(app.getString(R.string.rooms_more_about, name))
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        waitFor(more)
        ui.onNode(more).performClick()
    }
    private fun showPlants() {
        val row = hasText(text(R.string.rooms_show_in_plants)) and hasText(text(R.string.rooms_show_in_plants_detail))
        ui.onNode(row).performScrollTo().performClick()
    }
    private fun about(label: Int) {
        val row = hasText(text(label)) and hasClickAction()
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(row)
        ui.onNode(row).performClick()
        ui.onNode(hasScrollToIndexAction()).performScrollToKey("about-content")
    }
    private fun findInList(matcher: SemanticsMatcher) {
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(matcher)
        ui.onNode(matcher).performScrollTo().assertIsDisplayed()
    }
    private fun back() = ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }

    @Test fun previousSearchAndStatusCannotHideTheSpotAndBackKeepsBothPages() {
        val restart = start()
        tab(R.string.plants)
        waitFor(hasSetTextAction())
        ui.onNode(hasSetTextAction()).performTextInput("unrelated search")
        ui.onNodeWithText(text(R.string.plants_gone)).performScrollTo().performClick()
        findInList(hasText(text(R.string.plants_no_match)))

        openRooms()
        openRoom("Garden room")
        openRoom("Upper shelf")
        menu(place)
        showPlants()
        val parent = hasText(app.getString(R.string.round_back_to, place)) and hasClickAction()
        waitFor(parent)
        val count = hasText("1 plant")
        findInList(count)
        findInList(hasText("Sill fern") and hasClickAction())
        ui.onAllNodesWithText("Floor fern").assertCountEquals(0)
        ui.onAllNodesWithText("Gone fern").assertCountEquals(0)
        ui.onNode(hasText("Sill fern") and hasClickAction()).performClick()
        waitFor(hasContentDescription("More about this plant"))
        back()
        // The list comes back where it was, which can be below the way back to the spot.
        val fern = hasText("Sill fern") and hasClickAction()
        waitFor(fern)
        findInList(parent)
        findInList(fern)
        restart.now()
        waitFor(fern)
        findInList(hasText("Sill fern") and hasClickAction())
        findInList(parent)
        ui.onNode(parent).performClick()
        waitFor(hasContentDescription(app.getString(R.string.rooms_more_about, place)))
        back()
        waitFor(hasContentDescription(app.getString(R.string.rooms_more_about, "Garden room")))
        tab(R.string.plants)
        waitFor(hasSetTextAction())
        ui.onNode(hasSetTextAction()).assertTextContains("unrelated search")
    }

    @Test @Config(application = PotViewerApplication::class)
    fun theSavedViewAndRoomLinkStaySeparateWhileTheProfileIncludesTheAwayParent() {
        start(CollectionRole.Viewer)
        val space = requireNotNull(app.sync.state.value.active).space
        fun record(kind: String, n: Int, fields: String) = RawRecord.read(space, kind, """{"id":"${id(n)}",$fields}""")
        runBlocking {
            app.records.open().saveLocal(listOf(
                record("places", 4, """"mergedIntoId":"${id(2)}","deletedAt":"2026-11-07T08:00:00Z""""),
                record("plants", 16, """"nickname":"Ribbon fern","placeId":"${id(4)}","parentPlantId":"${id(17)}""""),
                record("plants", 17, """"nickname":"Away parent","tags":["rIbBoN"],"placeId":"${id(2)}","livesElsewhere":true"""),
                record("savedViews", 18, """"name":"Tagged shelf","filters":"room=${id(1)}&spot=${id(4)}&tag=Ribbon""""),
            ))
        }

        val saved = hasText("Tagged shelf") and hasClickAction()
        val child = hasText("Ribbon fern") and hasClickAction()
        val parent = hasText("Away parent") and hasText(text(R.string.plant_page_parent)) and hasClickAction()
        val backToShelf = hasText(app.getString(R.string.round_back_to, place)) and hasClickAction()
        tab(R.string.plants)
        waitFor(hasSetTextAction())
        findInList(saved)
        ui.onNode(saved).performClick().assertIsSelected()
        findInList(hasText("0 plants"))
        findInList(hasText(text(R.string.plants_no_match)))

        // An away-only tag stays picked in its saved spelling and can be removed in the normal filter.
        val tags = hasText(app.getString(R.string.list_value, text(R.string.list_tags), "Ribbon")) and hasClickAction()
        findInList(tags)
        ui.onNode(tags).performClick()
        val pickedTag = hasText("Ribbon") and isToggleable()
        ui.onNode(pickedTag).assertIsOn().performClick()
        findInList(hasText("2 plants"))
        findInList(saved)
        ui.onNode(saved).assertIsNotSelected().performClick()
        findInList(hasText("0 plants"))

        openRooms()
        openRoom("Garden room")
        openRoom("Upper shelf")
        menu(place)
        showPlants()
        waitFor(backToShelf)
        findInList(hasText("2 plants"))
        findInList(saved)
        ui.onNode(saved).assertIsNotSelected()
        findInList(hasText("Sill fern") and hasClickAction())
        findInList(child)
        ui.onNode(child).performClick()
        waitFor(hasContentDescription("More about this plant"))
        val about = hasText(text(R.string.plant_page_about)) and hasClickAction()
        findInList(about)
        ui.onNode(about).performClick()
        findInList(parent)
        ui.onNode(parent).performClick()
        val heading = hasText("Away parent") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)
        waitFor(heading)
        back()
        waitFor(hasContentDescription("More about this plant"))
        findInList(parent)
        back()
        waitFor(backToShelf)
        findInList(hasText("2 plants"))

        // A pull removes the linked place while the page is open. An unrelated plant still exists.
        fun refreshSpot(fields: String) {
            runBlocking { app.records.open().saveLocal(listOf(record("places", 2, fields))) }
            app.collectionView.value = CollectionView(space, app.collectionView.value.revision + 1)
        }
        refreshSpot(""""deletedAt":"2026-12-01T10:00:00Z"""")
        waitFor(hasText("0 plants"))
        findInList(hasText(text(R.string.rooms_gone)) and hasClickAction())
        findInList(hasText(text(R.string.plants_no_match)))
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        refreshSpot(""""name":"Upper shelf","roomId":"${id(1)}"""")
        waitFor(backToShelf)
        findInList(hasText("2 plants"))
        back()
        waitFor(hasContentDescription(app.getString(R.string.rooms_more_about, place)))

        tab(R.string.plants)
        waitFor(hasSetTextAction())
        findInList(saved)
        ui.onNode(saved).assertIsSelected()
        findInList(hasText("0 plants"))
        findInList(tags)
    }

    private fun readAs(role: CollectionRole, inches: Boolean) {
        val restart = start(role, inches)
        openRooms()
        openRoom("Upper shelf")
        // A reader can see both typed cards and use the read menu, but not start a round.
        val round = hasText(text(R.string.rooms_go_round)) and hasClickAction()
        if (role == CollectionRole.Viewer) ui.onNode(round).assertDoesNotExist() else findInList(round)
        findInList(hasText("Sill fern") and hasClickAction())
        findInList(hasText("Sill cutting") and hasClickAction())
        about(R.string.rooms_about_spot)
        val light = hasText(text(R.string.r7_readinglight)) and hasText(if (inches) "100 fc" else "1,076 lux") and
            hasText("13:05", substring = true) and hasText(text(R.string.room_readings_reading_guess_low))
        val temp = hasText(text(R.string.r7_readingtemperature)) and hasText(if (inches) "67,1 °F" else "19.5 °C") and
            hasText(text(R.string.rooms_reading_from_room))
        waitFor(light)
        findInList(light)
        findInList(temp)
        val missing = hasText(text(R.string.r7_readinghumidity)) and hasText(text(R.string.rooms_no_reading))
        findInList(missing)
        ui.onAllNodesWithText("16:41", substring = true).assertCountEquals(0)
        if (inches) {
            // At 200 % the three cards stack. Check actual measured lines rather than hasVisualOverflow.
            val caption = text(R.string.rooms_reading_from_room)
            val layout = mutableListOf<TextLayoutResult>()
            ui.onNodeWithText(caption, useUnmergedTree = true).fetchSemanticsNode()
                .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layout)
            val result = layout.single()
            assertFalse(result.didOverflowHeight)
            assertTrue(result.lineCount > 0)
            for (i in 0 until result.lineCount) {
                assertFalse(result.isLineEllipsized(i))
                assertTrue(result.getLineRight(i) - result.getLineLeft(i) <= result.size.width + 1)
            }
        }
        menu(place)
        ui.onAllNodesWithText(text(R.string.rooms_rename)).assertCountEquals(0)
        showPlants()
        waitFor(hasText(app.getString(R.string.round_back_to, place)))
        findInList(hasText("Sill fern") and hasClickAction())
        ui.onAllNodesWithText("Sill cutting").assertCountEquals(0)
        ui.onAllNodesWithText(text(R.string.plant_form_add)).assertCountEquals(0)
        back()
        waitFor(hasContentDescription(app.getString(R.string.rooms_more_about, place)))
        restart.turn()
        waitFor(hasContentDescription(app.getString(R.string.rooms_more_about, place)))
        ui.onNode(hasScrollToIndexAction()).performScrollToKey("about-content")
        waitFor(light)
        findInList(temp)
    }

    @Test @Config(application = PotViewerApplication::class)
    fun viewerUsesTheRoomMenuAndSeesOwnLightBorrowedTemperatureAndMissingHumidity() =
        readAs(CollectionRole.Viewer, inches = false)

    @Test @Config(application = PotHelperApplication::class, qualifiers = "da-rDK-w360dp-h720dp", fontScale = 2f)
    fun helperReadsTheDanishTilesInFootCandlesAndFahrenheitAtDoubleType() = readAs(CollectionRole.Helper, inches = true)

    @Test @Config(application = RoomOverviewEditorApplication::class)
    fun emptyRoomOpensAnEmptyEditableListAndDoesNotFallBackToAllPlants() {
        val restart = start(CollectionRole.Editor)
        openRooms()
        openRoom("Empty room")
        about(R.string.rooms_about_room)
        val hint = app.getString(R.string.room_readings_readings_hint, "Empty room")
        waitFor(hasText(hint))
        findInList(hasText(hint))
        ui.onAllNodesWithText(text(R.string.rooms_no_reading)).assertCountEquals(0)
        menu("Empty room")
        ui.onNodeWithText(text(R.string.rooms_rename)).assertExists()
        showPlants()
        waitFor(hasText(app.getString(R.string.round_back_to, "Empty room")))
        findInList(hasText(text(R.string.plants_no_match)))
        restart.now()
        waitFor(hasText(app.getString(R.string.round_back_to, "Empty room")))
        findInList(hasText(text(R.string.plants_no_match)))
        ui.onAllNodesWithText("Sill fern").assertCountEquals(0)
        back()
        waitFor(hasContentDescription(app.getString(R.string.rooms_more_about, "Empty room")))
    }
}

package app.stikling.maps

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.maps.*
import app.stikling.core.rooms.RoomMapReader
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Use the real profile buttons, map controls, home marker and navigation stack, not a prebuilt Home link. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RoomMapHomeNavigationTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private fun text(id: Int, vararg args: Any) = ui.activity.getString(id, *args)
    private fun button(label: String) = hasText(label) and hasClickAction()
    private fun heading(label: String) = hasText(label) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)
    private fun waitFor(matcher: SemanticsMatcher) = ui.waitUntil(20_000) {
        ui.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
    }
    private fun tap(id: Int) {
        val wanted = button(text(id))
        waitFor(wanted)
        ui.onNode(wanted).performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
    }
    private fun list() = ui.onNode(hasScrollToIndexAction())

    @After fun close() = runBlocking { app.records.close() }

    private fun journey(cutting: Boolean, throughFigure: Boolean = false) {
        val original = if (cutting) "Window ivy" else "Garden fern"
        val space = MainSpaces.collection
        runBlocking {
            app.records.open().saveLocal(listOf(
                mapRoom(1, "Hall"), mapRoom(0, "Kitchen"),
                RawRecord.read(space, "places", """{"id":"${mid(3)}","name":"Upper shelf","roomId":"${mid(1)}"}"""),
                // Text journey: same shelf AND id. Figure journey: same id, different rooms (Kitchen sorts first).
                RawRecord.read(space, "plants", """{"id":"${mid(if (throughFigure) 5 else 6)}","nickname":"Garden fern","placeId":"${mid(3)}"}"""),
                RawRecord.read(space, "plants", """{"id":"${mid(if (throughFigure) 6 else 5)}","nickname":"Kitchen mint","placeId":"${mid(0)}"}"""),
                RawRecord.read(space, "propagations",
                    """{"id":"${mid(6)}","nickname":"Window ivy","startedOn":"2026-03-01","placeId":"${mid(3)}"}"""),
            ))
        }

        val tab = text(if (cutting) R.string.propagate else R.string.plants)
        ui.onNode(hasText(tab) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).performClick()
        waitFor(hasText(text(if (cutting) R.string.prop_list_search_label else R.string.plants_search)))
        list().performScrollToNode(button(original))
        ui.onNode(button(original)).performClick()
        waitFor(heading(original))
        if (cutting) list().performScrollToKey("room-map") else {
            list().performScrollToKey("about")
            tap(R.string.plant_page_about)
        }
        tap(R.string.map_show_on_map)
        waitFor(heading(text(R.string.map_title, "Hall")))
        val open = if (cutting) R.string.map_open_cutting else R.string.map_open_plant
        ui.onNode(button(text(open))).assertExists()
        tap(R.string.map_whole_room)

        if (cutting) {
            // The currently open card is now a different species AND type. Turning
            // unzooms the drawing but does not close that card.
            ui.onNode(button("Upper shelf")).performScrollTo().performClick()
            ui.onNode(button("Garden fern")).performScrollTo().performClick()
            tap(R.string.map_turn)
            ui.onNode(button(text(R.string.map_open_plant))).assertExists()
        }
        tap(R.string.map_whole_home)
        val marker = text(R.string.map_home_is_in, original, "Hall / Upper shelf")
        waitFor(hasText(marker))
        ui.onNodeWithText(marker).performScrollTo().assertIsDisplayed()
        val layouts = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText(marker, useUnmergedTree = true).fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
        val layout = layouts.single()
        assertTrue(layout.lineCount > 0)
        assertFalse(layout.didOverflowHeight)
        for (i in 0 until layout.lineCount) {
            assertFalse(layout.isLineEllipsized(i))
            assertTrue(layout.getLineRight(i) - layout.getLineLeft(i) <= layout.size.width + 1)
        }

        if (throughFigure) {
            tap(R.string.map_view_flat)
            val book = runBlocking { RoomMapReader(app.records.open(), space, TimeZone.UTC).load("en") }
            val rooms = book.home()
            val ivy = MapSubject(mid(6), true)
            val tiles = homeTiles(book, rooms, ivy.id, ivy.cutting)
            ui.onNodeWithContentDescription(text(R.string.map_home_row_detail)).performScrollTo().performTouchInput {
                val map = projectMap(tiles, rooms.maxOf { it.box.x + it.box.width }, rooms.maxOf { it.box.y + it.box.depth },
                    .5, MapView.Flat, 0, width.toFloat(), height.toFloat())
                val points = map.faces.single { it.hit == MapHit(mid(1), ivy) }.points
                click(Offset(points.map { it.x }.average().toFloat(), points.map { it.y }.average().toFloat()))
            }
        } else tap(R.string.map_home_show_in_room)
        waitFor(heading(text(R.string.map_title, "Hall")))
        tap(open)
        waitFor(hasScrollToIndexAction())
        list().performScrollToNode(heading(original))
        ui.onNode(heading(original)).assertIsDisplayed()
        ui.onAllNodes(button(text(open))).assertCountEquals(0)
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitFor(heading(text(R.string.map_title, "Hall")))
        ui.onNode(button(text(open))).performScrollTo().assertIsDisplayed()
    }

    @Test fun tappingTheVisibleCuttingInHallDoesNotOpenKitchenMintWithTheSameId() = journey(true, throughFigure = true)

    @Test fun fromThePlantProfileWholeHomeCanFindAndReopenTheSamePlant() = journey(false)

    @Test @Config(qualifiers = "da-rDK-w360dp-h720dp-port", fontScale = 2f)
    fun lookingAtAnotherPlantStillBringsTheOpeningCuttingHomeAtDoubleText() = journey(true)
}

package app.stikling.rooms

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import app.stikling.*
import app.stikling.R
import app.stikling.core.lights.RoomMeasure
import app.stikling.core.plantform.PlantFormUnits
import app.stikling.core.rooms.RoomReader
import app.stikling.core.storage.*
import app.stikling.settings.LocalUnits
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

/** Actual room entry, and the same projection presented at large text to someone with read access. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w393dp-h852dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RoomCurveScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private fun id(n: Int) = "c6000000-0000-4000-8000-" + n.toString().padStart(12, '0')
    private fun record(kind: String, n: Int, fields: String) =
        RawRecord.read(MainSpaces.collection, kind, """{"id":"${id(n)}",$fields}""")

    private fun seed() = runBlocking {
        val records = app.records.open()
        records.saveLocal(listOf(
            record("places", 1, """"name":"Shelf room""""),
            record("plants", 2, """"placeId":"${id(1)}","nickname":"Fern","likesLight":"Medium""""),
        ) + (1..3).map { day ->
            record("placeReadings", 20 + day, """"day":"2026-10-0$day","placeId":"${id(1)}","lux":${2000 * day},"temperatureC":${20 + day},"notes":"reading-$day"""")
        })
        records
    }

    private fun await(matcher: SemanticsMatcher) {
        ui.waitUntil(10_000) { ui.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
    }

    @After fun close() { runBlocking { app.records.close() } }

    @Test fun identicalValuesOnTheSameDateInDifferentYearsHaveDistinctButtons() {
        val store = seed()
        val room = runBlocking {
            store.saveLocal(listOf(record("placeReadings", 19,
                """"day":"2025-10-02","placeId":"${id(1)}","lux":4000""")))
            RoomReader(store, MainSpaces.collection, TimeZone.UTC).page(id(1), "en", withReadings = true)!!
        }
        val curves = room.climate!!.curves
        var opened: String? = null
        ui.activityRule.scenario.onActivity {
            it.setContent { StiklingTheme { RoomCurve(room.place.id, room.place.name, curves) { opened = it } } }
        }
        ui.onNodeWithText("Readings on the curve").performClick()
        ui.onNodeWithText("4,000 lux on 2 Oct 2026").assertHasClickAction()
        ui.onNodeWithText("4,000 lux on 2 Oct 2025").performClick()
        ui.runOnIdle { assertEquals(id(19), opened) }
    }

    @Test fun roomDotOpensTheExactExistingReadingAndCancelReturnsToTheChart() {
        val records = seed()
        val before = runBlocking { records.list(MainSpaces.collection, "placeReadings").map { it.json } }
        ui.activityRule.scenario.onActivity { it.setContent { StiklingTheme { RoomsWithPages(CollectionView()) {} } } }
        await(hasText("Shelf room"))
        ui.onNodeWithText("Shelf room").performClick()
        await(hasText("About the room"))
        ui.onNodeWithText("About the room").performScrollTo().performClick()
        val plot = hasContentDescription("Light in Shelf room: 3 readings", substring = true)
        await(plot)
        // The middle day and value are both halfway across the plot.
        ui.onNode(plot).performScrollTo().performTouchInput { click(center) }
        await(hasText("reading-2") and hasSetTextAction())
        ui.onNodeWithText("Cancel").performScrollTo().performClick()
        await(plot)
        ui.onNodeWithText("Readings on the curve").performScrollTo().performClick()
        val point = hasText("4,000 lux on", substring = true) and hasClickAction()
        await(point)
        ui.onNode(point).performClick()
        await(hasText("reading-2") and hasSetTextAction())
        ui.onNodeWithText("Cancel").performScrollTo().performClick()
        await(plot)
        ui.onAllNodes(hasText("reading-2") and hasSetTextAction()).assertCountEquals(0)
        assertEquals(before, runBlocking { records.list(MainSpaces.collection, "placeReadings").map { it.json } })
    }

    @Test
    @Config(qualifiers = "da-rDK-w320dp-h740dp", fontScale = 2f)
    fun talkBackNamesTheBandAndAReadOnlyListHasNoEditActionsInInches() {
        val store = seed()
        val room = runBlocking { RoomReader(store, MainSpaces.collection, TimeZone.UTC).page(id(1), "da", withReadings = true)!! }
        val curves = room.climate!!.curves
        assertEquals(listOf(RoomMeasure.Light, RoomMeasure.Temperature), curves.map { it.measure })
        ui.activityRule.scenario.onActivity {
            it.setContent { StiklingTheme { CompositionLocalProvider(LocalUnits provides PlantFormUnits(inches = true, fahrenheit = true)) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    RoomCurve(room.place.id, room.place.name, curves, edit = null)
                }
            } } }
        }
        val bandText = "Båndet viser hvor meget lys planterne her kan lide. 200 fc – 500 fc"
        val image = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Image)
        ui.onNode(image and hasContentDescription(bandText, substring = true)).assertExists()
        val results = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText(bandText, useUnmergedTree = true).fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
        val text = results.single()
        assertTrue(text.lineCount > 1)
        assertFalse(text.didOverflowHeight)
        for (i in 0 until text.lineCount) {
            assertFalse(text.isLineEllipsized(i))
            assertTrue(text.getLineRight(i) - text.getLineLeft(i) <= text.size.width + 1)
        }
        ui.onNodeWithText("Målinger på kurven").performScrollTo().performClick()
        ui.onNodeWithText("372 fc den", substring = true).assertHasNoClickAction()
        ui.onNodeWithText(ui.activity.getString(R.string.st_history_close)).performClick()
        ui.onNode(hasText("Temperatur") and hasClickAction()).performScrollTo().performClick()
        ui.onNode(image and hasContentDescription("73,4 °F", substring = true)).assertExists()
        ui.onNodeWithText(bandText).assertDoesNotExist()
    }
}

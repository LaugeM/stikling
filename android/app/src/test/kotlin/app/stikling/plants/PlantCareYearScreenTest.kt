package app.stikling.plants

import android.view.ViewGroup
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import app.stikling.ActiveRecords
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.core.plants.*
import app.stikling.core.storage.RawRecord
import java.time.LocalDate as JavaDay
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w360dp-h800dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlantCareYearScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    @After fun close() { runBlocking { app.records.close() } }

    @Test fun actualPlantRouteShowsCareForThatPlantOnlyAndCanOpenItsMonth() {
        val active = ActiveRecords()
        val plant = "ae000000-0000-4000-8000-000000000001"
        val day = JavaDay.now().minusDays(1)
        runBlocking {
            app.records.open().saveLocal(listOf(
                RawRecord.read(active.space, "plants", """{"id":"$plant","nickname":"Calendar fern"}"""),
                RawRecord.read(active.space, "careLogs", """{"id":"ae000000-0000-4000-8000-000000000002","plantId":"$plant","occurredOn":"$day","kind":"Watered"}"""),
            ))
        }
        ui.activityRule.scenario.onActivity { it.setContent { StiklingTheme {
            PlantPageRoute(app, plant, active, 0L, PlantLinks({}, R.string.plants_back, {}, {}, {}))
        } } }
        ui.waitUntil(20_000) { ui.onAllNodesWithText("Calendar fern").fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasScrollToIndexAction()).performScrollToKey("care-calendar")
        ui.onNodeWithText("Last 12 months: watered 1 time, fed 0 times, 0 meter readings").assertExists()
        val month = ui.onNode(hasContentDescription("1 day with care", substring = true))
        month.assertHasClickAction().performClick()
        ui.onNode(hasText(": watered", substring = true) and !hasText("Last 12 months:", substring = true)).assertExists()
    }

    @Test @Config(qualifiers = "da-rDK-w320dp-h740dp")
    fun atDoubleTypeTheSummaryWrapsAndOnlyOneMonthOpensIncludingAfterRestore() {
        val jan = LocalDate(2026,1,1)
        val mar = LocalDate(2026,3,1)
        val calendar = PlantCareCalendar(listOf(
            CareCalendarMonth(mar, listOf(CareCalendarDay(mar, CareDayMark.Fed, false))),
            CareCalendarMonth(LocalDate(2026,2,1), emptyList()),
            CareCalendarMonth(jan, listOf(CareCalendarDay(jan, CareDayMark.Reading, false))),
        ), 1, 1, 1)
        val restore = StateRestorationTester(ui)
        ui.activityRule.scenario.onActivity { it.findViewById<ViewGroup>(android.R.id.content).removeAllViews() }
        restore.setContent { StiklingTheme {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                Column(Modifier.verticalScroll(rememberScrollState())) { PlantCareYear(calendar, "plant-a") }
            }
        } }
        val summary = "Seneste 12 måneder: vandet 1 gang, gødet 1 gang, 1 fugtmåling"
        ui.onNodeWithText(summary).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { get ->
            val results = mutableListOf<TextLayoutResult>()
            assertTrue(get(results))
            val text = results.single()
            assertTrue(text.lineCount > 1)
            assertFalse(text.didOverflowHeight)
            for (line in 0 until text.lineCount) {
                assertFalse(text.isLineEllipsized(line))
                assertTrue(text.getLineRight(line) - text.getLineLeft(line) <= text.size.width + 1)
            }
        }
        ui.onNodeWithContentDescription("0 dage med pleje", substring = true).assertHasNoClickAction()
        val buttons = ui.onAllNodes(hasContentDescription("1 dag med pleje", substring = true) and hasClickAction())
        buttons[0].performScrollTo().performClick()
        ui.onNodeWithText(": gødet", substring = true).assertExists()
        buttons[1].performScrollTo().performClick()
        ui.onNodeWithText(": måling", substring = true).assertExists()
        ui.onNodeWithText(": gødet", substring = true).assertDoesNotExist()
        restore.emulateSavedInstanceStateRestore()
        ui.onNodeWithText(": måling", substring = true).assertExists()
        buttons[1].performScrollTo().performClick()
        ui.onNodeWithText(": måling", substring = true).assertDoesNotExist()
    }
}

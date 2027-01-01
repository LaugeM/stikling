package app.stikling.week

import androidx.compose.runtime.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.activity.compose.setContent
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.MainActivity
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import org.junit.After
import app.stikling.core.settings.DateStyle
import app.stikling.core.care.*
import app.stikling.core.model.*
import app.stikling.core.today.*
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import kotlinx.datetime.DateTimeUnit
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WeekBodyTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private var drawn by mutableStateOf(true)
    private var registry by mutableStateOf(SaveableStateRegistry(null) { true })

    private fun show(content: @Composable () -> Unit) {
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                if (drawn) CompositionLocalProvider(LocalSaveableStateRegistry provides registry) {
                    StiklingTheme { content() }
                }
            }
        }
    }

    private fun restore() {
        val kept = ui.runOnIdle { registry.performSave() }
        ui.runOnIdle { drawn = false }
        ui.runOnIdle { registry = SaveableStateRegistry(kept) { true }; drawn = true }
    }
    @After fun finish() { (ui.activity.application as StiklingApplication).sync.hidden() }
    val today = LocalDate(2026, 4, 20)
    private val plant = Plant("p1", nickname = "Fern")
    private val care = CareInterval("i1", kind = CareKind.Rotated)
    private fun day(offset: Int) = today.plus(offset, DateTimeUnit.DAY).let { d -> WeekDay(d, emptyList(),
        CareIntervals.group(listOf(IntervalItem(care,plant,null,d,d,null,"Rotate")), "en"), false) }
    private val forecast = WeekRead(today, week = WeekPageData(listOf(day(1)), true, emptyMap()))

    @Test fun bothCalendarsOpenFromTheActualMoreMenu() {
        fun waitForPage(text: String) = ui.waitUntil(10_000) {
            ui.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText("More").performClick()
        ui.onNodeWithText("The week ahead").performScrollTo().performClick()
        waitForPage("Nothing is due over the next week.")
        ui.activityRule.scenario.recreate()
        waitForPage("Nothing is due over the next week.")
        // The way back on the page has the same name as the tab, which is last
        ui.onAllNodesWithText("More").onLast().performClick()
        ui.onNodeWithText("Flowering").performScrollTo().performClick()
        waitForPage("Nothing has flowered yet")
    }

    @Test fun theWeekHeadingAndOpenSheetUseThePersonalDateOrder() {
        val read = WeekRead(today, week = WeekPageData(listOf(day(2)), true, emptyMap(), DateStyle.MonthFirst))
        show { WeekBody(read, false, "en", true, "guest", false, false, false, null,
            {}, {}, {}, {}, {}, clear = {}, mark = {}, undo = {}) }
        ui.onNodeWithText("Wednesday, April 22").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Mark day as done").performScrollTo().performClick()
        ui.onNodeWithText("Mark Wednesday, April 22 as done?")
            .performScrollTo().assertIsDisplayed()
    }

    @Test @Config(qualifiers = "da-rDK-w720dp-h360dp", fontScale = 2f)
    fun floweringAcrossTheYearShowsTheChosenDateInThePlantLink() {
        val rows = FloweringCalendarRules.build(listOf(plant),
            listOf(FloweringMark("m1", plant.id, FloweringStage.InFlower, LooseDate("2026-12-31"))),
            LocalDate(2027, 1, 1), "da")
        val read = WeekRead(LocalDate(2027, 1, 1), flowers = rows, dateStyle = DateStyle.YearFirst)
        var opened = ""
        show { WeekBody(read, true, "da", false, "guest", false, false, false, null,
            {}, {}, { opened = it }, {}, {}, clear = {}, mark = {}, undo = {}) }
        ui.onNode(hasText("Fern") and hasText("2026-12-31", substring = true) and hasClickAction())
            .performScrollTo().assertIsDisplayed().performClick()
        assertEquals(plant.id, opened)
    }

    @Test @Config(qualifiers = "da-rDK-w360dp-h640dp", fontScale = 2f)
    fun stackedListSkipsEmptyDatesAndKeepsTheAwayDayWithoutALoggingButton() {
        val empty = WeekDay(today, emptyList(), emptyList(), false)
        val away = empty.copy(day = today.plus(2, DateTimeUnit.DAY), away = true)
        val read = WeekRead(today, WeekPageData(listOf(empty, day(1), away), false, emptyMap()))
        show { WeekBody(read, false, "da", false, "guest", false, false, false, null,
            {}, {}, {}, {}, {}, clear = {}, mark = {}, undo = {}) }
        ui.onNodeWithText("Intet").assertDoesNotExist()
        ui.onNodeWithText("I morgen").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Væk eller stille tid", substring = true).performScrollTo().assertIsDisplayed()
        ui.onAllNodesWithText("Markér dagen som klaret").assertCountEquals(1)
    }

    @Test fun noItemsInTheVisibleWeekOffersCareIntervalsInsteadOfEmptyPanels() {
        val eighth = day(7)
        val read = WeekRead(today, WeekPageData(WeekPageRules.columns(listOf(eighth), today), true, emptyMap()))
        var opened = false
        show { WeekBody(read, false, "en", true, "guest", false, false, false, null,
            {}, {}, {}, {}, { opened = true }, clear = {}, mark = {}, undo = {}) }
        ui.onNodeWithText("Nothing is due over the next week.", substring = true).assertExists()
        ui.onNodeWithText("Mark day as done").assertDoesNotExist()
        ui.onNodeWithText("Care intervals").performScrollTo().performClick()
        assertTrue(opened)
    }

    @Test fun emptyShowsCareLinkAndReadErrorCanBeRetried() {
        var retries = 0
        var opened = 0
        show { WeekBody(WeekRead(today, WeekPageData(emptyList(),false,emptyMap())), false, "en",
            false,"guest",true,false,false,null, { retries++ },{}, {}, {},{ opened++ }, clear={},mark={},undo={}) }
        ui.onNodeWithText("Try again").performClick()
        ui.onNodeWithText("Care intervals").performScrollTo().performClick()
        ui.onNodeWithText("Going away?").assertDoesNotExist()
        assertEquals(1,retries); assertEquals(1,opened)
    }

    @Test fun aRestoredSheetKeepsItsWholeDraftAndAFailedSaveCanBeRetried() {
        var failed by mutableStateOf(false)
        var saving by mutableStateOf(false)
        val sent = mutableListOf<WeekDraft>()
        show { WeekBody(forecast,false,"en",true,"guest",false,failed,saving,null,
            {},{}, {}, {},{}, clear={ failed=false },mark={ sent.add(it); failed=true },undo={}) }
        ui.onNodeWithText("Mark day as done").performScrollTo().performClick()
        ui.onNode(isToggleable()).assertIsOn().performClick()
        ui.onNodeWithText("Log 0").assertIsNotEnabled()
        restore()
        ui.onNode(isToggleable()).assertIsOff().performClick()
        ui.onNodeWithText("Log 1").performScrollTo().performClick()
        ui.onNodeWithText("Couldn't log that.", substring=true).assertExists()
        ui.onNodeWithText("Log 1").performClick()
        assertEquals(sent[0], sent[1])
        ui.runOnIdle { saving=true }
        ui.onNodeWithText("Log 1").assertIsNotEnabled()
        ui.onNodeWithText("Cancel").assertIsNotEnabled()
    }

    @Test fun floweringShowsBudWithPartialDateAndNeverShowsAnEditorAction() {
        val r = FloweringCalendarRows(emptyList(),listOf(FloweringCurrentRow(plant, LooseDate("2025"))),
            5, emptyList(), (1..12).map { FloweringMonthRows(it, emptyList()) })
        var opened = ""
        show { WeekBody(WeekRead(today,flowers=r),true,"en",false,"guest",false,false,false,null,
            {},{}, {opened=it},{},{},clear={},mark={},undo={}) }
        ui.onNodeWithText("In bud since 2025").assertExists()
        ui.onNodeWithText("Fern").performClick()
        assertEquals("p1", opened)
        ui.onNodeWithText("Mark day as done").assertDoesNotExist()
        ui.onNodeWithText("Through the year").assertDoesNotExist()
    }

    @Test @Config(qualifiers="en-rGB-w720dp-h360dp", fontScale=2f)
    fun enlargedLandscapeCanReachActionsAndCancelAsksBeforeDroppingTheDraft() {
        show { WeekBody(forecast,false,"en",true,"guest",false,false,false,null,
            {},{}, {},{},{},clear={},mark={},undo={}) }
        ui.onNodeWithText("Mark day as done").performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        ui.onNode(isToggleable()).performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        ui.onNodeWithText("Cancel").performScrollTo().performClick()
        ui.onNodeWithText("Log 0").assertExists()
        ui.onNodeWithText("Leave without saving?",substring=true).assertExists()
    }

    @Test
    @Config(qualifiers = "da-rDK-w360dp-h640dp-night", fontScale = 2f)
    fun danishCalendarShowsTheNextMonthAndTheYearsOnThePlantLink() {
        val history = listOf(FloweringMonthRow(plant, listOf(2023, 2024, 2025)))
        val rows = FloweringCalendarRows(emptyList(), emptyList(), 5, history,
            (1..12).map { FloweringMonthRows(it, if (it == 5) history else emptyList()) })
        var opened = ""
        show {
            WeekBody(WeekRead(today, flowers = rows), true, "da", false, "guest", false, false, false, null,
                {}, {}, { opened = it }, {}, {}, clear = {}, mark = {}, undo = {})
        }
        ui.onNodeWithText("Blomstrer som regel i maj").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("april").assertIsSelected()
        val links = ui.onAllNodes(hasText("Fern") and hasText("i 2023, 2024 og 2025") and hasClickAction())
        links.assertCountEquals(2)
        links[1].performScrollTo().performClick()
        assertEquals(plant.id, opened)
    }

    @Test fun emptyCalendarShowsHelp() {
        val r = FloweringCalendarRows(emptyList(),emptyList(),5,emptyList(),emptyList())
        var helped = false
        show { WeekBody(WeekRead(today,flowers=r),true,"en",false,"guest",false,false,false,null,
            {},{}, {},{},{},clear={},mark={},undo={}, help = { helped = true }) }
        ui.onNodeWithText("Nothing has flowered yet").assertExists()
        ui.onNodeWithText("More about flowering in Help").performScrollTo().assertIsDisplayed().performClick()
        assertEquals(true, helped)
    }
}

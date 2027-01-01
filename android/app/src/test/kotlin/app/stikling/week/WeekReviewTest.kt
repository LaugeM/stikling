package app.stikling.week

import androidx.activity.compose.setContent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.stikling.MainActivity
import app.stikling.StiklingApplication
import app.stikling.StiklingTheme
import app.stikling.core.care.*
import app.stikling.core.model.Plant
import app.stikling.core.storage.*
import app.stikling.core.today.*
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.time.Clock
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.*
import kotlinx.serialization.json.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Go through the calendar the person actually uses, with invented plants in the test store. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WeekReviewTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private val space = MainSpaces.collection
    private val today get() = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).date
    private fun id(n: Int) = "bcbcbc01-1234-4567-89ab-" + n.toString().padStart(12, '0')
    private fun row(kind: String, n: Int, fields: String, dest: RecordSpace = space) = runBlocking {
        app.records.open().saveLocal(listOf(RawRecord.read(dest, kind, """{"id":"${id(n)}",$fields}""")))
    }
    private fun seedPlant(n: Int, name: String, extra: String = "") = row("plants", n,
        """"nickname":"$name","status":"Active","createdAt":"2000-01-02T12:00:00Z"$extra""")
    private fun interval(type: String, extra: String = "") = row("careIntervals", 20,
        """"kind":"$type","startsOn":"2000-01-02","every":28,"unit":"Days"$extra""")
    private fun liveLogs() = runBlocking {
        app.records.open().list(space, "careLogs").filter { it.data["deletedAt"].let { d -> d == null || d == JsonNull } }
    }
    private fun seen(label: String) = ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
    private fun await(label: String) = ui.waitUntil(15_000) { seen(label) }
    private fun click(label: String) {
        ui.waitUntil(15_000) { ui.onAllNodes(hasText(label) and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        // The way back on the page has the same name as the tab, which is last
        if (label == "More") ui.onAllNodesWithText(label).onLast().performClick()
        else ui.onNodeWithText(label).performScrollTo().performClick()
    }
    private fun enterWeek() {
        ui.waitUntil(15_000) { app.sync.state.value.active != null }
        click("More")
        click("The week ahead")
    }
    private fun askFirstDay() {
        await("Mark day as done")
        ui.onAllNodesWithText("Mark day as done").onFirst().performScrollTo().performClick()
    }
    @After fun finish() {
        app.sync.hidden()
        runBlocking { app.records.close() }
    }

    @Test fun moreWeekOpensThePlantFromItsCareDayAndReturnsWithoutLogging() {
        val name = "Window fern"
        val start = today
        val due = start.plus(3, DateTimeUnit.DAY).toJavaLocalDate()
        seedPlant(1, name)
        row("careIntervals", 20, """"kind":"Rotated","startsOn":"$start","every":3,"unit":"Days"""")
        val before = liveLogs().associate { it.key.id to it.data }
        enterWeek()
        await(name)
        ui.onNodeWithText(due.format(DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.ENGLISH)))
            .performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Nothing").assertDoesNotExist()
        ui.onNode(hasText(name) and hasClickAction()).performScrollTo().performClick()
        val back = hasContentDescription("The week ahead") and hasClickAction()
        val heading = hasText(name) and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)
        ui.waitUntil(15_000) {
            ui.onAllNodes(back).fetchSemanticsNodes().isNotEmpty() &&
                ui.onAllNodes(heading).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNode(back).performClick()
        await("Mark day as done")
        ui.onNode(hasText(name) and hasClickAction()).assertExists()
        assertEquals(before, liveLogs().associate { it.key.id to it.data })
    }

    @Test fun aRestoredVisitKeepsBothReceiptsButANewVisitCannotUndoOldLogs() {
        seedPlant(1, "Fern"); seedPlant(2, "Basil"); interval("Rotated")
        enterWeek(); askFirstDay()
        ui.onNode(isToggleable() and hasText("Basil")).performClick()
        click("Log 1"); await("Logged 1 for today.")
        askFirstDay(); click("Log 1"); await("Logged 2 for today.")
        val kept = liveLogs().map { it.key.id }.toSet()
        assertEquals(2, kept.size)
        ui.activityRule.scenario.recreate()
        await("Logged 2 for today.")
        click("More")
        seedPlant(3, "Ivy")
        click("The week ahead"); askFirstDay(); click("Log 1")
        ui.waitUntil(15_000) { seen("Logged 1 for today.") || seen("Logged 3 for today.") }
        click("Undo")
        ui.waitUntil(15_000) { !seen("Undo") }
        assertEquals("Undo from a new visit may only remove Ivy's new log.", kept, liveLogs().map { it.key.id }.toSet())
    }

    private fun verifyChangedChoice(change: () -> Unit) {
        enterWeek(); askFirstDay(); await("Log 1")
        val kept = liveLogs().map { it.key.id }.toSet()
        change()
        click("Log 1")
        ui.waitUntil(15_000) { seen("Review updated choices") || seen("Logged 1 for today.") }
        assertEquals("A different action must not be written before confirmation.", kept, liveLogs().map { it.key.id }.toSet())
        click("Review updated choices")
        click("Log 1"); await("Logged 1 for today.")
        assertEquals(1, liveLogs().count { it.key.id !in kept })
    }

    @Test fun changingTheKindOfTheSameIntervalRequiresFreshConfirmation() {
        seedPlant(1,"Fern"); interval("Rotated")
        verifyChangedChoice { interval("LeavesCleaned") }
        assertEquals("LeavesCleaned", liveLogs().single().data["kind"]?.jsonPrimitive?.content)
    }

    @Test fun changingTheOwnKindOfTheSameIntervalRequiresFreshConfirmationEvenWithTheSameLabel() {
        seedPlant(1,"Fern")
        listOf(30,31).forEach { row("ownCareKinds", it, """"name":"Dust","countsAs":"Rotated"""") }
        interval("Rotated", ""","ownKindId":"${id(30)}"""")
        verifyChangedChoice { interval("Rotated", ""","ownKindId":"${id(31)}"""") }
        assertEquals(id(31), liveLogs().single().data["ownKindId"]?.jsonPrimitive?.content)
    }

    @Test fun changingTheFeedOfTheSameIntervalRequiresFreshConfirmationEvenWithTheSameLabel() {
        seedPlant(1,"Fern")
        listOf(40,41).forEach { row("feeds", it, """"name":"Feed"""") }
        interval("Fertilised", ""","feedId":"${id(40)}"""")
        verifyChangedChoice { interval("Fertilised", ""","feedId":"${id(41)}"""") }
        assertEquals(id(41), liveLogs().single().data["feedId"]?.jsonPrimitive?.content)
    }

    @Test fun changingFromSoilToAReservoirRequiresFreshConfirmationOfTheNewWateringAction() {
        seedPlant(1,"Fern")
        row("settings", 50, """"wateringReminder":true""", MainSpaces.person)
        for ((i, ago) in listOf(35,28,21,14).withIndex()) row("careLogs", 60+i,
            """"kind":"Watered","plantId":"${id(1)}","occurredOn":"${today.minus(ago,DateTimeUnit.DAY)}"""")
        verifyChangedChoice { seedPlant(1,"Fern", ""","waterInOuterPot":true""") }
        assertEquals(1, liveLogs().count { it.data["kind"]?.jsonPrimitive?.content == "ToppedUp" })
    }

    @Test fun aLaterWaterCheckStartsUntickedAndCannotBeLoggedByDefault() {
        val fixed = LocalDate(2026, 4, 20)
        val later = fixed.plus(2, DateTimeUnit.DAY)
        val guess = WateringGuess(WateringForm.TopWatered, WateringMode.Interval, fixed, 7, 7, 4, 0, later, null, false, false)
        val due = WateringDue(Plant("fern", nickname = "Fern"), guess, false, later, false)
        val day = WeekDay(later, listOf(due), emptyList(), false)
        val read = WeekRead(fixed, week = WeekPageData(listOf(day), false, emptyMap()))
        ui.activityRule.scenario.onActivity { activity -> activity.setContent { StiklingTheme {
            WeekBody(read, false, "en", true, "guest", false, false, false, null,
                {}, {}, {}, {}, {}, clear = {}, mark = {}, undo = {})
        } } }
        askFirstDay()
        ui.onNode(isToggleable() and hasText("Fern")).assertIsOff()
        ui.onNodeWithText("Log 0").assertIsNotEnabled()
        ui.onNodeWithText("only if you have checked it", substring = true).assertExists()
    }

    @Test fun everyWateringCheckboxNamesItsActualAction() {
        val fixed = LocalDate(2026, 4, 20)
        val pairs = listOf(Triple("Soil plant",WateringForm.TopWatered,"Watered"),
            Triple("Water plant",WateringForm.InWater,"Topped up"), Triple("Reservoir plant",WateringForm.Reservoir,"Refilled"))
        val due = pairs.map { (name,form,_) -> WateringDue(Plant(name,nickname=name),
            WateringGuess(form, WateringMode.Interval,fixed,7,7,4,0,fixed,null,false,false), true,fixed,false) }
        val read = WeekRead(fixed,week=WeekPageData(listOf(WeekDay(fixed,due,emptyList(),false)),false,emptyMap()))
        ui.activityRule.scenario.onActivity { activity -> activity.setContent { StiklingTheme {
            WeekBody(read,false,"en",true,"guest",false,false,false,null,{},{},{},{},{},clear={},mark={},undo={})
        } } }
        askFirstDay()
        for ((name,_,action) in pairs) {
            ui.onNode(isToggleable() and hasText(name) and hasText(action)).performScrollTo().assertIsDisplayed()
            ui.onNodeWithText(action, useUnmergedTree = true).assertExists()
        }
    }
}

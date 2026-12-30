package app.stikling.today

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.stikling.MainActivity
import app.stikling.StiklingApplication
import app.stikling.core.care.AwayKind
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TodayAwayNavigationTest {
    @get:Rule val app = createAndroidComposeRule<MainActivity>()

    private val application = RuntimeEnvironment.getApplication() as StiklingApplication
    private val zone = TimeZone.currentSystemDefault()
    private val today = Clock.System.now().toLocalDateTime(zone).date

    @After
    fun closeStore() = runBlocking { application.records.close() }

    private fun id(number: Int) = "00000000-0000-4000-8000-${number.toString().padStart(12, '0')}"

    private fun day(offset: Int): LocalDate = today.plus(offset, DateTimeUnit.DAY)

    private fun record(kind: String, json: String) = RawRecord.read(MainSpaces.collection, kind, json)

    private fun plant() = record(
        "plants",
        """{"id":"${id(1)}","nickname":"Fern","attention":{"reason":"Brown tips","since":"${day(-7)}"}}""",
    )

    private fun stretch(number: Int, from: LocalDate, until: LocalDate, kind: AwayKind = AwayKind.Away) =
        record(
            "awayStretches",
            """{"id":"${id(number)}","from":"$from","until":"$until","kind":"${kind.name}"}""",
        )

    private fun seed(vararg records: RawRecord) {
        runBlocking { application.records.open().saveLocal(records.toList()) }
        app.activityRule.scenario.recreate()
    }

    private fun waitFor(text: String) {
        app.waitUntil(20_000) {
            app.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitGone(text: String) {
        app.waitUntil(20_000) {
            app.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isEmpty()
        }
    }

    @Test
    fun openSitterSheetBeforeATrip() {
        seed(plant(), stretch(2, day(1), day(4)))
        waitFor("Sheet for a plant-sitter")
        app.onNodeWithText("Sheet for a plant-sitter").performClick()
        waitFor("A page to print")
    }

    @Test
    fun openSitterSheetFromAwayAndComeBack() {
        seed(plant(), stretch(2, day(-2), day(3)))
        waitFor("Sheet for a plant-sitter")
        app.onNodeWithText("Sheet for a plant-sitter").performClick()
        waitFor("A page to print")
        app.onNodeWithText("Back").performClick()
        waitFor("I'm back")
    }

    @Test
    fun openTheWeekWhenThereIsACareInterval() {
        seed(plant(), record("careIntervals",
            """{"id":"${id(2)}","kind":"Fertilised","every":2,"unit":"Weeks","startsOn":"${day(-60)}"}"""))
        waitFor("The week ahead")
        app.onNodeWithText("The week ahead").performClick()
        waitFor("Back")
        app.onNodeWithText("Back").performClick()
        waitFor("Away and quiet time")
    }

    @Test
    fun planTimeAwayFromToday() {
        seed(plant())
        waitFor("Away and quiet time")
        app.onNodeWithText("Away and quiet time").performClick()
        waitFor("Nothing planned")
        app.onNodeWithText("Back").performClick()
        waitFor("Away and quiet time")
        waitGone("Nothing planned")
    }

    @Test
    fun changeOpensTheFormForOneStretchAndBackReturnsToToday() {
        seed(plant(), stretch(2, day(-2), day(3)))
        waitFor("I'm back")

        app.onNodeWithText("Change").performClick()
        waitFor("Away or quiet time")
        app.onNodeWithText("Leaving").assertExists()

        app.onNodeWithText("Back").performClick()
        waitFor("I'm back")
    }

    @Test
    fun aTabAsksAboutAChangedFormAndLeavingItWithBackReturnsToToday() {
        fun tab(name: String) = app.onNode(hasText(name) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).performClick()
        fun change() {
            waitFor("I'm back")
            app.onNodeWithText("Change").performClick()
            waitFor("Leaving")
            app.onNodeWithText("Quiet time").performClick()
        }
        seed(plant(), stretch(2, day(-2), day(3)))
        change()
        app.activityRule.scenario.recreate()
        waitFor("Away or quiet time")

        tab("More")
        waitFor("Leave without saving?")
        app.onNodeWithText("Keep editing").performClick()
        app.onNodeWithText("Quiet time").assertIsSelected()
        tab("More")
        app.onNodeWithText("Leave").performClick()
        waitFor("Wishlist")

        tab("Today")
        app.onNodeWithText("Leave without saving?").assertDoesNotExist()
        change()
        app.onNodeWithText("Back").performClick()
        app.onNodeWithText("Leave").performClick()
        waitFor("I'm back")
        tab("More")
        app.onNodeWithText("Leave without saving?").assertDoesNotExist()
    }

    @Test
    fun changeOpensTheListForTwoStretchesAndBackReturnsToToday() {
        seed(
            plant(),
            stretch(2, day(-2), day(2)),
            stretch(3, day(2), day(5)),
        )
        waitFor("I'm back")

        app.onNodeWithText("Change").performClick()
        waitFor("Away and quiet time")
        app.onNodeWithText("Away or quiet time").assertDoesNotExist()

        app.onNodeWithText("Back").performClick()
        waitFor("I'm back")
    }

    @Test
    @Config(qualifiers = "da-rDK-w412dp-h907dp")
    fun danishChangeOpensTheFormAndBackReturnsToToday() {
        seed(plant(), stretch(2, day(-2), day(3)))
        waitFor("Jeg er tilbage")

        app.onNodeWithText("Ændr").performClick()
        waitFor("Ude eller pause")
        app.onNodeWithText("Afrejse").assertExists()

        app.onAllNodesWithText("Tilbage").onFirst().performClick()
        waitFor("Jeg er tilbage")
    }

    @Test
    fun imBackSavesAndTodayReadsItselfAgain() {
        seed(plant(), stretch(2, day(-2), day(3)))
        waitFor("I'm back")

        app.onNodeWithText("I'm back").performClick()

        waitFor("Welcome back")
        waitGone("I'm back")
        val saved = runBlocking {
            application.records.open().find(RecordKey(MainSpaces.collection, "awayStretches", id(2)))
        }!!
        assertEquals(today.toString(), saved.data["until"]?.toString()?.trim('"'))
    }
}

package app.stikling.problems

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.awaitNode
import app.stikling.core.model.ProblemSign
import app.stikling.core.today.CloseOutcome
import app.stikling.reachItem
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.record
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Plants → a plant → its closed problem: the compact collection overview must not be used as an archive. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB-w412dp-h907dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ClosedProblemNavigationTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app get() = ui.activity.application as StiklingApplication
    private val signs = listOf(ProblemSign.BrownTips, ProblemSign.LostVariegation, ProblemSign.PaleNewGrowth)
    private val oldestKey = "closed-problem:${id(11)}"
    private val words get() = ProblemWords(ui.activity.resources)
    private val title get() = words.signs(signs)
    private val summary get() = words.joined(words.monthYear(LocalDate(2026, 3, 2)), words.duration(1),
        words.outcome(CloseOutcome.WentAway).replaceFirstChar(Char::lowercase))

    @After fun close() = runBlocking { app.records.close() }

    private fun hasKey(key: String) = SemanticsMatcher("Contains $key") {
        SemanticsProperties.IndexForKey in it.config && it.config[SemanticsProperties.IndexForKey](key) >= 0
    }

    private fun visitProfile() {
        val records = buildList {
            add(record("plants", """{"id":"${id(1)}","nickname":"Archive fern"}"""))
            add(record("problems", """{"id":"${id(20)}","subjectId":"${id(1)}","startedOn":"2026-03-07","signs":["Drooping"]}"""))
            for (day in 1..6) {
                val picked = if (day == 1) signs else listOf(ProblemSign.YellowLeaves)
                val names = picked.joinToString(",") { "\"${it.name}\"" }
                add(record("problems", """{"id":"${id(10 + day)}","subjectId":"${id(1)}","signs":[$names],"note":"Entry $day",
                    "startedOn":"2026-03-01","closedOn":"2026-03-0${day + 1}","outcome":"WentAway"}"""))
            }
        }
        runBlocking { app.records.open().saveLocal(records) }
        ui.onNodeWithText(ui.activity.getString(R.string.plants)).performClick()
        // At double text size the plant starts below the filters, so the list has not drawn it yet.
        ui.reachItem(id(1), 20_000)
        ui.awaitNode(hasText("Archive fern"))
        ui.onNodeWithText("Archive fern").performSemanticsAction(SemanticsActions.OnClick)
        ui.reachItem("closed-problems", 20_000)
        ui.onNodeWithText(ui.activity.getString(R.string.plant_problem_history_heading)).assertIsDisplayed()
    }

    private fun showAll() {
        ui.onNode(hasKey(oldestKey)).assertDoesNotExist()
        ui.onNode(hasKey("closed-problem:${id(20)}")).assertDoesNotExist() // Open, not a row in the history.
        ui.reachItem("closed-problems-all", 20_000)
        ui.onNodeWithText(ui.activity.getString(R.string.plant_problem_history_all, 6)).performClick()
        ui.reachItem(oldestKey, 20_000)
        ui.onNode(hasText(title) and hasText(summary)).assertHasClickAction().assertHeightIsAtLeast(48.dp)
    }

    @Test fun sixthProblemOpensTheRightDetailAndBackKeepsTheExpandedHistory() {
        visitProfile()
        showAll()
        ui.activityRule.scenario.recreate()
        ui.reachItem(oldestKey, 20_000)
        ui.onNode(hasText(title) and hasText(summary)).performClick()
        ui.awaitNode(hasText("Entry 1"))
        ui.onNodeWithText(words.overAfter(LocalDate(2026, 3, 1), LocalDate(2026, 3, 2), "WentAway")).assertExists()
        ui.onNodeWithText(ui.activity.getString(R.string.back)).performScrollTo().performClick()
        ui.reachItem(oldestKey, 20_000)
        ui.onNode(hasText(title) and hasText(summary)).assertHasClickAction()
    }

    private fun historyAtDoubleSize() {
        visitProfile()
        showAll()
        for (label in listOf(title, summary)) {
            val layouts = mutableListOf<TextLayoutResult>()
            ui.onNodeWithText(label, useUnmergedTree = true).fetchSemanticsNode()
                .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
            val layout = layouts.single()
            assertFalse("$label: height", layout.didOverflowHeight)
            assertTrue("$label: no measured lines", layout.lineCount > 0)
            for (i in 0 until layout.lineCount) {
                assertFalse("$label: line $i ellipsized", layout.isLineEllipsized(i))
                assertTrue("$label: line $i too wide", layout.getLineRight(i) - layout.getLineLeft(i) <= layout.size.width + 1)
            }
        }
    }

    @Test @Config(qualifiers = "en-rGB-w320dp-h640dp", fontScale = 2.0f)
    fun mergedEnglishRowWrapsAtDoubleSize() = historyAtDoubleSize()

    @Test @Config(qualifiers = "da-rDK-w320dp-h640dp", fontScale = 2.0f)
    fun mergedDanishRowWrapsAtDoubleSize() = historyAtDoubleSize()
}

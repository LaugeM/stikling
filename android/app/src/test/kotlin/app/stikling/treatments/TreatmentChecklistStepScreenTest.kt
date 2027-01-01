package app.stikling.treatments

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import app.stikling.CollectionView
import app.stikling.MainActivity
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.storage.MainSpaces
import app.stikling.problems.ProblemWords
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
@Config(sdk = [34], qualifiers = "en-rGB-w360dp-h720dp", fontScale = 2f)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TreatmentChecklistStepScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val app by lazy { ui.activity.application as StiklingApplication }

    @After fun closeStore() = runBlocking { app.records.close() }

    @Test fun datedHistoryLinksOpenTheirOwnStepAtDoubleSize() =
        history("Leaf check", "\u2003Look at the underside of each leaf before moving to the next plant.")

    @Test @Config(qualifiers = "da-rDK-w360dp-h720dp", fontScale = 2f)
    fun datedHistoryLinksWorkInDanishAtDoubleSize() =
        history("Bladtjek", "\u2003Se på undersiden af hvert blad før du går videre til næste plante.")

    private fun history(plan: String, note: String) {
        val store = runBlocking { app.records.open() }
        val record = raw("pestCases", 1, """
            "pest":"Other","startedOn":"2012-01-01","planStartedOn":"2012-01-01","planName":"$plan",
            "planSteps":[{"id":"${tid(10)}","what":"First","notes":"$note"},
                {"id":"${tid(11)}","what":"Second","daysAfter":3,"notes":"\u0085"}]
        """)
        val firstVisit = "Visit A"
        val secondVisit = "Visit B"
        fun visit(n: Int, step: Int, date: String, what: String, plant: Int) = raw("pestTreatments", n, """
            "caseId":"${tid(1)}","kind":"Treated","what":"$what","occurredOn":"$date",
            "planStepId":"${tid(step)}","treatedPlantIds":["${tid(plant)}"]
        """)
        val first = visit(20, 10, "2012-01-01", firstVisit, 2)
        val second = visit(21, 11, "2012-01-04", secondVisit, 3)
        runBlocking {
            store.saveLocal(listOf(
                record, raw("plants", 2, """"nickname":"Fern""""), raw("plants", 3, """"nickname":"Fig""""), first, second,
            ))
        }
        app.collectionView.value = CollectionView(MainSpaces.collection, System.nanoTime())
        ui.waitUntil(10_000) { app.sync.state.value.active?.space == MainSpaces.collection }
        val res = ui.activity.resources
        fun wait(label: String) = ui.waitUntil(10_000) {
            ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
        }
        fun tap(label: String) {
            wait(label)
            ui.onNodeWithText(label).performScrollTo().performClick()
        }
        ui.onNodeWithText(res.getString(R.string.more)).performClick()
        tap(res.getString(R.string.problems_pests_title))
        tap(res.getString(R.string.today_pest_other))

        val words = ProblemWords(res)
        val titles = hasText(firstVisit) or hasText(secondVisit)
        val link = hasText(res.getQuantityString(R.plurals.treatment_screen_treated, 2, 1, 2)) and hasClickAction()
        fun check(day: Int, visit: String, step: Int, instruction: String?) {
            wait(visit)
            ui.onAllNodes(link).assertCountEquals(2)
            val date = hasText(words.date(LocalDate(2012, 1, day)))
            // Date and link must follow this visit's unique title, before the next history row.
            // Both links have the same text and the plan panel also contains the dates.
            val nodes = ui.onAllNodes(titles or date or link).fetchSemanticsNodes()
            val start = nodes.indices.single { hasText(visit).matches(nodes[it]) }
            val row = nodes.drop(start + 1).takeWhile { !titles.matches(it) }
            assertEquals(2, row.size)
            assertTrue(date.matches(row[0]))
            assertTrue(link.matches(row[1]))
            ui.onNode(SemanticsMatcher("the link in $visit") { it.id == row[1].id })
                .performScrollTo().performClick()
            wait(res.getString(R.string.treatment_plans_tick_page_title))
            val label = res.getString(R.string.problems_treat_step, step.toString(), "2", plan)
            val text = instruction?.let { "$label $it" } ?: label
            val node = ui.onNodeWithText(text)
            node.performScrollTo().assertIsDisplayed()
            // The whole instruction is one text node for TalkBack, with no second reading of the note.
            ui.onNodeWithText(note).assertDoesNotExist()
            val layout = mutableListOf<TextLayoutResult>()
            node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layout)
            val size = layout.single()
            assertFalse(size.didOverflowHeight)
            assertTrue(size.lineCount >= if (instruction == null) 1 else 2)
            for (i in 0 until size.lineCount) {
                assertFalse(size.isLineEllipsized(i))
                assertTrue(size.getLineRight(i) - size.getLineLeft(i) <= size.size.width + 1)
            }
            tap(res.getString(R.string.treatment_plans_tick_back_to_case))
        }
        check(day = 1, visit = firstVisit, step = 1, instruction = note)
        check(day = 4, visit = secondVisit, step = 2, instruction = null)
        runBlocking {
            assertEquals(record, store.find(record.key))
            assertEquals(setOf(first, second), store.list(MainSpaces.collection, "pestTreatments").toSet())
        }
    }
}

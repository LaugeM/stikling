package app.stikling.core.plants

import app.stikling.core.model.ProblemSign
import app.stikling.core.today.ProblemText
import app.stikling.core.today.UpdateAction
import app.stikling.core.today.UpdateTrend
import kotlinx.datetime.number
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The web's tests for the describe rule, with the web's English words. */
class PlantDescriptionTest {
    private val today = LocalDate(2026, 11, 23)

    private val monthNames =
        listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

    private val words = object : DescribeWords {
        override fun title(signs: List<ProblemSign>) =
            if (signs.isEmpty()) "A problem" else ProblemText.signs(signs, "en")

        override fun shortDay(day: LocalDate) = "${day.day} ${monthNames[day.month.number - 1]}"

        override fun duration(days: Int): String {
            val n = maxOf(days, 0)
            return when {
                days < 14 -> if (n == 1) "1 day" else "$n days"
                days < 60 -> if (days / 7 == 1) "1 week" else "${days / 7} weeks"
                days < 730 -> if (days / 30 == 1) "1 month" else "${days / 30} months"
                else -> if (days / 365 == 1) "1 year" else "${days / 365} years"
            }
        }

        override fun trend(trend: UpdateTrend) = when (trend) {
            UpdateTrend.Better -> "Better"
            UpdateTrend.Same -> "About the same"
            UpdateTrend.Worse -> "Worse"
        }

        override fun actions(did: List<UpdateAction>) = did.mapIndexed { i, action ->
            val word = when (action) {
                UpdateAction.CutOffLeaves -> "Cut off leaves"
                UpdateAction.MovedIt -> "Moved it"
                UpdateAction.WateredLess -> "Watered less"
                UpdateAction.WateredMore -> "Watered more"
                UpdateAction.Repotted -> "Repotted"
                UpdateAction.CutAwayRoots -> "Cut away roots"
                UpdateAction.MoreLight -> "More light"
                UpdateAction.LessLight -> "Less light"
            }
            if (i == 0) word else word[0].lowercaseChar() + word.substring(1)
        }.joinToString(", ")

        override fun problem(title: String, since: String, lasted: String) =
            "Problem: $title, since $since ($lasted)"

        override fun update(day: String, what: String) = "$day: $what"
    }

    private fun open(startedOn: LocalDate, note: String? = null, vararg signs: ProblemSign) =
        DescribeProblem(startedOn, note = note, signs = signs.toList())

    private fun update(on: LocalDate, trend: UpdateTrend? = null, note: String? = null, vararg did: UpdateAction) =
        DescribeProblemUpdate(on, trend, did.toList(), note)

    @Test
    fun roomWhereItCameFromPriceAndTagsStartUnticked() {
        for (part in DescribePart.entries) {
            val off = part == DescribePart.Room || part == DescribePart.CameFrom ||
                part == DescribePart.Price || part == DescribePart.Tags
            assertEquals(!off, PlantDescription.onAtFirst(part), "$part")
        }
    }

    @Test
    fun writePutsThePartsInOrderWhateverOrderTheyComeIn() {
        val sections = listOf(
            DescribeSection(DescribePart.Care, listOf("Watered 3 days ago")),
            DescribeSection(DescribePart.Name, listOf("Monstera deliciosa")),
            DescribeSection(DescribePart.Pot, listOf("Grows in: Soil", "second line")),
        )

        val text = PlantDescription.write(sections, DescribePart.entries.toSet())

        assertEquals("Monstera deliciosa\nGrows in: Soil\nsecond line\nWatered 3 days ago", text)
    }

    @Test
    fun writeLeavesOutPartsThatAreNotTickedOrHaveNoLines() {
        val sections = listOf(
            DescribeSection(DescribePart.Name, listOf("Monstera")),
            DescribeSection(DescribePart.Room, listOf("Room: Hall")),
            DescribeSection(DescribePart.Pot, emptyList()),
        )

        val text = PlantDescription.write(sections, setOf(DescribePart.Name, DescribePart.Pot))

        assertEquals("Monstera", text)
        assertFalse(text.contains("\n"))
    }

    @Test
    fun writeGivesNothingWhenNothingIsTicked() {
        val sections = listOf(DescribeSection(DescribePart.Name, listOf("Monstera")))

        assertEquals("", PlantDescription.write(sections, emptySet()))
        assertEquals("", PlantDescription.write(emptyList(), setOf(DescribePart.Name)))
    }

    @Test
    fun aProblemLineHasTheSignsTheStartDayTheDurationAndTheNote() {
        val problem = open(LocalDate(2026, 11, 10), "Started after the move",
            ProblemSign.YellowLeaves, ProblemSign.Drooping)

        val lines = PlantDescription.problemLines(listOf(problem), today, words)

        assertEquals(
            listOf("Problem: Yellow leaves, drooping, since 10 Nov (13 days). Started after the move"),
            lines)
    }

    @Test
    fun aProblemWithoutANoteHasNoTrailingText() {
        val problem = open(LocalDate(2026, 11, 10), "  ", ProblemSign.BrownTips)

        assertEquals(
            listOf("Problem: Brown or crispy tips, since 10 Nov (13 days)"),
            PlantDescription.problemLines(listOf(problem), today, words))
    }

    @Test
    fun updatesComeOldestFirstWithTrendActionsAndNote() {
        val problem = open(LocalDate(2026, 11, 10), null, ProblemSign.Drooping)
        val later = update(LocalDate(2026, 11, 14), UpdateTrend.Worse, " Two leaves dropped ",
            UpdateAction.MovedIt, UpdateAction.WateredLess)
        val earlier = update(LocalDate(2026, 11, 12), UpdateTrend.Same)

        val lines = PlantDescription.problemLines(listOf(problem.copy(updates = listOf(later, earlier))), today, words)

        assertEquals(
            listOf(
                "Problem: Drooping, since 10 Nov (13 days)",
                "  12 Nov: About the same",
                "  14 Nov: Worse. Moved it, watered less. Two leaves dropped",
            ),
            lines)
    }

    @Test
    fun anUpdateWithNothingSetAndADeletedUpdateAreLeftOut() {
        val problem = open(LocalDate(2026, 11, 10), null, ProblemSign.Spots)
        val empty = update(LocalDate(2026, 11, 12))
        val gone = update(LocalDate(2026, 11, 13), UpdateTrend.Better).copy(isDeleted = true)
        val kept = update(LocalDate(2026, 11, 15), note = "Looks better")

        val lines = PlantDescription.problemLines(
            listOf(problem.copy(updates = listOf(empty, gone, kept))), today, words)

        assertEquals(
            listOf("Problem: Spots on leaves, since 10 Nov (13 days)", "  15 Nov: Looks better"),
            lines)
    }

    @Test
    fun aProblemWithNoKnownSignsUsesTheFallbackTitle() {
        // A sign only a newer version knows never reaches the typed list, so the list is empty.
        val problem = open(LocalDate(2026, 11, 22))

        val lines = PlantDescription.problemLines(listOf(problem), today, words)

        assertEquals(listOf("Problem: A problem, since 22 Nov (1 day)"), lines)
    }

    @Test
    fun oldestProblemComesFirstAndDeletedProblemsAreSkipped() {
        val newer = open(LocalDate(2026, 11, 20), null, ProblemSign.Leggy)
        val older = open(LocalDate(2026, 11, 1), null, ProblemSign.Sticky)
        val gone = open(LocalDate(2026, 10, 1), null, ProblemSign.Curled).copy(isDeleted = true)

        val lines = PlantDescription.problemLines(listOf(newer, older, gone), today, words)

        assertEquals(2, lines.size)
        assertTrue(lines[0].startsWith("Problem: Sticky"))
        assertTrue(lines[1].startsWith("Problem: Leggy"))
    }
}

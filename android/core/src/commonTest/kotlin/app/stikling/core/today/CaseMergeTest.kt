package app.stikling.core.today

import app.stikling.core.edits.AskFirst
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditChoice
import app.stikling.core.edits.EditConflict
import app.stikling.core.edits.EditQuestion
import app.stikling.core.model.Pest
import app.stikling.core.model.PestCaseStatus
import app.stikling.core.model.PestScope
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.datetime.LocalDate

/** The form for a pest case put together with a newer version, where a plant the pest was seen on can be lost. */
class CaseMergeTest {
    private val today = LocalDate(2026, 12, 17)
    private val opened = CaseForm(Pest.Thrips, LocalDate(2026, 12, 1), PestCaseStatus.Active, null, PestScope.PickedPlants, null,
        listOf("a", "b"), listOf("a"), 5, null)

    private fun merge(mine: CaseForm, newer: CaseForm, answers: EditAnswers = EditAnswers()) = CaseWrites.merge(opened, mine, newer, answers, today)
    private fun asked(mine: CaseForm, newer: CaseForm, answers: EditAnswers = EditAnswers()): EditConflict =
        (assertFailsWith<AskFirst> { merge(mine, newer, answers) }.question as EditQuestion.Newer).conflicts.single()

    @Test
    fun aPlantSeenElsewhereAndTakenOffHereIsAskedAbout() {
        val mine = opened.copy(plantIds = listOf("a"))
        val newer = opened.copy(foundOnPlantIds = listOf("a", "b"))

        val conflict = asked(mine, newer)

        assertEquals("scope", conflict.unit.fields.first())
        assertEquals(listOf("a"), merge(mine, newer, EditAnswers().pick(conflict, EditChoice.Mine)).plantIds)
        val kept = merge(mine, newer, EditAnswers().pick(conflict, EditChoice.Newer))
        assertEquals(listOf("a", "b") to listOf("a", "b"), kept.plantIds to kept.foundOnPlantIds)
    }

    @Test
    fun aPlantSeenHereAndTakenOffElsewhereIsAskedAbout() {
        val mine = opened.copy(foundOnPlantIds = listOf("a", "b"))
        val newer = opened.copy(plantIds = listOf("a"))

        val conflict = asked(mine, newer)

        assertEquals("scope", conflict.unit.fields.first())
        val kept = merge(mine, newer, EditAnswers().pick(conflict, EditChoice.Mine))
        assertEquals(listOf("a", "b") to listOf("a", "b"), kept.plantIds to kept.foundOnPlantIds)
        assertEquals(listOf("a"), merge(mine, newer, EditAnswers().pick(conflict, EditChoice.Newer)).plantIds)
    }

    @Test
    fun aPlantWhoseMarkIsNotLostIsNoQuestion() {
        val everywhere = opened.copy(scope = PestScope.Everywhere, plantIds = emptyList())
        val merged = merge(everywhere, opened.copy(foundOnPlantIds = listOf("a", "b")))
        assertEquals(PestScope.Everywhere to listOf("a", "b"), merged.scope to merged.foundOnPlantIds)

        // It was marked before the form opened, so taking it off here is what the person meant
        assertEquals(listOf("b"), merge(opened.copy(plantIds = listOf("b"), foundOnPlantIds = emptyList()), opened.copy(notes = "Newer")).plantIds)
    }
}

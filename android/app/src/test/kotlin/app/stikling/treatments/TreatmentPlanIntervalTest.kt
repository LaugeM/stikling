package app.stikling.treatments

import app.stikling.ActiveRecords
import app.stikling.core.problems.PlanIssue
import app.stikling.core.problems.TreatmentPlanDraft
import app.stikling.core.storage.*
import app.stikling.storage.contract.MemoryRecordStore
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class TreatmentPlanIntervalTest {
    private val store = MemoryRecordStore()
    private val owner = ActiveRecords()
    private val session = TreatmentSession(store, owner, "da", { true }, {}, fixedClock, TimeZone.UTC)

    private suspend fun open(): Pair<RawRecord, PlanBox> {
        val original = raw("treatmentPlans", 20,
            """"name":"Inspect","steps":[{"id":"${tid(21)}","daysAfter":0,"what":"First"},{"id":"${tid(22)}","daysAfter":10,"what":"Second"},{"id":"${tid(23)}","daysAfter":4,"what":"Third"}]""",
            owner.space)
        store.saveLocal(listOf(original))
        return original to PlanBox.start(session.plans().plans.single())
    }

    private fun PlanBox.withInvalidSecond(value: String) = copy(
        steps = steps.mapIndexed { i, step -> if (i == 1) step.copy(days = value) else step })

    @Test fun removingAnotherStepDoesNotSaveAnInvalidDecimalAsSevenDays() = runBlocking {
        val (original, opened) = open()
        val invalid = opened.withInvalidSecond("7,5")
        assertTrue(PlanIssue.StepsApart in invalid.draft().errors())
        val removedThird = invalid.withSteps(invalid.steps.dropLast(1))
        val attempt = runCatching { session.savePlan(opened.id, opened.original, removedThird.draft()) }
        assertEquals(listOf(0, 10, 4), TreatmentPlanDraft.read(store.find(original.key)!!.data).steps.map { it.daysAfter })
        assertTrue("Saving must wait for an explicit valid interval", attempt.isFailure)
        assertEquals("7,5", removedThird.steps[1].days)
        assertTrue(PlanIssue.StepsApart in removedThird.draft().errors())

        // An explicit valid value now makes the deliberate deletion saveable without an extra step.
        val corrected = removedThird.withInvalidSecond("10")
        assertTrue(session.savePlan(opened.id, opened.original, corrected.draft()))
        assertEquals(listOf(0, 10), TreatmentPlanDraft.read(store.find(original.key)!!.data).steps.map { it.daysAfter })
    }

    @Test fun movingAnotherStepKeepsInvalidInputAndValidationAfterRestoringTheDraft() = runBlocking {
        val (_, opened) = open()
        val fourth = opened.steps.last().copy(id = tid(24), days = "5", what = "Fourth")
        val invalid = opened.copy(steps = opened.steps + fourth).withInvalidSecond("7,5")
        // Move the fourth step one position up, without touching the invalid second step.
        val moved = invalid.withSteps(listOf(invalid.steps[0], invalid.steps[1], invalid.steps[3], invalid.steps[2]))
        val restored = Json.decodeFromString<PlanBox>(Json.encodeToString(moved))
        assertEquals(listOf(tid(21), tid(22), tid(24), tid(23)), restored.steps.map { it.id })
        assertEquals(listOf("0", "7,5", "5", "4"), restored.steps.map { it.days })
        assertTrue(PlanIssue.StepsApart in restored.draft().errors())
    }

    @Test fun theFormerFirstStepGetsAnIntervalWhenMovedAndValidOtherIntervalsStay() = runBlocking {
        val (_, opened) = open()
        val moved = opened.withSteps(listOf(opened.steps[1], opened.steps[0], opened.steps[2]))
        assertEquals(listOf("0", "7", "4"), moved.steps.map { it.days })
        assertTrue(moved.draft().errors().isEmpty())
    }
}

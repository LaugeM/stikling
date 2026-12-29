package app.stikling.core.problems

import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.*
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class TreatmentReviewRegressionTest {
    private val id = "abcd0000-0000-0000-0000-000000000001"
    private val ctx = WriteContext(MainSpaces.collection, Instant.parse("2026-12-17T10:00:00Z"), TimeZone.UTC, null) { id }
    private fun record(fields: String) = RawRecord.read(ctx.space, "pestTreatments", """{"id":"$id",$fields}""")
    private fun apply(before: RawRecord, form: TreatmentRoundEntry): JsonObject {
        val delta = form.write(ctx, CollectionRole.Editor, tick = false) as RecordWrite.Edit
        return before.edit(delta.edits).data
    }

    @Test fun changingOnlyTheNotePreservesEverySpellingOfTheOtherDetails() {
        val before = record(""""what":"old","What":"current","method":"old method","Method":"new method","ingredients":[],"Ingredients":[{"name":"new"}],"future":true""")
        val after = apply(before, TreatmentRoundEntry(id, id, before, before.data).note("Added"))
        assertEquals(JsonPrimitive("Added"), after["notes"])
        for (field in listOf("what","What","method","Method","ingredients","Ingredients","future"))
            assertEquals(before.data[field], after[field], field)
    }

    @Test fun choosingARecipePreservesBothSpellingsOfAnUntouchedNote() {
        val before = record(""""notes":"old","Notes":"fresh","future":1""")
        val changed = TreatmentRoundEntry(id, id, before, before.data)
            .useRecipe(TreatmentPlanChoice(id,"Item",emptyList(),"Shown method",null))
        val after = apply(before, changed)
        assertEquals(JsonPrimitive("Shown method"), after["method"])
        assertEquals(before.data["notes"], after["notes"])
        assertEquals(before.data["Notes"], after["Notes"])
        assertEquals(before.data["future"], after["future"])
    }

    private fun duration(last: Int) = TreatmentPlanDraft("Long plan",null,
        listOf(0,Int.MAX_VALUE,last).map { TreatmentStep(id, it, "Check", null, null) }, null)

    @Test fun aPlanWithAnUnrepresentableTotalIsInvalidBeforeItCanBeSaved() {
        assertTrue(duration(1).errors().isNotEmpty())
        val boundary = duration(1).copy(steps = duration(1).steps.dropLast(1))
        assertTrue(boundary.errors().isEmpty())
        assertEquals(Int.MAX_VALUE, boundary.summary.days)
    }

    @Test fun anImportedOversizedSummaryDoesNotPreventReadingTheOtherPlans() {
        val long = duration(1)
        assertNull(long.summary.days)
        assertEquals(3, long.summary.steps)
    }
}

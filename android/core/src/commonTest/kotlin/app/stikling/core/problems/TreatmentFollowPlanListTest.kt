package app.stikling.core.problems

import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.*
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class TreatmentFollowPlanListTest {
    private val space = RecordSpace(RecordOwner.Collection, "collection")
    private val caseId = "abcd0000-0000-0000-0000-000000000001"
    private val planId = "abcd0000-0000-0000-0000-000000000002"
    private val templateId = "abcd0000-0000-0000-0000-000000000003"
    private val newId = "abcd0000-0000-0000-0000-000000000004"
    private val today = LocalDate(2026, 12, 29)
    private val ctx = WriteContext(space, Instant.parse("2026-12-29T11:00:00Z"), TimeZone.UTC, null) { newId }
    private val active = RawRecord.read(space, "pestCases",
        """{"id":"$caseId","status":"Active","startedOn":"2026-12-27"}""")
    private val step = """{"id":"$templateId","what":"Inspect","futureStep":17}"""
    private fun plan(steps: String) = RawRecord.read(space, "treatmentPlans",
        """{"id":"$planId","name":"Inspect","steps":$steps}""")

    @Test fun followingAPlanRejectsNonNullMalformedStepsInsteadOfStartingAPartialPlan() {
        for (invalid in listOf("[$step,3]", "[$step,\"bad\"]", "[$step,[]]", "\"bad\"")) {
            val template = plan(invalid)
            assertFailsWith<IllegalArgumentException>(invalid) { TreatmentPlanDraft.read(template.data) }
            assertFailsWith<IllegalArgumentException>("Following must reject $invalid before write") {
                CaseWrites.followPlan(active, ctx, CollectionRole.Editor, template, today)
            }
        }
    }

    @Test fun followingAPlanAllowsNullSlotsAndKeepsTheActualCopiedStep() {
        val template = plan("[null,$step,null]")
        val write = assertIs<RecordWrite.Edit>(CaseWrites.followPlan(active, ctx, CollectionRole.Editor, template, today))
        val saved = active.editToSave(write.edits).data
        assertEquals(JsonPrimitive(today.toString()), saved.webField("planStartedOn"))
        val copied = saved.webField("planSteps")!!.jsonArray.single().jsonObject
        assertEquals(JsonPrimitive(newId), copied.webField("id"))
        assertEquals(JsonPrimitive("Inspect"), copied.webField("what"))
        assertEquals(JsonPrimitive(17), copied["futureStep"])
        assertEquals(JsonPrimitive(templateId), template.data.webField("steps")!!.jsonArray[1].jsonObject["id"])
    }
}

package app.stikling.core.problems

import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.*
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class TreatmentRestartedPlanTest {
    @Test fun restartingAPlanWithTwoSpellingsOfAStepIdDoesNotCountYesterdaysTreatmentAsTodaysStep() = runTest {
        val today = LocalDate(2026, 12, 29)
        val caseId = "abcd0000-0000-0000-0000-000000000001"
        val planId = "abcd0000-0000-0000-0000-000000000002"
        val previousId = "abcd0000-0000-0000-0000-000000000003"
        val freshId = "abcd0000-0000-0000-0000-000000000004"
        val logId = "abcd0000-0000-0000-0000-000000000005"
        val space = RecordSpace(RecordOwner.Collection, "collection")
        val ctx = WriteContext(space, Instant.parse("2026-12-29T11:00:00Z"), TimeZone.UTC, null) { freshId }
        val plan = RawRecord.read(space, "treatmentPlans",
            """{"id":"$planId","name":"Inspect","steps":[{"id":"$previousId","Id":"$previousId","what":"Inspect","futureStep":17}]}""")
        val stopped = RawRecord.read(space, "pestCases",
            """{"id":"$caseId","status":"Active","startedOn":"2026-12-27","planStartedOn":"2026-12-27","planStoppedOn":"2026-12-28"}""")
        val write = assertIs<RecordWrite.Edit>(CaseWrites.followPlan(stopped, ctx, CollectionRole.Editor, plan, today))
        val active = stopped.editToSave(write.edits)
        val data = buildJsonObject {
            put("pestCases", JsonArray(listOf(active.data)))
            put("pestTreatments", Json.parseToJsonElement(
                """[{"id":"$logId","caseId":"$caseId","kind":"Treated","occurredOn":"2026-12-28","planRound":1,"planStepId":"$previousId"}]"""))
        }
        val memory = TodayStore(data)
        val store = object : RecordStore by memory {
            override suspend fun find(key: RecordKey) = if (key == active.key) active else null
        }
        val page = assertNotNull(TreatmentChecklistLoader(store, ctx).load(caseId, null, today, "da", CollectionRole.Editor))
        assertEquals(freshId, page.step?.id, "Restarting should offer the new first step")
        assertEquals(1, page.number)
        val savedStep = active.data.webField("planSteps")!!.jsonArray.single().jsonObject
        assertEquals(JsonPrimitive(17), savedStep["futureStep"])
        assertEquals(JsonPrimitive(previousId), plan.data["steps"]!!.jsonArray.single().jsonObject["Id"])
    }
}

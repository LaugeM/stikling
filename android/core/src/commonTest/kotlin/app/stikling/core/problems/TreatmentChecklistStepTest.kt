package app.stikling.core.problems

import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.TodayStore
import app.stikling.core.today.WriteContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

class TreatmentChecklistStepTest {
    private fun id(n: Int) = "abcd0000-0000-0000-0000-" + n.toString().padStart(12, '0')
    private val today = LocalDate(2027, 1, 1)
    private val raw = Json.parseToJsonElement("""
        {
            "pestCases":[{"id":"${id(1)}","status":"Active","planName":"Inspect",
                "planStartedOn":"2026-12-31","planSteps":[
                    {"id":"${id(10)}","notes":"\u2003Check the leaf tips.\u2002"},
                    {"id":"${id(11)}","daysAfter":1,"notes":"\u0085"}]}],
            "pestTreatments":[
                {"id":"${id(20)}","caseId":"${id(1)}","occurredOn":"2026-12-31",
                 "planStepId":"${id(10).uppercase()}","treatedPlantIds":[]},
                {"id":"${id(21)}","caseId":"${id(1)}","occurredOn":"2027-01-01",
                 "planStepId":"${id(11)}","treatedPlantIds":[]},
                {"id":"${id(22)}","caseId":"${id(1)}","occurredOn":"2026-12-29",
                 "planStepId":"${id(99)}","treatedPlantIds":[]}]
        }
    """).jsonObject

    private suspend fun read(target: String?, role: CollectionRole, language: String): TreatmentChecklistPage {
        val memory = TodayStore(raw)
        val store = object : RecordStore by memory {
            override suspend fun find(key: RecordKey) = raw[key.kind]?.jsonArray
                ?.map { RawRecord.read(memory.space, key.kind, it.toString()) }?.firstOrNull { it.key == key }
        }
        val ctx = WriteContext(memory.space, Instant.parse("2027-01-01T10:00:00Z"), TimeZone.UTC, null) { id(30) }
        return assertNotNull(TreatmentChecklistLoader(store, ctx).load(id(1), target, today, language, role))
    }

    @Test fun historyKeepsItsOwnStepAndInstructionWhenTodaysRoundIsOnTheNextStep() = runTest {
        for (role in CollectionRole.entries) for (language in listOf("da", "en")) {
            val earlier = read(id(20), role, language)
            assertFalse(earlier.round)
            assertEquals(1, earlier.number)
            assertEquals(2, earlier.totalSteps)
            assertEquals("Inspect", earlier.planName)
            val label = if (language == "da") "Trin 1 af 2 i Inspect." else "Step 1 of 2 of Inspect."
            assertEquals("$label \u2003Check the leaf tips.\u2002", earlier.step?.checklistInstruction(label))

            for (target in listOf(null, id(21))) {
                val current = read(target, role, language)
                assertTrue(current.round)
                assertEquals(id(21), current.entry.id)
                assertEquals(2, current.number)
                val second = if (language == "da") "Trin 2 af 2 i Inspect." else "Step 2 of 2 of Inspect."
                assertEquals(second, current.step?.checklistInstruction(second)) // NEXT LINE alone adds no text.
            }
            val replaced = read(id(22), role, language)
            assertFalse(replaced.round)
            assertNull(replaced.step)
        }
    }
}

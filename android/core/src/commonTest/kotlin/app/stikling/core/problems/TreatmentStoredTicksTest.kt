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

class TreatmentStoredTicksTest {
    private val c = "abcd0000-0000-0000-0000-000000000001"
    private val p = "abcd0000-0000-0000-0000-000000000002"
    private val t = "abcd0000-0000-0000-0000-000000000003"

    @Test fun nullPlantIdsDoNotHideProgressAndAnOldTreatmentWithoutAChecklistStaysDifferentFromAnEmptyOne() = runTest {
        val input = Json.parseToJsonElement("""{"pestCases":[{"id":"$c","scope":"PickedPlants","plantIds":[null,"$p"]}],"plants":[{"id":"$p","nickname":"One"}],"pestTreatments":[{"id":"$t","caseId":"$c","occurredOn":"2026-12-29","treatedPlantIds":[null,"$p",null]}]}""").jsonObject
        val memory = TodayStore(input)
        val store = object : RecordStore by memory {
            override suspend fun find(key: RecordKey) = input[key.kind]?.jsonArray
                ?.map { RawRecord.read(memory.space, key.kind, it.toString()) }?.firstOrNull { it.key == key }
        }
        val ctx = WriteContext(memory.space, Instant.parse("2026-12-29T10:00:00Z"), TimeZone.UTC, null) { t }
        val page = assertNotNull(TreatmentChecklistLoader(store, ctx).load(c, t, LocalDate(2026,12,29), "da", CollectionRole.Editor))
        assertEquals(listOf(p), page.entry.ticks)
        assertEquals(1 to 1, page.progress)
        val fields = page.entry.fields
        fun ticks(value: JsonElement) = page.entry.copy(fields = JsonObject(fields + ("treatedPlantIds" to value))).ticks
        assertNull(ticks(JsonNull))
        assertEquals(emptyList(), ticks(JsonArray(listOf(JsonNull))))
        assertFails { ticks(JsonArray(listOf(JsonPrimitive("not-a-guid")))) }
    }
}

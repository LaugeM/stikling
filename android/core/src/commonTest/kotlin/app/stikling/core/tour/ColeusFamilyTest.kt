package app.stikling.core.tour

import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.webField
import app.stikling.core.sync.SyncRules
import kotlin.test.*
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

class ColeusFamilyTest {
    private val now = Instant.parse("2026-03-30T22:30:00Z")
    private val zone = TimeZone.of("Europe/Copenhagen")
    private val words = ExampleWords("Mor", "Barn", "Første", "Ny", "prøve", "Glas", "a", "b", "c", "d", "e", "f", "g", "h")
    private fun rows() = ColeusFamily.records(MainSpaces.collection, now, zone, null, words) { 400 to 500 }

    @Test fun fiveRealStopsThenTheUnnumberedClosingCard() {
        val steps = generateSequence(TourStop.Today) { it.next }.toList()
        assertEquals(listOf(TourStop.Today, TourStop.Plant, TourStop.Cutting, TourStop.Watering, TourStop.Data, TourStop.Closing), steps)
        assertEquals(steps.reversed(), generateSequence(TourStop.Closing) { it.back }.toList())
    }

    @Test fun sameFamilyIdsDatesAndStructuredHistoryAsTheWeb() {
        val rows = rows()
        assertEquals(mapOf("plants" to 2, "propagations" to 2, "photos" to 5, "timeline" to 13), rows.groupingBy { it.key.kind }.eachCount())
        assertEquals(22, rows.distinctBy { it.key.id }.size)
        for (row in rows) assertNull(SyncRules.problem(row.json, now, zone))
        val fields = rows.associate { it.key.id to it.data }
        fun field(id: String, key: String) = fields.getValue(id).webField(key)?.jsonPrimitive?.content
        assertEquals("2025-10", field(ColeusFamily.mother, "acquiredOn"))
        assertEquals("Barn", field(ColeusFamily.young, "nickname"))
        assertEquals(ColeusFamily.first, field(ColeusFamily.young, "fromPropagationId"))
        assertEquals(ColeusFamily.mother, field(ColeusFamily.current, "parentPlantId"))
        assertEquals("2026-03-19", field(ColeusFamily.current, "startedOn"))
        assertEquals("Done", field(ColeusFamily.first, "stage"))
        assertEquals("Rooting", field(ColeusFamily.current, "stage"))
        for (shot in ColeusFamily.photos) assertEquals(shot.subject, field(shot.id, "subjectId"))
        val journal = rows.filter { it.key.kind == "timeline" }
        assertEquals(7, journal.count { it.data.webField("lines") != null })
        assertTrue(journal.any { it.data.webField("text") == JsonPrimitive("Potted up 1: Barn\nFinished: 1 potted up") })
        for (row in journal) {
            assertTrue(field(row.key.id, "subjectId") in fields)
            assertTrue(row.data.getValue("photoIds").jsonArray.all { it.jsonPrimitive.content in fields })
        }
    }

    @Test fun anOfflineSeedCannotReplaceAnotherDevicesEditedOrDeletedExample() {
        val new = rows().first()
        for (deleted in listOf(false, true)) {
            val changed = JsonObject(new.data + mapOf("updatedAt" to JsonPrimitive("2026-01-01T10:00:00Z"),
                "deletedAt" to if (deleted) JsonPrimitive("2026-01-01T10:00:00Z") else JsonNull)).toString()
            assertFalse(SyncRules.replaces(new.json, changed, zone))
            assertTrue(SyncRules.replaces(changed, new.json, zone))
        }
    }
}

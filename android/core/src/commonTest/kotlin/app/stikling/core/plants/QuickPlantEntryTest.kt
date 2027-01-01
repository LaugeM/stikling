package app.stikling.core.plants

import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.*
import kotlin.test.*
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

/** The explicit Save in the two row shortcuts hands exactly one version to the existing planner. */
class QuickPlantEntryTest {
    private fun id(n: Int) = "aa000000-0000-4000-8000-" + n.toString().padStart(12, '0')
    private fun store() = TodayStore(Json.parseToJsonElement("""
        {"plants":[{"id":"${id(1)}","nickname":"Small aloe"},{"id":"${id(2)}","nickname":"Mint","future":42}]}
    """).jsonObject)
    private val water = PlantBatch.Care(PlantCareEntry(LocalDate(2026, 3, 5)))
    private val note = PlantBatch.Note("Two new leaves")

    @Test fun eitherShortcutPlansARecordOnlyForThePressedPlant() = runTest {
        val records = store()
        val row = PlantReader(records, records.space, TimeZone.UTC).load("en").rows.single { it.plant.id == id(2) }
        val pick = mapOf(row.plant.id to row.listVersion)
        val context = WriteContext(records.space, Instant.parse("2026-03-05T12:00:00Z"), TimeZone.UTC, id(10)) { id(30) }
        for (role in listOf(CollectionRole.Helper, CollectionRole.Editor)) {
            for ((action, kind, field) in listOf(Triple(water, "careLogs", "plantId"), Triple(note, "timeline", "subjectId"))) {
                val result = store().planBatch(context, records.person, role, pick, action, danish = false, quick = true)
                assertEquals(1, result.changed)
                val entry = (result.writes.single() as RecordWrite.New).record
                assertEquals(kind, entry.key.kind)
                assertEquals(JsonPrimitive(id(2)), entry.data[field])
                assertEquals(JsonPrimitive(if (action == note) "Note" else "Watered"), entry.data["kind"])
            }
        }
    }

    @Test fun neitherShortcutCanWriteForAViewerOrSilentlyChangeItsTarget() = runTest {
        val records = store()
        val row = PlantReader(records, records.space, TimeZone.UTC).load("en").rows.single { it.plant.id == id(2) }
        val context = WriteContext(records.space, Instant.parse("2026-03-05T12:00:00Z"), TimeZone.UTC, id(10)) {
            fail("A refused action should not even allocate a new record id")
        }
        for (action in listOf(water, note)) {
            assertFailsWith<IllegalArgumentException> {
                store().planBatch(context, records.person, CollectionRole.Viewer, mapOf(id(2) to row.listVersion), action, false, true)
            }
            assertFailsWith<SelectionGone> {
                store().planBatch(context, records.person, CollectionRole.Helper, mapOf(id(3) to row.listVersion), action, false, true)
            }
            assertFailsWith<SelectionChanged> {
                store().planBatch(context, records.person, CollectionRole.Editor, mapOf(id(2) to "stale"), action, false, true)
            }
        }
    }
}

package app.stikling.core.today

import app.stikling.core.care.CareKind
import app.stikling.core.storage.*
import app.stikling.core.edits.createFromSheet
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.CollectionRole
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObject
import kotlin.test.*
import kotlin.time.Instant

class CareSheetReplayTest {
    private val space = MainSpaces.collection
    private fun id(n: Int) = "00000000-0000-0000-0000-" + n.toString().padStart(12, '0')
    private val plant = id(7)
    private var next = 200
    private val ctx = WriteContext(space, Instant.parse("2026-05-04T12:00:00Z"), TimeZone.UTC, id(8)) { id(++next) }
    private val day = LocalDate.parse("2026-05-04")
    private val rows = mutableMapOf<RecordKey,RawRecord>()
    private val store = object : RecordStore by TodayStore(JsonObject(emptyMap())) {
        override suspend fun find(key: RecordKey) = rows[key]
    }

    private suspend fun submit(ticket: String, reservoir: Boolean): List<RecordWrite> {
        val changes = store.createFromSheet(ctx, RecordKinds.careLogs, ticket) { own ->
            val writer = PlantCareWrites(own, CollectionRole.Editor, rows.values.toList())
            if (reservoir) writer.logReservoir(plant, 2, true, day, "målt igen")
                else writer.logMany(listOf(plant), PlantCareEntry(day, CareKind.Rotated, notes = "new pot")).writes
        }
        changes.forEach { val row = (it as RecordWrite.New).record; rows[row.key] = row }
        return changes
    }

    @Test fun lostCareReceiptDoesNotRepeatTheCareOrItsHistory() = runTest {
        val first = submit(id(91), false)
        val before = rows.toMap()
        assertTrue(first.any { it is RecordWrite.New && it.record.key.kind == "careLogs" })
        assertTrue(submit(id(91), false).isEmpty(), "same saved sheet")
        assertEquals(before, rows)
        assertTrue(submit(id(92), false).isNotEmpty(), "a separate identical care entry")
    }

    @Test fun lostReservoirReceiptDoesNotRepeatTheReading() = runTest {
        submit(id(91), true)
        val before = rows.toMap()
        assertTrue(submit(id(91), true).isEmpty(), "same saved sheet")
        assertEquals(before, rows)
        assertTrue(submit(id(92), true).isNotEmpty())
    }
}

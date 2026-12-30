package app.stikling.core.care

import app.stikling.core.storage.*
import app.stikling.core.edits.createFromSheet
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.*
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObject
import kotlin.test.*
import kotlin.time.Instant

class IntervalOpeningReplayTest {
    private val space = MainSpaces.collection
    private fun id(n: Int) = "00000000-0000-0000-0000-" + n.toString().padStart(12, '0')
    private val rows = mutableMapOf<RecordKey,RawRecord>()
    private val store = object : RecordStore by TodayStore(JsonObject(emptyMap())) {
        override suspend fun find(key: RecordKey) = rows[key]
    }
    private var next = 200
    private val ctx = WriteContext(space, Instant.parse("2026-03-16T21:30:00Z"), TimeZone.UTC, id(8)) { id(++next) }

    private suspend fun save(ticket: String): List<RecordWrite> {
        val changes = store.createFromSheet(ctx, RecordKinds.careIntervals, ticket) { own ->
            listOf(CareIntervalWrites.create(CareIntervalInput(notes = "Twice monthly"), own, CollectionRole.Editor))
        }
        changes.forEach { val row = (it as RecordWrite.New).record; rows[row.key] = row }
        return changes
    }

    @Test fun anInterruptedNewScheduleIsOneScheduleNotTwo() = runTest {
        assertEquals(1, save(id(91)).size)
        val before = rows.toMap()
        assertTrue(save(id(91)).isEmpty(), "lost receipt")
        assertEquals(before, rows)
        assertEquals(1, save(id(92)).size, "an independently added identical schedule is allowed")
    }
}

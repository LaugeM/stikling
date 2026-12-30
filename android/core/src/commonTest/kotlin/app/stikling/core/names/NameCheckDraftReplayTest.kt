package app.stikling.core.names

import app.stikling.core.storage.*
import app.stikling.core.edits.createFromSheet
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.*
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObject
import kotlin.test.*
import kotlin.time.Instant

class NameCheckDraftReplayTest {
    private val space = MainSpaces.collection
    private fun id(n: Int) = "00000000-0000-0000-0000-" + n.toString().padStart(12, '0')
    private val rows = mutableMapOf<RecordKey,RawRecord>()
    private val store = object : RecordStore by TodayStore(JsonObject(emptyMap())) {
        override suspend fun find(key: RecordKey) = rows[key]
    }
    private var next = 200
    private val ctx = WriteContext(space, Instant.parse("2026-05-04T12:00:00Z"), TimeZone.UTC, id(8)) { id(++next) }
    private val plant = RawRecord.read(space, "plants", """{"id":"${id(7)}","nickname":"Fern","nameQualifier":"Cf"}""")
    private val day = LocalDate.parse("2026-05-04")

    private suspend fun submit(ticket: String): List<RecordWrite> {
        val changes = store.createFromSheet(ctx, RecordKinds.nameChecks, ticket) { own ->
            listOf(NameWrites.appendCheck(listOf(plant), emptyList(), plant.key.id, day, "key", null, own, CollectionRole.Editor))
        }
        changes.forEach { val row = (it as RecordWrite.New).record; rows[row.key] = row }
        return changes
    }

    @Test fun replayDoesNotAddASecondNameCheckButANewVisitCan() = runTest {
        assertEquals(1, submit(id(91)).size)
        val before = rows.toMap()
        assertTrue(submit(id(91)).isEmpty(), "same saved sheet")
        assertEquals(before, rows)
        assertEquals(1, submit(id(92)).size)
        assertEquals(2, rows.size)
    }
}

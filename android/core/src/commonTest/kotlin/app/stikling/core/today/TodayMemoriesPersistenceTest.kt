package app.stikling.core.today

import app.stikling.core.storage.*
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

/** Exercise the writes even on a build without Android. The app commits the returned batch under its pull lock. */
class TodayMemoriesPersistenceTest {
    @Test fun dismissKeepsCurrentWindowsAndSurvivesFreshReads() = runTest {
        val unused = TodayStore(JsonObject(emptyMap()))
        val space = unused.space
        val rows = mutableMapOf<RecordKey, RawRecord>()
        val store = object : RecordStore by unused {
            override suspend fun findMany(space: RecordSpace, kind: String, ids: Collection<String>) =
                ids.mapNotNull { rows[RecordKey(space, kind, it)] }
        }
        fun put(kind: String, json: String) {
            val row = RawRecord.read(space, kind, json)
            rows[row.key] = row
        }
        fun id(n: Int) = "00000000-0000-4000-8000-${n.toString().padStart(12, '0')}"
        val first = LocalDate(2025, 12, 29)
        val offered = (1..7).map { AnniversaryWindow(id(it), first) }
        (1..8).forEach { n ->
            // Seventh window changed after opening. Number eight wasn't on the row at all.
            val acquired = if (n == 7) "2023-01-01" else "2022-12-29"
            put("plants", """{"id":"${id(n)}","ACQUIREDON":"$acquired"}""")
        }
        val key = PutOffs.anniversary(id(1), first.year)
        put("putOffs", """{"id":"${PutOffs.id(key)}","KEY":"$key","UNTIL":"2025-01-01","future":{"v":2}}""")
        val context = WriteContext(space, Instant.parse("2026-01-02T12:00:00Z"), TimeZone.UTC, null) { error("Stable ids") }
        val writes = store.dismissAnniversaries(offered + offered.first(), context)
        assertEquals(6, writes.size)
        writes.forEach { write ->
            val row = when (write) {
                is RecordWrite.New -> write.record
                is RecordWrite.Edit -> rows.getValue(write.key).editToSave(write.edits)
            }
            rows[row.key] = row
        }
        val putOffs = rows.values.filter { it.key.kind == "putOffs" }
        assertEquals((1..6).map { PutOffs.id(PutOffs.anniversary(id(it), 2025)) }.toSet(), putOffs.map { it.key.id }.toSet())
        putOffs.forEach { assertEquals(JsonPrimitive("2026-01-05"), it.data.webField("until")) }
        assertEquals(JsonObject(mapOf("v" to JsonPrimitive(2))), rows[RecordKey(space, "putOffs", PutOffs.id(key))]!!.data["future"])
        assertTrue(store.dismissAnniversaries(offered, context).isEmpty())
    }
}

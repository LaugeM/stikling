package app.stikling.core.measurements

import app.stikling.core.care.SubjectType
import app.stikling.core.goldenVectors
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class MeasurementWritesTest {
    private val space = RecordSpace(RecordOwner.Collection, "synthetic")
    private fun JsonObject.s(k: String) = this[k]?.jsonPrimitive?.contentOrNull
    private fun vectors() = wireJson.parseToJsonElement(goldenVectors("measurement-writes")).jsonObject["cases"]!!.jsonArray

    @Test
    fun anEditKeepsTheExactStampThatSyncReads() {
        val row = RawRecord.read(space, "ownMeasureKinds", """{"id":"abcdef00-1234-4567-89ab-000000000001","name":"Old",
            "createdAt":"2026-01-01T00:00:00+00:00","updatedAt":"2026-01-01T00:00:00+00:00",
            "UpdatedAt":"2026-01-02T00:00:00+00:00"}""")
        val c = WriteContext(space, Instant.parse("2026-02-01T12:00:00Z"), UtcOffset.ZERO.asTimeZone(), null) {
            error("Nothing is new.")
        }

        val after = row.edit(edit(row, buildJsonObject { put("name", "New") }, c).edits).data

        assertEquals(after["UpdatedAt"], after["updatedAt"])
        assertNotEquals(row.data["updatedAt"], after["updatedAt"])
    }

    @Test
    fun eachActionMatchesTheRecordsFromMeasurementService() {
        val vectors = vectors()
        assertTrue(vectors.size >= 68)
        for (vector in vectors) {
            val item = vector.jsonObject
            val title = item.s("name")!!
            val x = item["input"]!!.jsonObject
            val expected = item["expected"]!!.jsonObject
            val ids = x["ids"]!!.jsonArray.map { it.jsonPrimitive.content }.iterator()
            val c = WriteContext(space, Instant.parse(x.s("now")!!), UtcOffset.parse(x.s("zone")!!).asTimeZone(),
                x.s("personId")) { assertTrue(ids.hasNext(), "$title: unexpected id"); ids.next() }
            val role = enumValueOf<CollectionRole>(x.s("role")!!)
            val dk = x.s("language") == "da"
            val mw = MeasurementWrites(c, role, dk)
            val ow = OwnMeasureKinds(c, role, dk)
            fun stored(k: String, kind: String) = x[k]!!.jsonArray.map { RawRecord.read(space, kind, it.toString()) }
            val measurements = stored("measurements","measurements")
            val kinds = stored("kinds","ownMeasureKinds")
            val entry = RawRecord.read(space,"timeline",x["entry"].toString())
            val values = x["values"]!!.jsonArray.map { row -> row.jsonObject.let {
                MeasureValue(it.s("kind")?.let { name -> enumValueOf<MeasureKind>(name) }, it.s("ownKindId"), it["value"]!!.jsonPrimitive)
            } }
            fun action(): MeasurementResult = when (x.s("action")) {
                "set" -> MeasurementResult(null, mw.set(entry, values, measurements, kinds))
                "add" -> mw.add(enumValueOf<SubjectType>(x.s("subject")!!), x.s("subjectId")!!, values, kinds, x.s("day")?.let { LocalDate.parse(it) })
                "check" -> { mw.check(entry, values, measurements, kinds); MeasurementResult(null, emptyList()) }
                "remove" -> MeasurementResult(null, mw.removeForEntry(x.s("entryId")!!, measurements))
                "addKind" -> ow.add(kinds, x.s("name").orEmpty(), x["length"]!!.jsonPrimitive.boolean)
                "renameKind" -> MeasurementResult(null, ow.rename(kinds,x.s("ownId")!!,x.s("name").orEmpty()))
                "removeKind" -> MeasurementResult(null, ow.remove(kinds,x.s("ownId")!!))
                else -> fail(title)
            }
            if (expected["refused"]!!.jsonPrimitive.boolean) {
                assertFailsWith<IllegalArgumentException>(title) { action() }
                assertEquals(0, expected["writes"]!!.jsonArray.size, title)
                continue
            }
            val actual = action()
            assertFalse(ids.hasNext(), "$title: unused ids")
            assertEquals(expected.s("result"),actual.id,title)
            val writes = expected["writes"]!!.jsonArray
            assertEquals(writes.size, actual.writes.size, title)
            val all = (measurements + kinds + entry).associateBy { it.key }.toMutableMap()
            actual.writes.forEachIndexed { index, write ->
                val row = when(write) {
                    is RecordWrite.New -> write.record.also { assertFalse(it.key in all, title) }
                    is RecordWrite.Edit -> all.getValue(write.key).edit(write.edits)
                }
                val w = writes[index].jsonObject
                assertEquals(space, row.key.space, title)
                assertEquals(w.s("kind"), row.key.kind, title)
                val data = w["record"]!!.jsonObject
                assertEquals(data,row.data,title)
                if (write is RecordWrite.New) assertEquals(data.keys.toList(),row.data.keys.toList(),title)
                all[row.key] = row
            }
        }
    }

    private val fixed = WriteContext(space, Instant.parse("2026-04-04T10:00:00Z"), UtcOffset.ZERO.asTimeZone(), null) {
        error("No id should have been allocated.")
    }
    private val entryId = "01000000-0000-0000-0000-000000000001"
    private val recordId = "01000000-0000-0000-0000-000000000002"

    @Test
    fun unreadableLinksAndTimestampsCannotSilentlyRemoveOrRetainMeasurements() {
        val service = MeasurementWrites(fixed, CollectionRole.Editor)
        for (bad in listOf(""""entryId":7""",""""entryId":"not-an-id"""",""""entryId":"$entryId","updatedAt":"broken"""")) {
            val row = RawRecord.read(space,"measurements","""{"id":"$recordId",$bad}""")
            assertFailsWith<IllegalArgumentException> { service.removeForEntry(entryId, listOf(row)) }
        }
    }

    @Test
    fun writesNeverCrossACollectionBoundary() {
        val row = RawRecord.read(RecordSpace(RecordOwner.Collection,"other"),"ownMeasureKinds",
            """{"id":"$recordId","name":"Other"}""")
        assertFailsWith<IllegalArgumentException> { OwnMeasureKinds(fixed, CollectionRole.Editor).remove(listOf(row),recordId) }
    }

    @Test
    fun aCheckBeforeANoteIsSavedDoesNotAllocateIds() {
        val w = MeasurementWrites(fixed,CollectionRole.Editor)
        w.check(SubjectType.Plant,entryId,listOf(MeasureValue(MeasureKind.Height,null,JsonPrimitive(2))),emptyList())
        assertFailsWith<IllegalArgumentException> {
            w.check(SubjectType.Plant,entryId,listOf(MeasureValue(MeasureKind.Leaves,null,wireJson.parseToJsonElement("2.7").jsonPrimitive)),emptyList())
        }
    }
}

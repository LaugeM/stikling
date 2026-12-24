package app.stikling.core.care

import app.stikling.core.goldenVectors
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class OwnCareKindWritesTest {
    private val space = RecordSpace(RecordOwner.Collection,"synthetic")
    private fun JsonObject.s(k: String) = get(k)?.jsonPrimitive?.contentOrNull
    private val context = WriteContext(space, Instant.parse("2026-03-04T05:06:07Z"),UtcOffset.ZERO.asTimeZone(),null) {
        error("No id should be allocated.")
    }

    @Test
    fun eachWriteMatchesTheRecordsFromTheOwnCareKindService() {
        val vectors = wireJson.parseToJsonElement(goldenVectors("own-care-kind-writes")).jsonObject.getValue("cases").jsonArray
        assertTrue(vectors.size >= 40)
        for (v in vectors) {
            val item = v.jsonObject
            val title = item.s("name")!!
            val x = item.getValue("input").jsonObject
            val expected = item.getValue("expected").jsonObject
            val ids = x.getValue("ids").jsonArray.iterator()
            val c = WriteContext(space, Instant.parse(x.s("now")!!), UtcOffset(hours = 1).asTimeZone(),x.s("person")) {
                assertTrue(ids.hasNext(),title); ids.next().jsonPrimitive.content
            }
            val role = enumValueOf<CollectionRole>(x.s("role")!!)
            val own = OwnCareKindWrites(c,role,x.s("culture") == "da")
            val stored = x.getValue("stored").jsonObject.flatMap { (k,a) -> a.jsonArray.map { RawRecord.read(space,k,it.toString()) } }
            val kinds = stored.filter { it.key.kind == "ownCareKinds" }
            val logs = stored.filter { it.key.kind == "careLogs" }
            val key = x.s("kindId")!!
            val counts = x.s("countsAs")?.let { enumValueOf<CareKind>(it) }
            val flag = x.getValue("flag").jsonPrimitive.boolean
            var result: JsonElement = JsonNull
            fun action() = when (x.s("action")) {
                "add" -> own.add(kinds,x.s("name")!!,counts,flag).let { result = JsonPrimitive(it.id); it.writes }
                "rename" -> own.rename(kinds,key,x.s("name")!!)
                "history" -> own.setOnHistory(kinds,key,flag)
                "counts" -> own.setCountsAs(kinds,key,counts,flag,logs).let { result = JsonPrimitive(it.count); it.writes }
                "remove" -> own.remove(kinds,key)
                else -> fail(title)
            }
            if (expected.getValue("refused").jsonPrimitive.boolean) {
                assertFailsWith<IllegalArgumentException>(title) { action() }; continue
            }
            val writes = action()
            assertEquals(expected["result"],result,title)
            val current = stored.associateBy { it.key }.toMutableMap()
            val positions = mutableMapOf<String,Int>()
            for (write in writes) {
                val row = when(write) {
                    is RecordWrite.New -> write.record.also { assertFalse(it.key in current,title) }
                    is RecordWrite.Edit -> current.getValue(write.key).edit(write.edits)
                }
                val k = row.key.kind
                val at = positions[k] ?: 0
                val expectedRow = expected.getValue(k).jsonArray[at].jsonObject
                assertEquals(expectedRow,row.data,title)
                if (write is RecordWrite.New) assertEquals(expectedRow.keys.toList(),row.data.keys.toList(),title)
                positions[k] = at + 1
                current[row.key] = row
            }
            for (k in listOf("ownCareKinds","careLogs")) assertEquals(expected.getValue(k).jsonArray.size,positions[k] ?: 0,title)
        }
    }

    @Test
    fun aCareKindCannotBeChangedAcrossCollectionBoundaries() {
        val row = RawRecord.read(RecordSpace(RecordOwner.Collection,"other"),"ownCareKinds","""{"id":"00000000-0000-0000-0000-000000000001"}""")
        assertFailsWith<IllegalArgumentException> { OwnCareKindWrites(context,CollectionRole.Editor).remove(listOf(row),row.key.id) }
    }

    @Test
    fun aKindThatCountsAsSomethingElseCannotBeRenamedOrToggledButCanBeRemoved() {
        // "Rotated" reads as a CareKind, but an own kind may only count as nothing, watering or feed.
        val row = RawRecord.read(space,"ownCareKinds","""{"id":"00000000-0000-0000-0000-000000000001","name":"Mist","countsAs":"Rotated","onHistory":false,"createdAt":"2026-03-01T00:00:00.0000000+00:00","updatedAt":"2026-03-01T00:00:00.0000000+00:00","deletedAt":null}""")
        val writes = OwnCareKindWrites(context,CollectionRole.Editor)
        assertFailsWith<IllegalArgumentException> { writes.rename(listOf(row),row.key.id,"Dew") }
        assertFailsWith<IllegalArgumentException> { writes.setOnHistory(listOf(row),row.key.id,true) }
        assertEquals(1,writes.remove(listOf(row),row.key.id).size)
    }
}

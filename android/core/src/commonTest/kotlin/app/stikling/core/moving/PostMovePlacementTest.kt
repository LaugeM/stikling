package app.stikling.core.moving

import app.stikling.core.care.SubjectType
import app.stikling.core.goldenVectors
import app.stikling.core.storage.*
import app.stikling.core.storage.RecordOwner
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import app.stikling.core.today.*
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class PostMovePlacementTest {
    private val space = RecordSpace(RecordOwner.Collection,"synthetic")
    private fun JsonObject.s(k: String) = this[k]!!.jsonPrimitive.content

    @Test
    fun eachPlacementMatchesTheSavedSubjectsAndHistoryInOrder() {
        val cases = wireJson.parseToJsonElement(goldenVectors("moving-placement")).jsonObject["cases"]!!.jsonArray
        assertTrue(cases.size >= 13)
        for (case in cases) {
            val item = case.jsonObject
            val title = item.s("name")
            val x = item["input"]!!.jsonObject
            val expected = item["expected"]!!.jsonObject
            var id = 901
            val c = WriteContext(space,Instant.parse(x.s("now")),TimeZone.UTC,x.s("person")) {
                "abcdef00-1234-4567-89ab-" + (id++).toString().padStart(12,'0')
            }
            fun rows(key: String, kind: String) = x[key]!!.jsonArray.map { RawRecord.read(space,kind,it.toString()) }
            val rooms = rows("rooms","places")
            val plants = rows("plants","plants")
            val propagations = rows("batches","propagations")
            val moves = x["moves"]!!.jsonArray.map { a -> a.jsonObject.let {
                Placement(enumValueOf<SubjectType>(it.s("type")),it.s("id").uppercase(),it.s("room").uppercase())
            } }
            val service = PostMovePlacement(c,enumValueOf<CollectionRole>(x.s("role")))
            if (expected["refused"]!!.jsonPrimitive.boolean) {
                assertFailsWith<IllegalArgumentException>(title) { service.place(moves,rooms,plants,propagations) }
                assertEquals(0,expected["writes"]!!.jsonArray.size,title)
                continue
            }
            val result = service.place(moves,rooms,plants,propagations)
            assertEquals(expected["count"]!!.jsonPrimitive.int,result.count,title)
            val oracle = expected["writes"]!!.jsonArray
            assertEquals(oracle.size,result.writes.size,title)
            val saved = (plants + propagations).associateBy { it.key }.toMutableMap()
            result.writes.forEachIndexed { index, write ->
                val row = when (write) {
                    is RecordWrite.New -> write.record.also { assertFalse(it.key in saved,title) }
                    is RecordWrite.Edit -> saved.getValue(write.key).edit(write.edits)
                }
                val record = oracle[index].jsonObject
                assertEquals(record.s("kind"),row.key.kind,title)
                val data = record["record"]!!.jsonObject
                assertEquals(data,row.data,title)
                if (write is RecordWrite.New) assertEquals(data.keys.toList(),row.data.keys.toList(),title)
                saved[row.key] = row
            }
        }
    }
}

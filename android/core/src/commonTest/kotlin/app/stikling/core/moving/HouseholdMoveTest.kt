package app.stikling.core.moving

import app.stikling.core.goldenVectors
import app.stikling.core.storage.*
import app.stikling.core.storage.RecordOwner
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import app.stikling.core.today.*
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class HouseholdMoveTest {
    private val space = RecordSpace(RecordOwner.Collection,"synthetic")
    private fun JsonObject.s(k: String) = this[k]!!.jsonPrimitive.content

    @Test
    fun eachHouseholdMoveMatchesEveryWriteAndAllFourCounts() {
        val cases = wireJson.parseToJsonElement(goldenVectors("moving-house")).jsonObject["cases"]!!.jsonArray
        assertTrue(cases.size >= 16)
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
            val choices = x["choices"]!!.jsonArray.map { a -> a.jsonObject.let {
                RoomPlan(it.s("roomId").uppercase(),enumValueOf<RoomMove>(it.s("move")),it["newRoom"]?.jsonPrimitive?.contentOrNull)
            } }
            val service = HouseholdMove(c,enumValueOf<CollectionRole>(x.s("role")))
            fun run() = service.move(LocalDate.parse(x.s("day")),choices,rooms,plants,propagations)
            if (expected["refused"]!!.jsonPrimitive.boolean) {
                assertFailsWith<IllegalArgumentException>(title) { run() }
                assertEquals(0,expected["writes"]!!.jsonArray.size,title)
                continue
            }
            val result = run()
            val counts = expected["result"]!!.jsonObject
            assertEquals(counts["newRooms"]!!.jsonPrimitive.int,result.newRooms,title)
            assertEquals(counts["moved"]!!.jsonPrimitive.int,result.moved,title)
            assertEquals(counts["toPlace"]!!.jsonPrimitive.int,result.toPlace,title)
            assertEquals(counts["marked"]!!.jsonPrimitive.int,result.marked,title)
            val oracle = expected["writes"]!!.jsonArray
            assertEquals(oracle.size,result.writes.size,title)
            val saved = (plants + propagations + rooms).associateBy { it.key }.toMutableMap()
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

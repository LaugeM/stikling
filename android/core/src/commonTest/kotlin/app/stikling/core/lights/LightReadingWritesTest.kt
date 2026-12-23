package app.stikling.core.lights

import app.stikling.core.goldenVectors
import app.stikling.core.storage.*
import app.stikling.core.storage.RecordOwner
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import app.stikling.core.today.*
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class LightReadingWritesTest {
    private val space = RecordSpace(RecordOwner.Collection,"synthetic")
    private fun JsonObject.s(k: String) = getValue(k).jsonPrimitive.content

    @Test
    fun actionsMatchTheCompleteOrderedWritesFromBothServices() {
        val cases = wireJson.parseToJsonElement(goldenVectors("light-reading-writes")).jsonObject.getValue("cases").jsonArray
        assertTrue(cases.size >= 60)
        val mismatches = mutableListOf<String>()
        for (case in cases) {
            val item = case.jsonObject
            val name = item.s("name")
            try { compareCase(item, name) } catch (problem: AssertionError) {
                mismatches += "$name: ${problem.message}"
            } catch (problem: Exception) {
                mismatches += "$name: ${problem.message}"
            }
        }
        assertTrue(mismatches.isEmpty(), mismatches.joinToString("\n"))
    }

    private fun compareCase(item: JsonObject, name: String) {
        val input = item.getValue("input").jsonObject
        val action = input.s("action")
        val key = input.s("id")
        val expected = item.getValue("expected").jsonObject
        fun rows(k: String, kind: String = k) = input.getValue(k).jsonArray.map { RawRecord.read(space,kind,it.toString()) }
        val ids = input.getValue("ids").jsonArray.iterator()
        val ctx = WriteContext(space,Instant.parse(input.s("now")),UtcOffset(hours=1).asTimeZone(),input.s("personId")) {
            assertTrue(ids.hasNext(),name); ids.next().jsonPrimitive.content
        }
        val role = enumValueOf<CollectionRole>(input.s("role"))
        val readings = action.endsWith("Reading")
        val stored = rows("rows",if(readings) "placeReadings" else "growLights")
        val world = LitCollection(rows("places"),rows("plants"),rows("propagations"))
        val fields = input.getValue("fields").jsonObject
        val lamps = GrowLampWrites(ctx,role); val meters = PlaceMeterWrites(ctx,role)
        fun run() = when(action) {
            "saveReading" -> meters.save(key,fields,stored)
            "deleteReading" -> meters.delete(key,stored)
            "saveLight" -> lamps.save(key,fields,stored,world)
            "deleteLight" -> lamps.delete(key,stored,world)
            "on","off" -> lamps.setLit(key,action=="on",stored,world)
            else -> fail(name)
        }
        val writes = expected.getValue("writes").jsonArray
        if (expected.getValue("refused").jsonPrimitive.boolean) {
            assertTrue(writes.isEmpty(),name)
            assertFailsWith<IllegalArgumentException>(name) { run() }
        } else {
            val actual = run()
            assertFalse(ids.hasNext(),name); assertEquals(writes.size,actual.size,name)
            val state = stored.associateBy { it.key }.toMutableMap()
            for ((i,w) in actual.withIndex()) {
                val raw = when(w) {
                    is RecordWrite.New -> w.record.also { assertFalse(it.key in state,name) }
                    is RecordWrite.Edit -> state.getValue(w.key).edit(w.edits)
                }
                val result = writes[i].jsonObject
                val want = result.getValue("record").jsonObject
                assertEquals(result.s("kind"),raw.key.kind,name)
                assertEquals(want,raw.data,name)
                if(w is RecordWrite.New) assertEquals(want.keys.toList(),raw.data.keys.toList(),name)
                state[raw.key] = raw
            }
        }
    }

    private val id = "abcd0000-0000-0000-0000-000000000001"
    private val room = "abcd0000-0000-0000-0000-000000000002"
    private val ctx = WriteContext(space,Instant.parse("2026-03-15T20:01:02.123456789Z"),UtcOffset.ZERO.asTimeZone(),null) { error("Unexpected id.") }

    @Test
    fun editingWithAFineClockKeepsOneSpellingAndUsesUtc() {
        val raw = RawRecord.read(space,"growLights","""{"id":"$id","name":"lamp","watts":"20","WATTS":"30","placeId":"${room.uppercase()}","updatedAt":"2026-03-15T12:00:00-03:00","extra":true}""")
        val write = GrowLampWrites(ctx,CollectionRole.Editor).save(id.uppercase(),buildJsonObject { put("watts",100); put("placeId",room) },listOf(raw),LitCollection()).single() as RecordWrite.Edit
        val row = raw.edit(write.edits).data
        assertEquals(JsonPrimitive(100),row["WATTS"]); assertEquals(row["WATTS"],row["watts"])
        assertEquals(JsonPrimitive(room.uppercase()),row["placeId"]); assertEquals(JsonPrimitive(true),row["extra"])
        assertEquals("2026-03-15T20:01:02.1234567+00:00",row.s("updatedAt"))
    }

    @Test
    fun aLightOrReadingDeletedElsewhereIsRefusedInsteadOfSavedOntoTheDeletedRow() {
        val gone = "\"deletedAt\":\"2026-03-14T12:00:00+00:00\""
        val lamp = RawRecord.read(space,"growLights","""{"id":"$id","name":"lamp","placeId":"$room",$gone}""")
        val reading = RawRecord.read(space,"placeReadings","""{"id":"$id","placeId":"$room","day":"2026-03-14","lux":100,$gone}""")
        assertFailsWith<IllegalArgumentException> {
            GrowLampWrites(ctx,CollectionRole.Editor).save(id,buildJsonObject { put("name","new") },listOf(lamp),LitCollection())
        }
        assertFailsWith<IllegalArgumentException> {
            PlaceMeterWrites(ctx,CollectionRole.Editor).save(id,buildJsonObject { put("lux",200) },listOf(reading))
        }
    }

    @Test
    fun invalidSavedDecimalsAndWrongCollectionCannotProduceDeletes() {
        val bad = RawRecord.read(space,"placeReadings","""{"id":"$id","placeId":"$room","temperatureC":"err"}""")
        assertFailsWith<IllegalArgumentException> { PlaceMeterWrites(ctx,CollectionRole.Editor).delete(id,listOf(bad)) }
        val foreign = RawRecord.read(RecordSpace(RecordOwner.Collection,"another"),"growLights","""{"id":"$id"}""")
        assertFailsWith<IllegalArgumentException> { GrowLampWrites(ctx,CollectionRole.Editor).setLit(room,false,listOf(foreign),LitCollection()) }
    }
}

package app.stikling.core.lights

import app.stikling.core.goldenVectors
import app.stikling.core.storage.*
import app.stikling.core.storage.RecordOwner
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import app.stikling.core.today.*
import kotlinx.datetime.TimeZone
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
        assertEquals(JsonPrimitive(100),row["WATTS"]); assertFalse("watts" in row)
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

    @Test fun discardedPlantFieldsOnATombstoneDoNotBlockSwitchingOnAGrowLight() = checkLightHistory(false)
    @Test fun aPlantDeletedOnlyForSyncCannotBlockLampHistoryForLivingPlants() = checkLightHistory(true)

    private fun checkLightHistory(syncOnly: Boolean) {
        val space = RecordSpace(RecordOwner.Collection, "light-history")
        fun key(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12, '0')
        fun row(kind: String, n: Int, vararg fields: Pair<String, JsonElement>) =
            RawRecord.read(space,kind,JsonObject(mapOf("id" to JsonPrimitive(key(n)),*fields)).toString())
        val ctx = WriteContext(space, Instant.parse("2026-01-02T10:00:00Z"), TimeZone.UTC, null) {key(9)}
        val room = row("places",1,"name" to JsonPrimitive("Room"))
        val living = row("plants",2,"placeId" to JsonPrimitive(key(1)))
        val discarded = row("plants",3,"deletedAt" to JsonPrimitive("2026-01-01T10:00:00Z"),"livesElsewhere" to JsonNull)
        fun gone(r: RawRecord) = if (syncOnly) RawRecord.read(space,r.key.kind, JsonObject(r.data + ("DeletedAt" to JsonNull)).toString()) else r
        val oldBatch = row("propagations",5,"deletedAt" to JsonPrimitive("2026-01-01T10:00:00Z"),"stage" to JsonNull)
        val writes = GrowLampWrites(ctx, CollectionRole.Editor).save(key(4),
            buildJsonObject { put("placeId",key(1)); put("name","Light") }, emptyList(),
            LitCollection(listOf(room),listOf(gone(discarded), living),listOf(gone(oldBatch))))
        assertEquals(listOf("growLights","timeline"), writes.map { (it as RecordWrite.New).record.key.kind })
        assertEquals(JsonPrimitive(key(2)), (writes.last() as RecordWrite.New).record.data.webField("subjectId"))
    }

    @Test fun growLightHistoryFollowsMergedRoomIdsEvenWhenOnlySyncSeesTheMergeDeletion() {
        fun key(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12,'0')
        fun row(kind: String,n: Int,body: JsonObjectBuilder.() -> Unit) =
            RawRecord.read(space,kind,buildJsonObject { put("id",key(n)); body() }.toString())
        val stamp = "2026-01-01T10:00:00Z"
        val kept = row("places",2) { put("name","West room") }
        val spot = row("places",3) { put("name","Window"); put("roomId",key(1)) }
        val plant = row("plants",4) { put("placeId",key(1)) }
        val cutting = row("propagations",5) { put("placeId",key(3)) }
        val gone = row("plants",6) { put("placeId",key(1)); put("deletedAt",stamp); put("DeletedAt",JsonNull); put("livesElsewhere",JsonNull) }
        val failed = row("propagations",7) { put("placeId",key(3)); put("stage","Failed") }
        val expected = listOf("Plant" to key(4),"Propagation" to key(5))
        fun recipients(writes: List<RecordWrite>) = writes.drop(1).map {
            val line = (it as RecordWrite.New).record
            assertEquals("timeline",line.key.kind)
            line.data.s("subjectType") to line.data.s("subjectId")
        }
        for (mixed in listOf(false,true)) {
            val old = row("places",1) {
                put("mergedIntoId",kept.key.id); put("deletedAt",stamp)
                if (mixed) put("DeletedAt",JsonNull)
            }
            val collection = LitCollection(listOf(old,spot,kept),listOf(plant,gone),listOf(cutting,failed))
            var next = 20
            val writer = GrowLampWrites(ctx.copy(newId={ key(next++) }),CollectionRole.Editor)
            val directory = RoomScreenEdits.places(collection.places,ctx)
            assertTrue(directory.isIn(plant.data.s("placeId"),kept.key.id))
            assertTrue(directory.isIn(cutting.data.s("placeId"),kept.key.id))
            val added = writer.save(key(8),buildJsonObject { put("name","Desk lamp"); put("placeId",kept.key.id) },emptyList(),collection)
            val lamp = (added.first() as RecordWrite.New).record
            assertEquals("growLights",lamp.key.kind)
            assertEquals(expected,recipients(added),"Added, mixed=$mixed")
            // Two ids for the same room do not mean the light moved away and came back.
            val same = writer.save(lamp.key.id,buildJsonObject { put("placeId",old.key.id) },listOf(lamp),collection)
            assertEquals(lamp.key,(same.single() as RecordWrite.Edit).key)
            val removed = writer.delete(lamp.key.id,listOf(lamp),collection)
            assertEquals(lamp.key,(removed.first() as RecordWrite.Edit).key)
            assertEquals(expected,recipients(removed),"Removed, mixed=$mixed")
        }
    }
}

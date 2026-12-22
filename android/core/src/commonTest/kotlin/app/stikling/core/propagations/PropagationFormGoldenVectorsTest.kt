package app.stikling.core.propagations

import app.stikling.core.goldenVectors
import app.stikling.core.storage.*
import app.stikling.core.storage.RecordOwner
import app.stikling.core.sync.*
import app.stikling.core.today.*
import kotlinx.datetime.*
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class PropagationFormGoldenVectorsTest {
    private val space = RecordSpace(RecordOwner.Collection,"synthetic")
    private fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12,'0')

    @Test
    fun creatingAndRetryingTheFormMatchesTheWebWritesInOrder() {
        val cases = wireJson.parseToJsonElement(goldenVectors("propagation-form-create")).jsonObject.getValue("cases").jsonArray
        assertTrue(cases.size >= 12)
        for (c in cases.map { it.jsonObject }) {
            val name = c["name"].string!!
            val input = c.getValue("input").jsonObject
            val expected = c.getValue("expected").jsonObject
            val ids = input.getValue("ids").jsonArray.iterator()
            val ctx = WriteContext(space,Instant.parse(input["now"].string!!), UtcOffset.parse(input["offset"].string!!).asTimeZone(),
                input["person"].string) { assertTrue(ids.hasNext(),name); ids.next().string!! }
            fun rows(key: String, kind: String) = input.getValue(key).jsonArray.map { RawRecord.read(space,kind,it.toString()) }
            val old = input["old"]?.takeUnless { it == JsonNull }?.let { RawRecord.read(space,"propagations",it.toString()) }
            val photos = input.getValue("photos").jsonArray.map { it.jsonObject }.map { p ->
                val t = p["takenAt"].string!!
                PlantLogPhoto(p["id"].string!!,PlantLogMoment(Instant.parse(t), if (t.endsWith('Z')) UtcOffset.ZERO else UtcOffset.parse(t.takeLast(6))))
            }
            val action = {
                PropagationFormWrites(ctx,CollectionRole.valueOf(input["role"].string!!)).create(input["id"].string!!,
                    input.getValue("fields").jsonObject,photos,old,rows("parents","plants"),rows("timeline","timeline"))
            }
            if (expected.getValue("rejected").jsonPrimitive.boolean) assertFailsWith<IllegalArgumentException>(name) { action() }
            else {
                val writes = action()
                val records = writes.map { when (it) {
                    is RecordWrite.New -> it.record
                    is RecordWrite.Edit -> old!!.edit(it.edits)
                } }
                val all = expected.getValue("batches").jsonArray + expected.getValue("history").jsonArray
                assertEquals(all.size,records.size,name)
                all.zip(records).forEach { (want, got) -> assertEquals(want.toString(),got.data.toString(),name) }
            }
            assertFalse(ids.hasNext(),name)
        }
    }

    @Test
    fun editingTheFormMatchesEverySavedRecordAndTheLastHistoryId() {
        val cases = wireJson.parseToJsonElement(goldenVectors("propagation-form-edit")).jsonObject.getValue("cases").jsonArray
        assertTrue(cases.size >= 13)
        for (c in cases.map { it.jsonObject }) {
            val name = c["name"].string!!
            val input = c.getValue("input").jsonObject
            val wanted = c.getValue("expected").jsonObject
            val ids = input.getValue("ids").jsonArray.iterator()
            val ctx = WriteContext(space,Instant.parse(input["now"].string!!), UtcOffset.parse(input["offset"].string!!).asTimeZone(),
                input["person"].string) { assertTrue(ids.hasNext(),name); ids.next().string!! }
            val old = RawRecord.read(space,"propagations",input.getValue("before").toString())
            val act = { PropagationFormWrites(ctx,CollectionRole.Editor).update(old,input.getValue("fields").jsonObject) }
            if (wanted.getValue("rejected").jsonPrimitive.boolean) assertFailsWith<IllegalArgumentException>(name) { act() }
            else {
                val result = act()
                val saved = result.writes.map { w -> when(w) {
                    is RecordWrite.New -> w.record
                    is RecordWrite.Edit -> old.edit(w.edits)
                } }
                val all = wanted.getValue("batches").jsonArray + wanted.getValue("history").jsonArray
                assertEquals(wanted["entry"].string,result.entryId,name)
                assertEquals(all.size,saved.size,name)
                all.zip(saved).forEach { (expected,raw) -> assertEquals(expected.toString(),raw.data.toString(),name) }
            }
            assertFalse(ids.hasNext(),name)
        }
    }

    @Test
    fun aMoveIntoAnIlluminatedRoomAddsThePlaceAndLightToTheSameEntry() {
        val old = RawRecord.read(space,"propagations","""{"id":"${id(4)}","nickname":"One"}""")
        val key = id(6)
        val places = Places(listOf(app.stikling.core.model.Place(key,"Studio")))
        val lookups = app.stikling.core.plantform.PlantLookups(places,listOf(app.stikling.core.model.GrowLight(id(12),"Strip",key)))
        val ctx = WriteContext(space,Instant.parse("2026-12-18T07:15:42Z"),UtcOffset.ZERO.asTimeZone(),null) { id(9) }
        val fields = buildJsonObject { put("PLACEID",key.uppercase()) }
        val edit = PropagationFormWrites(ctx,CollectionRole.Editor).update(old,fields,lookups)
        assertEquals(id(9),edit.entryId)
        val line = (edit.writes.last() as RecordWrite.New).record.data["text"].string
        assertEquals("Placed in Studio\nNow under a grow light: Strip",line)
        for (role in listOf(CollectionRole.Helper,CollectionRole.Viewer)) {
            assertFailsWith<IllegalArgumentException> { PropagationFormWrites(ctx,role).update(old,fields,lookups) }
        }
    }

    @Test
    fun anUnreadablePhotoListRejectsTheRetryBeforeAnyHistoryIdIsAllocated() {
        val old = RawRecord.read(space,"propagations","""{"id":"${id(4)}","nickname":"One"}""")
        val item = RawRecord.read(space,"timeline","""{"id":"${id(8)}","subjectId":"${id(4)}","photoIds":42}""")
        val ctx = WriteContext(space,Instant.parse("2026-12-18T07:15:42Z"),UtcOffset.ZERO.asTimeZone(),null) {
            fail("No history id must be allocated.")
        }
        assertFailsWith<IllegalArgumentException> { PropagationFormWrites(ctx,CollectionRole.Editor).create(id(4),JsonObject(emptyMap()),
            existing=old,timeline=listOf(item)) }
    }

    @Test
    fun retriesKeepTheSpellingAndNumberRepresentationOfUnchangedFields() {
        val data = """{"id":"${id(4)}","nickname":"One","NICKNAME":"Last","initialCount":"2","cormSizeMm":"2.500","future":42}"""
        val old = RawRecord.read(space,"propagations",data)
        val ctx = WriteContext(space,Instant.parse("2026-12-18T07:15:42Z"),UtcOffset.ZERO.asTimeZone(),null) { id(9) }
        val writes = PropagationFormWrites(ctx,CollectionRole.Editor).create(id(4).uppercase(),
            buildJsonObject { put("nIckName","Now"); put("initialCount",2) },existing=old)
        val row = old.edit((writes.first() as RecordWrite.Edit).edits).data
        assertEquals(JsonPrimitive("Now"),row["NICKNAME"]); assertFalse("nickname" in row)
        assertEquals(JsonPrimitive("2"),row["initialCount"]); assertEquals(JsonPrimitive("2.500"),row["cormSizeMm"])
        assertEquals(JsonPrimitive(42),row["future"])
    }
}

package app.stikling.core.propagations

import app.stikling.core.goldenVectors
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import app.stikling.core.today.*
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class OutcomeWireRulesTest {
    private val space = RecordSpace(RecordOwner.Collection,"synthetic")
    private val person = "abcdef00-1234-4567-89ab-000000000007"
    private val id = "abcdef00-1234-4567-89ab-000000000101"
    private val ctx = WriteContext(space,Instant.parse("2026-12-18T07:15:42.1234567Z"),UtcOffset(hours=1).asTimeZone(),person) {
        "abcdef00-1234-4567-89ab-000000000151"
    }
    private fun batch(extra:String) = RawRecord.read(space,"propagations","""{"id":"$id","nickname":"Cut","initialCount":3,"startedOn":"2026-12-06",$extra}""")
    private fun entry(kind:String, creator:String, text:String) = RawRecord.read(space,"timeline",buildJsonObject {
        put("id","abcdef00-1234-4567-89ab-000000000129");put("kind",kind);put("subjectType","Propagation");put("subjectId",id.uppercase())
        put("text",text);put("createdBy",creator)
    }.toString())

    @Test fun webServiceWireEdgesMatchWithoutRewritingUntouchedFields() {
        val examples = wireJson.parseToJsonElement(goldenVectors("propagation-outcome-wire")).jsonObject.getValue("cases").jsonArray
        for (case in examples.map { it.jsonObject }) {
            val i = case.getValue("input").jsonObject
            val e = case.getValue("expected").jsonObject
            val editor = PropagationOutcomes(ctx,CollectionRole.Editor)
            when {
                "requested" in i -> {
                    val r = RawRecord.read(space,"propagations",i.getValue("record").toString())
                    val w = editor.setSpare(r,i.getValue("requested").jsonPrimitive.int)
                    val after = if(w.isEmpty()) r else r.edit((w.single() as RecordWrite.Edit).edits)
                    assertEquals(e.getValue("spares").jsonPrimitive.int, after.data.getValue("SPARECOUNT").jsonPrimitive.int)
                    assertEquals(r.data["INITIALCOUNT"],after.data["INITIALCOUNT"])
                }
                "creator" in i -> {
                    val r = entry("Note",i.getValue("creator").jsonPrimitive.content,"water")
                    val got = runCatching { PropagationOutcomes(ctx,CollectionRole.Helper).deleteEntry(null,r,emptyList()) }
                    assertEquals(e.getValue("allowed").jsonPrimitive.boolean,got.isSuccess)
                    val deleted = got.getOrNull()?.writes?.singleOrNull() as? RecordWrite.Edit
                    assertEquals(e.getValue("removed").jsonPrimitive.boolean,deleted?.let { r.edit(it.edits).data["deletedAt"] != null } ?: false)
                }
                "text" in i -> {
                    val got = editor.deleteEntry(batch(""""firstRootOn":"2026-12-08""""),entry("Change",person,i.getValue("text").jsonPrimitive.content),emptyList())
                    assertEquals(e.getValue("count").jsonPrimitive.int,got.cleared.size)
                }
                "size" in i -> {
                    val got = runCatching { editor.markFailed(batch(""""cormSizeMm":""" + i.getValue("size")),1) }
                    assertEquals(e.getValue("valid").jsonPrimitive.boolean,got.isSuccess)
                }
                else -> fail("Unknown edge case.")
            }
        }
    }

    private fun n(last:Int) = "abcdef00-1234-4567-89ab-" + last.toString().padStart(12,'0')
    private fun photo(last:Int, creator:String = person) =
        RawRecord.read(space,"photos","""{"id":"${n(last)}","subjectId":"$id","createdBy":"$creator","future":1}""")
    private fun measurement(last:Int, entry:Int) =
        RawRecord.read(space,"measurements","""{"id":"${n(last)}","subjectId":"$id","entryId":"${n(entry)}","value":2}""")
    private fun noteWithPhotos(kind:String, text:String) = RawRecord.read(space,"timeline",JsonObject(entry(kind,person,text).data +
        ("photoIds" to JsonArray(listOf(n(31),n(32).uppercase(),n(33),n(31)).map(::JsonPrimitive)))).toString())
    private val stored = listOf(photo(31),photo(32,n(8)),photo(34),measurement(41,129),measurement(42,130),
        RawRecord.read(space,"measurements","""{"id":"${n(43)}","entryId":"${n(129)}","deletedAt":"2026-12-10T10:00:00Z"}"""))
    private fun RemovedBatchEntry.keys() = writes.map { it as RecordWrite.Edit; it.key.kind + " " + it.key.id.takeLast(3) }

    @Test fun anEditorDeletesAnEntryWithItsPhotosMeasurementsAndTheCover() {
        val batch = batch(""""firstRootOn":"2026-12-08","coverPhotoId":"${n(32)}","future":1""")
        val editor = PropagationOutcomes(ctx,CollectionRole.Editor)
        val rooted = editor.deleteEntry(batch,noteWithPhotos("Change","First root on day 2"),stored)
        assertEquals(listOf("photos 031","photos 032","propagations 101","timeline 129","measurements 041"),rooted.keys())
        assertEquals(listOf(PropagationMilestone.FirstRoot),rooted.cleared)
        val after = batch.edit((rooted.writes[2] as RecordWrite.Edit).edits).data
        assertEquals(listOf(JsonNull,JsonNull,JsonPrimitive(1)),listOf("firstRootOn","coverPhotoId","future").map(after::get))
        val gone = stored.first().edit((rooted.writes.first() as RecordWrite.Edit).edits).data
        assertEquals(gone["updatedAt"],gone["deletedAt"])
        assertEquals(JsonPrimitive(1),gone["future"])

        val other = batch(""""coverPhotoId":"${n(34)}"""")
        assertEquals(listOf("photos 031","photos 032","timeline 129","measurements 041"),editor.deleteEntry(other,noteWithPhotos("Note","Hi"),stored).keys())
        assertEquals(listOf("photos 031","photos 032","timeline 129","measurements 041"),editor.deleteEntry(null,noteWithPhotos("Note","Hi"),stored).keys())
    }

    @Test fun anEntryAndItsPhotosAreDeletedAtTheLatestOfTheirTimes() {
        // Dated by a clock that was hours ahead, which is right again now
        fun RawRecord.dated(at:String) = RawRecord.read(space,key.kind,JsonObject(data + ("updatedAt" to JsonPrimitive(at))).toString())
        val editor = PropagationOutcomes(ctx,CollectionRole.Editor)
        for ((photoAt,entryAt) in listOf("2026-12-18T10:15:00.0000000+00:00" to "2026-12-18T09:55:00.0000000+00:00",
            "2026-12-18T09:55:00.0000000+00:00" to "2026-12-18T10:15:00.0000000+00:00")) {
            val entry = noteWithPhotos("Note","Hi").dated(entryAt)
            val rows = listOf(stored[0].dated(photoAt)) + stored.drop(1)
            val removed = editor.deleteEntry(null,entry,rows)
            assertEquals(listOf("photos 031","photos 032","timeline 129","measurements 041"),removed.keys())
            val before = (rows + entry).associateBy { it.key }
            val after = removed.writes.map { before.getValue((it as RecordWrite.Edit).key).edit(it.edits).data }
            for (gone in after.take(3)) assertEquals(listOf(JsonPrimitive("2026-12-18T10:15:00.0000001+00:00")),listOf("updatedAt","deletedAt").map(gone::get).distinct())
            assertEquals(JsonPrimitive("2026-12-18T07:15:42.1234567+00:00"),after.last()["deletedAt"])
        }
    }

    @Test fun aBatchThatCouldNotBeSavedStillLosesItsCoverWithTheEntry() {
        val faulty = batch(""""failedCount":9,"coverPhotoId":"${n(31)}"""")
        val removed = PropagationOutcomes(ctx,CollectionRole.Editor).deleteEntry(faulty,noteWithPhotos("Note","Hi"),stored)
        assertEquals(JsonNull,faulty.edit((removed.writes[2] as RecordWrite.Edit).edits).data["coverPhotoId"])
    }

    @Test fun aHelperDeletesOnlyTheirOwnPhotosAndNoMeasurements() {
        val batch = batch(""""coverPhotoId":"${n(31)}"""")
        val removed = PropagationOutcomes(ctx,CollectionRole.Helper).deleteEntry(batch,noteWithPhotos("Note","Hi"),stored)
        assertEquals(listOf("photos 031","timeline 129"),removed.keys())
    }

    @Test fun newlySoldCuttingsKeepTheScaleOfTheTypedPrice() {
        val sale = PropagationOutcomes(ctx,CollectionRole.Editor).giveAway(batch(""""spareCount":1"""),1,soldFor="2.50")
        val row = (sale.last() as RecordWrite.New).record.data
        assertEquals("2.50",row.getValue("price").jsonPrimitive.content)
        assertEquals("Sold 1 for 2.5",row.getValue("text").jsonPrimitive.content)
    }
}

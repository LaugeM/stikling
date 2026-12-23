package app.stikling.core.timeline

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

class HistoryWritesTest {
    private val space = RecordSpace(RecordOwner.Collection,"synthetic")
    private fun JsonObject.s(k: String) = this[k]?.jsonPrimitive?.contentOrNull
    private fun vectors() = wireJson.parseToJsonElement(goldenVectors("history-actions")).jsonObject["cases"]!!.jsonArray

    @Test
    fun eachActionMatchesTheRecordsWrittenByTheWebServices() {
        val vectors = vectors()
        assertTrue(vectors.size >= 76)
        val failures = mutableListOf<String>()
        for (vector in vectors) {
            val item = vector.jsonObject
            try { checkVector(item) } catch (e: Throwable) {
                failures.add(item.s("name")+"\n"+(e.message ?: e.toString()))
            }
        }
        assertEquals(emptyList(),failures)
    }
    private fun checkVector(item: JsonObject) {
        val title = item.s("name")!!
        val x = item["input"]!!.jsonObject
        val expected = item["expected"]!!.jsonObject
        val c = WriteContext(space,Instant.parse(x.s("now")!!),UtcOffset.parse(x.s("zone")!!).asTimeZone(),x.s("personId")) { x.s("fresh")!! }
        val role = enumValueOf<CollectionRole>(x.s("role")!!)
        val h = HistoryWrites(c,role,x.s("language") == "da-DK")
        val marks = HistoryPhotoMarkup(c,role)
        fun stored(k: String, kind: String) = x[k]!!.jsonArray.map { RawRecord.read(space,kind,it.toString()) }
        val entries = stored("entries","timeline")
        val photos = stored("photos","photos")
        val drawings = stored("marks","photoMarkups")
        val measurements = stored("measurements","measurements")
        val flag = x["flag"]!!.jsonPrimitive.boolean
        val numbers = x["pts"]!!.jsonArray.map { it.jsonPrimitive.double }
        val p = MarkPoints(numbers[0],numbers[1],numbers[2],numbers[3])
        val mark = x.s("markId")!!
        fun draw(r: HistoryMarkupResult) = JsonPrimitive(r.id) to r.writes
        fun act(): Pair<JsonElement,List<RecordWrite>> = when(x.s("action")) {
            "set" -> JsonNull to h.setComesBack(entries.first(),x.s("day")?.let { LocalDate.parse(it) })
            "done" -> JsonNull to h.markCameBackDone(entries.first())
            "again" -> JsonNull to h.bringBackAgain(entries.first())
            "hide" -> JsonNull to h.setPhotoHiddenFromPublicPage(photos.first(),flag)
            "ensure" -> h.ensureOnHistory(photos.first(),entries).let { JsonPrimitive(it.isNotEmpty()) to it }
            "clean" -> JsonNull to h.removeEmptiedEntries(x.s("subject")!!,x.s("photoId")!!,entries,photos,measurements,flag)
            "add" -> draw(marks.add(x.s("photoId")!!,enumValueOf<HistoryMarkupShape>(x.s("shape")!!),p))
            "move" -> draw(marks.move(drawings,mark,p))
            "label" -> draw(marks.setLabel(drawings,mark,x.s("label")))
            "remove" -> JsonNull to marks.remove(drawings,mark)
            else -> fail(title)
        }
        if (expected["refused"]!!.jsonPrimitive.boolean) {
            assertFailsWith<IllegalArgumentException>(title) { act() }
            assertTrue(expected["writes"]!!.jsonArray.isEmpty(),title)
            return
        }
        val (result,writes) = act()
        assertEquals(expected["result"],result,title)
        val reference = expected["writes"]!!.jsonArray
        assertEquals(reference.size,writes.size,title)
        val all = (entries + photos + drawings + measurements).associateBy { it.key }.toMutableMap()
        writes.forEachIndexed { index, write ->
            val row = when(write) {
                is RecordWrite.New -> write.record.also { assertFalse(it.key in all,title) }
                is RecordWrite.Edit -> all.getValue(write.key).edit(write.edits)
            }
            val w = reference[index].jsonObject
            val data = w["record"]!!.jsonObject
            assertEquals(space,row.key.space,title)
            assertEquals(w.s("kind"),row.key.kind,title)
            assertEquals(data,row.data,title)
            if (write is RecordWrite.New) assertEquals(data.keys.toList(),row.data.keys.toList(),title)
            all[row.key] = row
        }
    }

    private val fixed = WriteContext(space,Instant.parse("2026-04-04T10:00:00Z"),UtcOffset.ZERO.asTimeZone(),null) {
        "01000000-0000-0000-0000-000000000003"
    }
    private val pid = "01000000-0000-0000-0000-000000000001"
    private val eid = "01000000-0000-0000-0000-000000000002"

    @Test
    fun writesCannotCrossCollectionBoundaries() {
        val other = RecordSpace(RecordOwner.Collection,"elsewhere")
        val row = RawRecord.read(other,"timeline","""{"id":"$eid"}""")
        assertFailsWith<IllegalArgumentException> { HistoryWrites(fixed,CollectionRole.Editor).markCameBackDone(row) }
        val mark = RawRecord.read(other,"photoMarkups","""{"id":"$eid","shape":"Arrow"}""")
        assertFailsWith<IllegalArgumentException> { HistoryPhotoMarkup(fixed,CollectionRole.Editor).remove(listOf(mark),eid) }
    }

    @Test
    fun anUnreadableSecondEntryCannotReturnTheFirstDeletion() {
        fun row(id: String, links: String) = RawRecord.read(space,"timeline",
            """{"id":"$id","subjectId":"$pid","kind":"Note","photoIds":$links}""")
        val good = row(eid,"[\"$pid\"]")
        val bad = row("01000000-0000-0000-0000-000000000003","[9]")
        assertFailsWith<IllegalArgumentException> {
            HistoryWrites(fixed,CollectionRole.Editor).removeEmptiedEntries(pid,pid,listOf(good,bad),emptyList(),emptyList())
        }
    }

    @Test
    fun aLastIdThatNamesAnotherRecordIsNotPatched() {
        val row = RawRecord.read(space,"timeline","""{"id":"$eid","Id":"$pid","kind":"Note"}""")
        assertFailsWith<IllegalArgumentException> { HistoryWrites(fixed,CollectionRole.Editor).markCameBackDone(row) }
    }

    @Test
    fun nonFiniteNewCoordinatesAreReplacedWithTheMiddleValue() {
        val write = HistoryPhotoMarkup(fixed,CollectionRole.Editor).add(pid,HistoryMarkupShape.Circle,
            MarkPoints(Double.NaN,Double.POSITIVE_INFINITY,Double.NEGATIVE_INFINITY,0.0)).writes.single() as RecordWrite.New
        val data = write.record.data
        assertEquals(listOf(.5,.5,.5,0.0),listOf("x1","y1","x2","y2").map { data[it]!!.jsonPrimitive.double })
    }
}

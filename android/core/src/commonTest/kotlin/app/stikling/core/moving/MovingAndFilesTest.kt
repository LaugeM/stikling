package app.stikling.core.moving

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

class MovingAndFilesTest {
    private val space = RecordSpace(RecordOwner.Collection,"synthetic")
    private fun JsonObject.s(k: String) = this[k]?.jsonPrimitive?.contentOrNull

    @Test
    fun eachActionMatchesTheRecordsWrittenByTheServices() {
        val cases = wireJson.parseToJsonElement(goldenVectors("moving-and-files")).jsonObject["cases"]!!.jsonArray
        assertTrue(cases.size >= 30)
        for (case in cases) {
            val item = case.jsonObject
            val title = item.s("name")!!
            val x = item["input"]!!.jsonObject
            val expected = item["expected"]!!.jsonObject
            val c = WriteContext(space, Instant.parse(x.s("now")!!), TimeZone.UTC,x.s("person")) { error("Unexpected id.") }
            val role = enumValueOf<CollectionRole>(x.s("role")!!)
            val files = FileMetadataWrites(c,role)
            val moving = MovingWrites(c,role)
            val kind = if (x.s("action") == "useAgain") "places" else "files"
            val rows = x["rows"]!!.jsonArray.map { RawRecord.read(space,kind,it.toString()) }
            var renamed: Boolean? = null
            val key = x.s("id")!!.uppercase()
            fun run(): List<RecordWrite> = when (x.s("action")) {
                "add" -> files.add(rows,enumValueOf(x.s("type")!!),x.s("subjectId")!!,key,x.s("name"),"application/pdf",x["size"]!!.jsonPrimitive.long)
                "rename" -> files.rename(rows,key,x.s("name")).also { renamed = it.renamed }.writes
                "delete" -> files.delete(rows,key)
                "useAgain" -> moving.useAgain(rows,key)
                else -> fail(title)
            }
            if (expected["refused"]!!.jsonPrimitive.boolean) {
                assertFailsWith<IllegalArgumentException>(title) { run() }
                assertEquals(0,expected["writes"]!!.jsonArray.size,title)
                continue
            }
            val writes = run()
            assertEquals(expected["renamed"]!!.jsonPrimitive.booleanOrNull,renamed,title)
            val oracle = expected["writes"]!!.jsonArray
            assertEquals(oracle.size,writes.size,title)
            val saved = rows.associateBy { it.key }.toMutableMap()
            writes.forEachIndexed { index, write ->
                val row = when(write) {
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

    @Test
    fun anUnreadableAttachmentCannotBeCountedAsAnEmptySlot() {
        val key = "abcdef00-1234-4567-89ab-000000000001"
        val owner = "abcdef00-1234-4567-89ab-000000000002"
        val c = WriteContext(space,Instant.parse("2026-09-11T12:00:00Z"),TimeZone.UTC,null) { error("Unexpected id.") }
        val f = FileMetadataWrites(c,CollectionRole.Editor)
        for (field in listOf(""""subjectType":{}""",""""subjectId":"no"""",""""size":"3.1"""",""""deletedAt":true""")) {
            val row = RawRecord.read(space,"files","""{"id":"$key",$field}""")
            assertFailsWith<IllegalArgumentException> { f.add(listOf(row),FileSubject.Order,owner,key,"X","",0) }
        }
    }
}

package app.stikling.core.moving

import app.stikling.core.goldenVectors
import app.stikling.core.storage.*
import app.stikling.core.storage.RecordOwner
import app.stikling.core.sync.RecordStamp
import app.stikling.core.sync.SyncRules
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import app.stikling.core.today.*
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class MovingAndFilesTest {
    @Test
    fun readersSeeOnlyLiveAttachmentsOfThisOrder() {
        val owner = "abcdef00-1234-4567-89ab-000000000002"
        val now = Instant.parse("2026-03-03T10:00:00Z")
        val context = WriteContext(space, now, TimeZone.UTC, null) { error("Unexpected id.") }
        val rules = FileMetadataWrites(context, CollectionRole.Viewer)
        fun row(n: Int, type: String, deleted: String = "null") = RawRecord.read(space, "files",
            """{"id":"abcdef00-1234-4567-89ab-00000000000$n","SubjectId":"$owner","subjectType":$type,
                "name":"File $n","deletedAt":$deleted,"size":12,"contentType":"application/pdf"}""")
        val rows = listOf(row(1, "2"), row(2, "0"), row(3, "\"Order\"", "\"$now\""), row(4, "\"Order\""))
        assertEquals(listOf("File 1", "File 4"), rules.forOrder(rows, owner).map { it.name })
        assertTrue(rules.forOrder(rows, rows.first().key.id).isEmpty())
    }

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
    fun deletingAnAttachmentLeavesTheSyncStampAndThePageInAgreement() {
        val id = "abcdef00-1234-4567-89ab-000000000001"
        val owner = "abcdef00-1234-4567-89ab-000000000002"
        val now = Instant.parse("2026-03-03T10:00:00Z")
        val c = WriteContext(space, now, TimeZone.UTC, null) { error("Unexpected id.") }
        val row = RawRecord.read(space, "files", """{"id":"$id","subjectId":"$owner","name":"Note",
            "updatedAt":"2026-03-01T10:00:00Z","UpdatedAt":"2026-03-02T10:00:00Z",
            "deletedAt":null,"DeletedAt":null,"future":{"unit":"raw"}}""")
        val edit = FileMetadataWrites(c, CollectionRole.Editor).delete(listOf(row), id).single() as RecordWrite.Edit
        val saved = row.edit(edit.edits)
        val stamp = assertNotNull(RecordStamp.read(saved.json, TimeZone.UTC))
        assertEquals(now, stamp.updatedAt)
        assertEquals(now, stamp.deletedAt)
        assertEquals(saved.data["updatedAt"], saved.data["UpdatedAt"])
        assertEquals(saved.data["deletedAt"], saved.data["DeletedAt"])
        assertEquals(row.data["future"], saved.data["future"])
    }

    @Test
    fun renamingALiveAttachmentDoesNotSendADeletionToSync() {
        val id = "abcdef00-1234-4567-89ab-000000000001"
        val owner = "abcdef00-1234-4567-89ab-000000000002"
        val c = WriteContext(space, Instant.parse("2026-03-03T10:00:00Z"), TimeZone.UTC, null) { error("Unexpected id.") }
        val row = RawRecord.read(space, "files", """{"id":"$id","subjectId":"$owner","name":"Note",
            "updatedAt":"2026-03-01T10:00:00Z","deletedAt":"2026-03-02T10:00:00Z","DeletedAt":null}""")
        val edit = FileMetadataWrites(c, CollectionRole.Editor).rename(listOf(row), id, "Revised").writes.single() as RecordWrite.Edit
        val saved = row.edit(edit.edits)
        val stamp = assertNotNull(RecordStamp.read(saved.json, TimeZone.UTC))
        assertNull(stamp.deletedAt)
        assertEquals(JsonNull, saved.data["DeletedAt"])
    }

    @Test
    fun aFileEditAdvancesPastBothUsableStampsButDiscardsABadlyWrongClock() {
        val id = "abcdef00-1234-4567-89ab-000000000001"
        val owner = "abcdef00-1234-4567-89ab-000000000002"
        val now = Instant.parse("2026-03-03T10:00:00Z")
        val c = WriteContext(space, now, TimeZone.UTC, null) { error("Unexpected id.") }
        val service = FileMetadataWrites(c, CollectionRole.Editor)
        val earlier = "2026-03-02T10:00:00Z"
        val close = "2026-03-03T10:00:05Z"
        val later = "2026-03-08T10:00:00Z"
        val advanced = Instant.parse("2026-03-03T10:00:05.0000001Z")
        for ((exact, last, expected) in listOf(
            Triple(close, earlier, advanced),
            Triple(earlier, close, advanced),
            Triple(close, later, advanced),
            Triple(later, close, advanced),
            Triple(later, earlier, now),
            Triple(later, later, now),
        )) {
            for (deleting in listOf(false, true)) {
                val row = RawRecord.read(space, "files", """{"id":"$id","subjectId":"$owner","name":"Old",
                    "updatedAt":"$exact","UpdatedAt":"$last","deletedAt":null,"DeletedAt":null,"future":{"unit":"raw"}}""")
                val write = if (deleting) service.delete(listOf(row), id).single()
                    else service.rename(listOf(row), id, "New").writes.single()
                val saved = row.edit((write as RecordWrite.Edit).edits)
                val stamp = assertNotNull(RecordStamp.read(saved.json, TimeZone.UTC))
                val label = "$exact / $last / delete=$deleting"
                val canAdvance = exact != later
                assertEquals(canAdvance, SyncRules.replaces(saved.json, row.json, TimeZone.UTC), label)
                assertEquals(!canAdvance, SyncRules.shouldApplyPull(row.json, saved.json, TimeZone.UTC), label)
                assertEquals(expected, stamp.updatedAt, label)
                assertEquals(if (deleting) expected else null, stamp.deletedAt, label)
                assertEquals(saved.data["updatedAt"], saved.data["UpdatedAt"], label)
                assertEquals(saved.data["deletedAt"], saved.data["DeletedAt"], label)
                assertEquals(if (deleting) "Old" else "New", saved.data["name"]?.jsonPrimitive?.content, label)
                assertEquals(row.data["future"], saved.data["future"], label)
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

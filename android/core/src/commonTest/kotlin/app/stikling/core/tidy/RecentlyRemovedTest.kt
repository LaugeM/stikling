package app.stikling.core.tidy

import app.stikling.core.asTheWebReads
import app.stikling.core.doubled
import app.stikling.core.respelled
import app.stikling.core.storage.JsonEdit
import app.stikling.core.goldenVectors
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordStamp
import app.stikling.core.sync.wireJson
import app.stikling.core.today.RecordWrite
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Instant

/** Runs tests/golden-vectors/recently-removed.json: the list and the put-back writes must match Core. */
open class RecentlyRemovedTest {
    protected open fun spell(rows: JsonObject) = rows
    /** Putting back writes field names, so only the lists can be compared word for word. */
    protected open val listsOnly = false

    /** A record after a write to it, as the vectors have it. */
    protected open fun written(stored: RawRecord, edits: List<JsonEdit>): JsonElement = stored.edit(edits).data

    private val space = RecordSpace(RecordOwner.Collection, "synthetic")
    private val zone = TimeZone.UTC

    @Test
    fun anOffsetLessStampIsReadInTheZone() {
        // Copenhagen is an hour ahead of UTC in January, so the stored text reads as 09:00 there.
        // The clock is two minutes before the UTC reading, so it is less than a day behind, and without
        // the zone the stamp would advance one tick past 10:00 instead of taking the clock.
        val id = "abcdef00-1234-4567-89ab-000000000201"
        val plant = RawRecord.read(space, "plants", """{"id":"$id","nickname":"Fern",
            "createdAt":"2026-01-01T09:00:00+00:00","updatedAt":"2026-01-15T10:00:00",
            "deletedAt":"2026-01-10T09:00:00+00:00"}""")
        val copenhagen = TimeZone.of("+01:00")
        val result = RecentlyRemoved.putBack(RemovedKind.Plant, id, listOf(plant), emptyList(), emptyList(),
            emptyList(), emptySet(), Instant.parse("2026-01-15T09:58:00Z"), copenhagen,
            "abcdef00-1234-4567-89ab-000000000007", CollectionRole.Editor)
        assertTrue(result.putBack)
        val edit = result.writes.single() as RecordWrite.Edit
        val after = plant.edit(edit.edits).data
        assertEquals(JsonPrimitive("2026-01-15T09:58:00.0000000+00:00"), after["updatedAt"])
        assertEquals(JsonNull, after["deletedAt"])
    }

    @Test
    fun aCoverPhotoAndAnOwnersKindAreReadWhateverTheirNamesAreSpelled() {
        fun id(n: Int) = "abcdef00-1234-4567-89ab-${n.toString().padStart(12, '0')}"
        fun record(kind: String, n: Int, fields: String) =
            RawRecord.read(space, kind, """{"id":"${id(n)}","createdAt":"2026-01-01T09:00:00Z",$fields}""")
        val removed = """"deletedAt":"2026-01-10T09:00:00Z""""
        val plant = record("plants", 1, """"nickname":"Fern","CoverPhotoId":"${id(3)}",$removed""")
        val batch = record("propagations", 2, """"nickname":"Cutting",$removed""")
        val photo = record("photos", 4, """"subjectId":"${id(2)}","SubjectType":"Propagation",$removed""")
        val now = Instant.parse("2026-01-15T09:00:00Z")

        val items = RecentlyRemoved.list(listOf(plant), listOf(batch), listOf(photo), emptyList(), setOf(id(4)),
            now, zone).items
        assertEquals(id(3), items.single { it.kind == RemovedKind.Plant }.photoId)

        // The batch the photo belongs to is put back with it, so the photo can be seen again
        val result = RecentlyRemoved.putBack(RemovedKind.Photo, id(4), emptyList(), listOf(batch), listOf(photo),
            emptyList(), setOf(id(4)), now, zone, id(7), CollectionRole.Editor)
        assertEquals(listOf(id(2), id(4)), result.writes.map { (it as RecordWrite.Edit).key.id })
    }

    private fun cases(): List<JsonObject> =
        wireJson.parseToJsonElement(goldenVectors("recently-removed")).jsonObject.getValue("cases").jsonArray
            .map { it.jsonObject }

    private fun JsonObject.text(name: String) = getValue(name).jsonPrimitive.contentOrNull

    private fun JsonObject.records(name: String, kind: String): List<RawRecord> =
        (this[name] as? JsonArray)?.map { RawRecord.read(space, kind, spell(it.jsonObject).toString()) }.orEmpty()

    private fun JsonObject.strings(name: String): List<String> =
        (this[name] as? JsonArray)?.map { it.jsonPrimitive.content }.orEmpty()

    @Test
    fun theListAndThePutBackWritesMatchCore() {
        val all = cases()
        assertTrue(all.size >= 25)
        for (case in all) {
            val name = case.text("name")!!
            val input = case.getValue("input").jsonObject
            if (listsOnly && input.text("action") != "list") continue
            val expected = case.getValue("expected").jsonObject
            val now = Instant.parse(input.text("now")!!)
            val plants = input.records("plants", "plants")
            val propagations = input.records("propagations", "propagations")
            val photos = input.records("photos", "photos")
            val entries = input.records("timeline", "timeline")
            val withImages = input.strings("photosWithImages").toSet()
            when (input.text("action")) {
                "list" -> {
                    val report = RecentlyRemoved.list(plants, propagations, photos, entries, withImages, now, zone)
                    val items = JsonArray(report.items.map { item ->
                        buildJsonObject {
                            put("kind", item.kind.name)
                            put("id", item.id)
                            put("removedAt", RecordStamp.text(item.removedAt))
                            put("name", item.name?.let(::JsonPrimitive) ?: JsonNull)
                            put("text", item.text?.let(::JsonPrimitive) ?: JsonNull)
                            put("photoId", item.photoId?.let(::JsonPrimitive) ?: JsonNull)
                            put("owner", item.owner?.let { owner ->
                                buildJsonObject {
                                    put("id", owner.id)
                                    put("type", owner.type.name)
                                    put("name", owner.name?.let(::JsonPrimitive) ?: JsonNull)
                                    put("isRemoved", owner.isRemoved)
                                }
                            } ?: JsonNull)
                        }
                    })
                    assertEquals(expected.getValue("items"), items, name)
                    assertEquals(expected.getValue("stripped").jsonPrimitive.int, report.stripped, name)
                }
                "putBack" -> {
                    val kind = enumValueOf<RemovedKind>(input.text("kind")!!)
                    val id = input.text("id")!!
                    val role = enumValueOf<CollectionRole>(input.text("role")!!)
                    val personId = input["personId"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.content
                    val run = {
                        RecentlyRemoved.putBack(kind, id, plants, propagations, photos, entries, withImages,
                            now, zone, personId, role)
                    }
                    if (expected.getValue("refused").jsonPrimitive.boolean) {
                        assertFailsWith<IllegalArgumentException>(name) { run() }
                        continue
                    }
                    val result = run()
                    assertEquals(expected.getValue("putBack").jsonPrimitive.boolean, result.putBack, name)
                    assertEquals(expected.getValue("queueUpload"),
                        JsonArray(result.queueUpload.map(::JsonPrimitive)), name)
                    val index = (plants + propagations + photos + entries).associateBy { it.key }
                    val writes = JsonArray(result.writes.map { write ->
                        when (write) {
                            is RecordWrite.Edit -> {
                                val stored = index[write.key] ?: fail("$name: no stored record for $write")
                                buildJsonObject {
                                    put("kind", write.key.kind)
                                    put("record", written(stored, write.edits))
                                }
                            }
                            is RecordWrite.New -> fail("$name: putting back never writes a new record")
                        }
                    })
                    assertEquals(expected.getValue("writes"), writes, name)
                }
                else -> fail("$name: unknown action")
            }
        }
    }
}

/** The same vectors with every field name spelled another way, so a read by an exact name shows. */
class RespelledRecentlyRemovedTest : RecentlyRemovedTest() {
    override fun spell(rows: JsonObject) = rows.respelled() as JsonObject
    override val listsOnly = true
}

/** The server refuses a helper's note with two kind fields, so that one field keeps its single spelling. */
private fun once(row: JsonElement) = JsonObject((row as JsonObject).filterKeys { it != "Kind" })

/** The same vectors with every field under two spellings, and each write saved as the stores save it. */
open class DoubledRecentlyRemovedTest : RecentlyRemovedTest() {
    override fun spell(rows: JsonObject) = once(rows.doubled(otherFirst = false))
    override fun written(stored: RawRecord, edits: List<JsonEdit>) = stored.editToSave(edits).data.asTheWebReads()
}

class DoubledOtherFirstRecentlyRemovedTest : DoubledRecentlyRemovedTest() {
    override fun spell(rows: JsonObject) = once(rows.doubled(otherFirst = true))
}

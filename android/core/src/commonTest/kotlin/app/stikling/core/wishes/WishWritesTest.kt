package app.stikling.core.wishes

import app.stikling.core.storage.webField
import app.stikling.core.goldenVectors
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Instant
import app.stikling.core.storedRecord
import app.stikling.core.readAs

/** Runs tests/golden-vectors/wish-writes.json: each wish action must write what Stikling.Core writes. */
open class WishWritesTest {
    /** Whether the stored records have their fields spelled another way. */
    protected open val respelled = false

    private val space = RecordSpace(RecordOwner.Collection, "synthetic")

    @Test
    fun anOffsetLessStampIsReadInTheContextZone() {
        // Copenhagen is an hour ahead of UTC in January, so the stored text reads as 09:00 there.
        // The clock is two minutes before the UTC reading, so it is less than a day behind, and without
        // the zone the stamp would advance one tick past 10:00 instead of taking the clock.
        val wish = RawRecord.read(space, "wishes", """{"id":"abcdef00-1234-4567-89ab-000000000201",
            "genus":"Hoya","gotOn":null,"createdAt":"2026-01-01T09:00:00+00:00",
            "updatedAt":"2026-01-15T10:00:00","deletedAt":null}""")
        val copenhagen = WriteContext(space, Instant.parse("2026-01-15T09:58:00Z"), TimeZone.of("+01:00"),
            "abcdef00-1234-4567-89ab-000000000007") { "abcdef00-1234-4567-89ab-000000000101" }
        val result = WishWrites.markGot(wish, emptyList(), null, null, copenhagen, CollectionRole.Editor)
        assertTrue(result.marked)
        val edit = result.writes.single() as RecordWrite.Edit
        val after = wish.edit(edit.edits).data
        assertEquals(JsonPrimitive("2026-01-15T09:58:00+00:00"), after["updatedAt"])
        assertEquals(JsonPrimitive("2026-01-15"), after["gotOn"])
        assertEquals(JsonPrimitive(true), after["isGot"])
    }

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    @Test
    fun casesMatchWhatCoreWrites() {
        val vectors = wireJson.parseToJsonElement(goldenVectors("wish-writes")).jsonObject.getValue("cases").jsonArray
        assertTrue(vectors.size >= 40)
        for (vector in vectors) {
            val case = vector.jsonObject
            val name = case.text("name")!!
            val input = case.getValue("input").jsonObject
            val expected = case.getValue("expected").jsonObject
            val action = input.text("action")!!

            if (action == "display") {
                val row = input.getValue("wish").jsonObject
                assertEquals(expected["displayName"]?.let { (it as? JsonPrimitive)?.contentOrNull },
                    WishWrites.displayName(row), name)
                assertEquals(expected.getValue("isGot").jsonPrimitive.boolean, WishWrites.isGot(row), name)
                continue
            }

            val zone = UtcOffset.parse(input.text("zone")!!).asTimeZone()
            val now = Instant.parse(input.text("now")!!)
            val personId = input["personId"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.content
            val ids = input["newIds"]?.jsonArray?.map { it.jsonPrimitive.content } ?: emptyList()
            var idIndex = 0
            val context = WriteContext(space, now, zone, personId) { ids[idIndex++] }
            val role = enumValueOf<CollectionRole>(input.text("role")!!)
            val stored = input["stored"]?.jsonObject
            fun rows(kind: String): List<RawRecord> =
                stored?.get(kind)?.jsonArray?.map { storedRecord(space, kind, it.toString(), respelled) } ?: emptyList()
            val wishRows = rows("wishes")
            val photoRows = rows("photos")
            val wish = input.text("wishId")?.let { id -> wishRows.first { it.key.id == id } }
            val form = input["form"]?.jsonObject?.let { f ->
                WishForm(
                    genus = f.text("genus"), species = f.text("species"), cultivar = f.text("cultivar"),
                    nameQualifier = f.text("nameQualifier"), priority = f.text("priority"),
                    nameNote = f.text("nameNote"), name = f.text("name"), foundAt = f.text("foundAt"),
                    notes = f.text("notes"), mostToPay = f["mostToPay"]?.takeIf { it !is JsonNull })
            }

            fun run(): Pair<List<RecordWrite>, JsonElement?> = when (action) {
                "create" -> listOf(WishWrites.create(form!!, context, role)) to null
                "edit" -> listOf(WishWrites.edit(wish!!, form!!, context, role)) to null
                "delete" -> WishWrites.delete(wish!!, photoRows, context, role).let { result ->
                    result.writes to buildJsonObject {
                        put("photoIds", JsonArray(result.photoIds.map(::JsonPrimitive)))
                    }
                }
                "markGot" -> WishWrites.markGot(wish!!, photoRows, input.text("plantId"), input.text("propagationId"),
                    context, role).let { result ->
                    result.writes to buildJsonObject { put("marked", JsonPrimitive(result.marked)) }
                }
                "putBack" -> WishWrites.putBack(wish!!, context, role) to null
                else -> fail("$name: unknown action $action")
            }

            val refused = expected.getValue("refused").jsonPrimitive.boolean
            val expectedWrites = expected.getValue("writes").jsonArray
            if (refused) {
                assertFailsWith<IllegalArgumentException>(name) { run() }
                assertEquals(0, idIndex, "$name: a refused action allocates no id")
                assertEquals(0, expectedWrites.size, name)
                continue
            }

            val (writes, result) = run()
            val expectedResult = expected["result"]
            if (expectedResult == null || expectedResult is JsonNull) assertNull(result, name)
            else assertEquals(expectedResult, result, name)

            val byKey = (wishRows + photoRows).associateBy { it.key }
            assertEquals(expectedWrites.size, writes.size, name)
            writes.forEachIndexed { index, write ->
                val row = expectedWrites[index].jsonObject
                val key = when (write) {
                    is RecordWrite.New -> write.record.key
                    is RecordWrite.Edit -> write.key
                }
                assertEquals(space, key.space, name)
                assertEquals(row.text("kind"), key.kind, name)
                val data = when (write) {
                    is RecordWrite.New -> write.record.data
                    is RecordWrite.Edit -> byKey.getValue(write.key).edit(write.edits).data
                }
                val expectedRecord = row.getValue("record").jsonObject
                assertEquals(expectedRecord, data.readAs(respelled), name)
                // The text a new record is stored as has the fields in the same order as the C# entity's.
                if (write is RecordWrite.New && !respelled)
                    assertEquals(expectedRecord.keys.toList(), data.keys.toList(), "$name: field order")
            }
            assertEquals(ids.size, idIndex, "$name: every new id was used")
        }
    }

    @Test
    fun aWishWithImportedNamesShowsItsNameAndCanBeEmptied() {
        val wish = RawRecord.read(space, "wishes", """{"id":"abcdef00-1234-4567-89ab-000000000201",
            "Genus":"Hoya","Species":"carnosa","NameQualifier":"Cf","Priority":"MustHave","MostToPay":150,
            "CreatedAt":"2026-01-01T09:00:00Z","updatedAt":"2026-01-01T09:00:00Z"}""")
        assertEquals("Hoya cf. carnosa", WishWrites.displayName(wish.data))
        val context = WriteContext(space, Instant.parse("2026-12-17T12:00:00Z"), TimeZone.UTC,
            "abcdef00-1234-4567-89ab-000000000007") { fail("No new id") }

        val edit = WishWrites.edit(wish, WishForm(genus = "Hoya", species = "carnosa"), context, CollectionRole.Editor)

        val saved = wish.editToSave(edit.edits).data
        for (name in listOf("nameQualifier", "priority", "mostToPay"))
            assertEquals(JsonNull, saved.webField(name), name)
    }

    @Test
    fun aGotOrDeletedDayWithAnImportedNameCounts() {
        val plant = "abcdef00-1234-4567-89ab-000000000001"
        fun record(kind: String, fields: String) = RawRecord.read(space, kind,
            """{"id":"abcdef00-1234-4567-89ab-000000000201","genus":"Hoya","updatedAt":"2026-01-01T09:00:00Z",$fields}""")
        val context = WriteContext(space, Instant.parse("2026-12-17T12:00:00Z"), TimeZone.UTC,
            "abcdef00-1234-4567-89ab-000000000007") { fail("No new id") }
        val got = record("wishes", """"GotOn":"2026-12-01","PlantId":"$plant"""")
        val gone = """"DeletedAt":"2026-12-01T09:00:00Z""""

        assertTrue(WishWrites.isGot(got.data))
        assertEquals(plant, WishWrites.became(got)?.id)
        assertEquals(emptyList(), WishWrites.delete(record("wishes", gone), emptyList(), context, CollectionRole.Editor).writes)
        assertFailsWith<IllegalArgumentException> {
            WishWrites.removePhoto(record("photos", gone), context, CollectionRole.Editor)
        }
    }

    @Test
    fun aWishesPhotoBecomesAReferenceUnderEverySpellingOfIt() {
        val id = "abcdef00-1234-4567-89ab-000000000201"
        val plant = "abcdef00-1234-4567-89ab-000000000001"
        val wish = RawRecord.read(space, "wishes", """{"id":"$id","genus":"Hoya","updatedAt":"2026-01-01T09:00:00Z"}""")
        val context = WriteContext(space, Instant.parse("2026-12-17T12:00:00Z"), TimeZone.UTC,
            "abcdef00-1234-4567-89ab-000000000007") { fail("No new id") }
        for (spellings in listOf(""""isReference":true,"IsReference":false""", """"isReference":false,"IsReference":true""",
            """"IsReference":false,"isReference":true""", """"IsReference":true,"isReference":false""")) {
            val photo = RawRecord.read(space, "photos", """{"id":"abcdef00-1234-4567-89ab-000000000010",
                "subjectId":"$id","subjectType":"Wish","updatedAt":"2026-01-01T09:00:00Z",$spellings}""")

            val moved = WishWrites.markGot(wish, listOf(photo), plant, null, context, CollectionRole.Editor).writes
                .filterIsInstance<RecordWrite.Edit>().single { it.key == photo.key }

            assertEquals(JsonPrimitive(true), photo.editToSave(moved.edits).data.webField("isReference"), spellings)
        }
    }

    @Test
    fun aRemovedPhotoIsSoftDeleted() {
        val photo = RawRecord.read(space, "photos", """{"id":"abcdef00-1234-4567-89ab-000000000010",
            "subjectId":"abcdef00-1234-4567-89ab-000000000001","subjectType":"Wish",
            "takenAt":"2026-01-01T00:00:00Z","createdAt":"2026-01-01T00:00:00Z",
            "updatedAt":"2026-01-01T00:00:00Z","deletedAt":null}""")
        val context = WriteContext(space, Instant.parse("2026-12-17T12:00:00Z"), TimeZone.UTC,
            "abcdef00-1234-4567-89ab-000000000007") { "abcdef00-1234-4567-89ab-000000000099" }
        val edit = WishWrites.removePhoto(photo, context, CollectionRole.Editor)
        val after = photo.edit(edit.edits).data
        assertTrue(after["deletedAt"] != JsonNull)
        assertTrue(after["updatedAt"] != JsonNull)
        assertEquals(after["deletedAt"], after["updatedAt"])
    }
}

class RespelledWishWritesTest : WishWritesTest() {
    override val respelled = true
}

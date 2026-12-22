package app.stikling.core.wishes

import app.stikling.core.goldenVectors
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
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

/** Runs tests/golden-vectors/wish-writes.json: each wish action must write what Stikling.Core writes. */
class WishWritesTest {
    private val space = RecordSpace(RecordOwner.Collection, "synthetic")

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
                stored?.get(kind)?.jsonArray?.map { RawRecord.read(space, kind, it.toString()) } ?: emptyList()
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
                assertEquals(expectedRecord, data, name)
                // The text a new record is stored as has the fields in the same order as the C# entity's.
                if (write is RecordWrite.New)
                    assertEquals(expectedRecord.keys.toList(), data.keys.toList(), "$name: field order")
            }
            assertEquals(ids.size, idIndex, "$name: every new id was used")
        }
    }
}

package app.stikling.core.tidy

import app.stikling.core.goldenVectors
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordStamp
import app.stikling.core.sync.wireJson
import app.stikling.core.today.RecordWrite
import kotlinx.serialization.json.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Instant

/** Runs tests/golden-vectors/recently-removed.json: the list and the put-back writes must match Core. */
class RecentlyRemovedTest {
    private val space = RecordSpace(RecordOwner.Collection, "synthetic")

    private fun cases(): List<JsonObject> =
        wireJson.parseToJsonElement(goldenVectors("recently-removed")).jsonObject.getValue("cases").jsonArray
            .map { it.jsonObject }

    private fun JsonObject.text(name: String) = getValue(name).jsonPrimitive.contentOrNull

    private fun JsonObject.records(name: String, kind: String): List<RawRecord> =
        (this[name] as? JsonArray)?.map { RawRecord.read(space, kind, it.toString()) }.orEmpty()

    private fun JsonObject.strings(name: String): List<String> =
        (this[name] as? JsonArray)?.map { it.jsonPrimitive.content }.orEmpty()

    @Test
    fun theListAndThePutBackWritesMatchCore() {
        val all = cases()
        assertTrue(all.size >= 25)
        for (case in all) {
            val name = case.text("name")!!
            val input = case.getValue("input").jsonObject
            val expected = case.getValue("expected").jsonObject
            val now = Instant.parse(input.text("now")!!)
            val plants = input.records("plants", "plants")
            val propagations = input.records("propagations", "propagations")
            val photos = input.records("photos", "photos")
            val entries = input.records("timeline", "timeline")
            val withImages = input.strings("photosWithImages").toSet()
            when (input.text("action")) {
                "list" -> {
                    val report = RecentlyRemoved.list(plants, propagations, photos, entries, withImages, now)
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
                            now, personId, role)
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
                                    put("record", stored.edit(write.edits).data)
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

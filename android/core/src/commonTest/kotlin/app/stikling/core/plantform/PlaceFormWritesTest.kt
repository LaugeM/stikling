package app.stikling.core.plantform

import app.stikling.core.goldenVectors
import app.stikling.core.model.Place
import app.stikling.core.model.RecordReader
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import app.stikling.core.today.Places
import app.stikling.core.today.WriteContext
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class PlaceFormWritesTest {
    @Test
    fun eachRoomAndSpotActionMatchesTheRecordsWrittenByCore() {
        val cases = wireJson.parseToJsonElement(goldenVectors("plant-form-places")).jsonObject.getValue("cases").jsonArray
        assertTrue(cases.size >= 19)
        for (c in cases.map { it.jsonObject }) {
            val label = c.getValue("name").jsonPrimitive.content
            val input = c.getValue("input").jsonObject
            val expected = c.getValue("expected").jsonObject
            fun JsonObject.text(name: String) = getValue(name).jsonPrimitive.contentOrNull
            val rows = input.getValue("stored").jsonArray.map { it.jsonObject }
            val space = RecordSpace(RecordOwner.Collection, "synthetic")
            val dir = Places(rows.mapNotNull { RecordReader(TimeZone.UTC).decode<Place>(it, keepMerges = true) })
            val ids = input.getValue("newIds").jsonArray.iterator()
            val ctx = WriteContext(space, Instant.parse(input.text("now")!!), TimeZone.UTC, null) { ids.next().jsonPrimitive.content }
            val role = CollectionRole.valueOf(input.text("role")!!)
            fun perform() = when (input.text("action")) {
                "add" -> PlaceFormWrites.addPlace(input.text("name"), input.text("parent"), dir, role, ctx)
                "resolve" -> PlaceFormWrites.placeId(input.text("name"), input.text("current"), dir, role, ctx)
                else -> error("Unknown action")
            }
            val refusal = expected.text("refused")
            if (refusal != null) {
                assertEquals(refusal, assertFailsWith<IllegalArgumentException>(label) { perform() }.message, label)
                continue
            }
            val result = perform()
            assertEquals(expected.text("result"), result.id, label)
            assertEquals(expected["existed"]?.jsonPrimitive?.booleanOrNull, result.existed, label)
            val actual = result.writes.map { it.record.data }
            val written = expected.getValue("writes").jsonArray.map { it.jsonObject }
            assertEquals(written, actual, label)
            assertEquals(written.map { it.keys.toList() }, actual.map { it.keys.toList() }, label)
            // Nothing is sent back for any existing place. Even nested fields unknown to Android remain untouched.
            assertTrue(result.writes.none { write -> rows.any { it.text("id") == write.record.key.id } }, label)
        }
    }
}

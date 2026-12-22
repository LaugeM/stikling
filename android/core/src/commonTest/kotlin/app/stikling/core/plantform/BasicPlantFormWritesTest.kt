package app.stikling.core.plantform

import app.stikling.core.goldenVectors
import app.stikling.core.storage.*
import app.stikling.core.storage.RecordOwner
import app.stikling.core.sync.*
import app.stikling.core.today.*
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class BasicPlantFormWritesTest {
    @Test
    fun newPlantsAndBasicEditsMatchTheSavedPlantAndEveryHistoryLine() {
        val cases = wireJson.parseToJsonElement(goldenVectors("plant-form-basic")).jsonObject.getValue("cases").jsonArray
        assertTrue(cases.size >= 21)
        val space = RecordSpace(RecordOwner.Collection, "synthetic")
        for (c in cases.map { it.jsonObject }) {
            val label = c.getValue("name").jsonPrimitive.content
            val input = c.getValue("input").jsonObject
            val expected = c.getValue("expected").jsonObject
            fun JsonObject.str(name: String) = getValue(name).jsonPrimitive.contentOrNull
            val ids = (if (input.str("action") == "create") listOf(input.str("id")!!, input.str("timelineId")!!) else listOf(input.str("timelineId")!!)).iterator()
            val ctx = WriteContext(space, Instant.parse(input.str("now")!!), TimeZone.UTC, input.str("createdBy")) { ids.next() }
            val role = CollectionRole.valueOf(input.str("role")!!)
            val before = (input["before"] as? JsonObject)?.let { RawRecord.read(space, RecordKinds.plants.name, it.toString()) }
            fun placeName(id: String) = when (id) {
                "abcdef00-1234-4567-89ab-000000000002" -> "West room"
                "abcdef00-1234-4567-89ab-000000000003" -> "East room"
                "abcdef00-1234-4567-89ab-000000000004" -> "I"
                "abcdef00-1234-4567-89ab-000000000005" -> "\u0131"
                "abcdef00-1234-4567-89ab-000000000006" -> "WEST ROOM"
                else -> null
            }
            fun perform() = if (before == null) {
                BasicPlantFormWrites.createFirst(input.str("name"), input.str("newPlace"),
                    buildJsonObject { put("future", input.getValue("future")) }, role, ctx)
            } else BasicPlantFormWrites.editBasic(before, input.str("name"), input.str("newPlace"), ::placeName, role, ctx)
            val refused = expected.str("refused")
            if (refused != null) {
                assertEquals(refused, assertFailsWith<IllegalArgumentException>(label) { perform() }.message, label)
                continue
            }
            val writes = perform()
            val records = writes.map { when (it) {
                is RecordWrite.New -> it.record
                is RecordWrite.Edit -> requireNotNull(before).also { row -> assertEquals(row.key, it.key, label) }.edit(it.edits)
            } }
            for (kind in listOf("plants", "timeline")) {
                val actual = records.filter { it.key.kind == kind }.map { it.data }
                val rows = expected.getValue(kind).jsonArray.map { it.jsonObject }
                assertEquals(rows, actual, label)
                assertEquals(rows.map { it.keys.toList() }, actual.map { it.keys.toList() }, label)
            }
        }
    }
}

package app.stikling.core.plantform

import app.stikling.core.goldenVectors
import app.stikling.core.model.Place
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import app.stikling.core.today.Places
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Instant

/** Runs tests/golden-vectors/potted-together.json against the real service's ordered writes. */
class PottedTogetherWritesTest {
    private val space = RecordSpace(RecordOwner.Collection, "synthetic")

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    private fun records(input: JsonObject): List<RawRecord> =
        input.getValue("stored").jsonObject["plants"]?.jsonArray?.map {
            RawRecord.read(space, "plants", it.toString())
        }.orEmpty()

    private fun lookups(input: JsonObject): PlantLookups {
        val row = input["lookups"]?.takeIf { it is JsonObject }?.jsonObject
        fun names(key: String): (String) -> String? = { id ->
            row?.get(key)?.takeIf { it is JsonObject }?.jsonObject?.get(id)?.jsonPrimitive?.contentOrNull
        }
        val places = row?.get("places")?.takeIf { it is JsonArray }?.jsonArray?.map {
            val place = it.jsonObject
            Place(place.text("id")!!, place.text("name")!!, place.text("roomId"))
        }.orEmpty()
        return PlantLookups(places = Places(places), potName = names("potNames"), mixName = names("mixNames"))
    }

    @Test
    fun everyCaseWritesWhatCoreWritesInTheSameOrder() {
        val cases = wireJson.parseToJsonElement(goldenVectors("potted-together")).jsonObject.getValue("cases").jsonArray
        assertTrue(cases.size >= 30)
        for (vector in cases) {
            val case = vector.jsonObject
            val name = case.text("name")!!
            val input = case.getValue("input").jsonObject
            val expected = case.getValue("expected").jsonObject
            val action = input.text("action")!!
            val stored = records(input)
            val byId = stored.associateBy { it.key.id }
            val ids = input.getValue("newIds").jsonArray.map { it.jsonPrimitive.content }
            var idIndex = 0
            val context = WriteContext(
                space, Instant.parse(input.text("now")!!), UtcOffset.parse(input.text("zone")!!).asTimeZone(),
                input.text("personId"),
            ) { ids[idIndex++] }
            val role = enumValueOf<CollectionRole>(input.text("role")!!)
            val date = LocalDate.parse(input.text("date")!!)
            val plantId = input.text("plantId")!!
            val hasLookups = input.containsKey("lookups")

            fun potTogether(): List<RecordWrite> {
                val source = byId.getValue(plantId)
                val target = byId.getValue(input.text("intoId")!!)
                return if (hasLookups)
                    PottedTogetherWrites.potTogether(source, target, stored, date, role, context, lookups(input))
                else PottedTogetherWrites.potTogether(source, target, stored, date, role, context)
            }

            fun takeOut(): List<RecordWrite> {
                val source = byId.getValue(plantId)
                val inner = input["innerPotId"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.contentOrNull
                return if (input.containsKey("innerPotId")) {
                    if (hasLookups) PottedTogetherWrites.takeOut(source, stored, date, role, context, inner, lookups(input))
                    else PottedTogetherWrites.takeOut(source, stored, date, role, context, inner)
                } else {
                    if (hasLookups) PottedTogetherWrites.takeOut(source, stored, date, role, context, lookups = lookups(input))
                    else PottedTogetherWrites.takeOut(source, stored, date, role, context)
                }
            }

            fun run(): List<RecordWrite> = when (action) {
                "potTogether" -> potTogether()
                "takeOut" -> takeOut()
                "delete" -> PottedTogetherWrites.delete(plantId, stored, role, context)
                else -> fail("$name: unknown action $action")
            }

            if (expected.getValue("refused").jsonPrimitive.boolean) {
                assertFailsWith<IllegalArgumentException>(name) { run() }
                assertEquals(0, idIndex, "$name: a refused action allocates no id")
                continue
            }

            val writes = run()
            val expectedWrites = expected.getValue("writes").jsonArray
            assertEquals(expectedWrites.size, writes.size, name)
            val state = stored.associateBy { it.key }.toMutableMap()
            writes.forEachIndexed { index, write ->
                val record = when (write) {
                    is RecordWrite.New -> write.record.also { state[it.key] = it }
                    is RecordWrite.Edit -> state.getValue(write.key).edit(write.edits).also { state[write.key] = it }
                }
                val row = expectedWrites[index].jsonObject
                val expectedRecord = row.getValue("record").jsonObject
                assertEquals(row.text("kind"), record.key.kind, "$name: write $index kind")
                assertEquals(expectedRecord, record.data, "$name: write $index record")
                if (write is RecordWrite.New)
                    assertEquals(expectedRecord.keys.toList(), record.data.keys.toList(), "$name: write $index field order")
            }
        }
    }
}

package app.stikling.core.today

import app.stikling.core.care.*
import app.stikling.core.goldenVectors
import app.stikling.core.model.*
import app.stikling.core.storage.*
import app.stikling.core.sync.wireJson
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant
import app.stikling.core.storedRecord
import app.stikling.core.readAs

/** Runs tests/golden-vectors/round-writes.json: each answer on the round must write what Stikling.Core writes. */
open class RoundWritesGoldenVectorsTest {
    /** Whether the stored records have their fields spelled another way. */
    protected open val respelled = false

    private val space = RecordSpace(RecordOwner.Collection, "collection")
    private val kinds = listOf("careLogs", "timeline", "putOffs")

    // The offsets the zones have on the day of the cases. The JavaScript target has no time zone database.
    private val zones = mapOf("Europe/Copenhagen" to UtcOffset(hours = 1).asTimeZone())

    private fun cases(): List<JsonObject> =
        wireJson.parseToJsonElement(goldenVectors("round-writes")).jsonObject.getValue("cases").jsonArray.map { it.jsonObject }

    private fun JsonObject.text(name: String) = getValue(name).jsonPrimitive.content

    private fun JsonObject.rows(kind: String): List<JsonObject> =
        (this[kind] as? JsonArray)?.map { it.jsonObject }.orEmpty()

    private fun JsonObject.records(kind: String) = rows(kind).map { storedRecord(space, kind, it.toString(), respelled) }

    private inline fun <reified T> JsonObject.models(kind: String, zone: TimeZone): List<T> =
        rows(kind).mapNotNull { RecordReader(zone).decode<T>(it) }

    @Test
    fun everyCaseWritesWhatCoreWrites() {
        val all = cases()
        assertTrue(all.size >= 20)
        for (case in all) {
            val name = case.text("name")
            val input = case.getValue("input").jsonObject
            val expected = case.getValue("expected").jsonObject
            val stored = input.getValue("stored").jsonObject
            val zone = zones.getValue(input.text("zone"))
            val now = Instant.parse(input.text("now"))
            val day = now.day(zone)
            val ids = input.getValue("newIds").jsonArray.map { it.jsonPrimitive.content }.iterator()
            val person = input["personId"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.content
            val context = WriteContext(space, now, zone, person) { ids.next() }

            val plants = stored.models<Plant>("plants", zone)
            val logs = stored.models<CareLog>("careLogs", zone)
            val data = TodayData(careLogs = logs, feeds = stored.models<Feed>("feeds", zone))
            val byId = { kind: String, id: String -> stored.records(kind).firstOrNull { it.key.id == id } }

            var result: JsonElement = JsonNull
            val writes: List<RecordWrite> = when (val action = input.text("action")) {
                "water" -> RoundWrites.water(
                    plants.first { it.id == input.text("plantId") }, enumValueOf<WateringForm>(input.text("form")),
                    day, data, stored.records("products"), context)
                "passWater" -> RoundWrites.waterWithFeed(
                    input.text("plantId"), enumValueOf(input.text("form")), day,
                    data.feeds.find { it.id == input["feedId"]?.jsonPrimitive?.content }, stored.records("products"), context)
                "reading" -> listOf(RoundWrites.reading(
                    input.text("plantId"), input.getValue("value").jsonPrimitive.int,
                    input["replacing"]?.takeIf { it !is JsonNull }?.let { byId("careLogs", it.jsonPrimitive.content) }, day, context))
                "lookedOver" -> {
                    val id = input.text("subjectId")
                    val subject: Subject = if (input.text("subjectType") == "Plant")
                        stored.models<Plant>("plants", zone).first { it.id == id }
                    else stored.models<Propagation>("propagations", zone).first { it.id == id }
                    listOf(RoundWrites.lookedOver(subject, context))
                }
                "delete" -> RoundWrites.delete(byId(input.text("kind"), input.text("id"))!!, context)
                "putOff" -> {
                    val key = input.text("key")
                    listOf(RoundWrites.putOff(key, LocalDate.parse(input.text("until")), byId("putOffs", PutOffs.id(key)), context))
                }
                "notYet" -> {
                    val plant = plants.first { it.id == input.text("plantId") }
                    val guess = WateringGuess.of(plant.care(), logs, emptyList(), enumValueOf<WateringForm>(input.text("form")),
                        false, Hemisphere.Northern, day, null, emptyList(), zone)
                    val reading = input["reading"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.int
                    val put = WateringAnswers.notYet(plant, guess, reading, day)
                    result = put?.let { (key, until) ->
                        buildJsonObject { put("key", key); put("until", until.toString()) }
                    } ?: JsonNull
                    put?.let { (key, until) -> listOf(RoundWrites.putOff(key, until, byId("putOffs", PutOffs.id(key)), context)) }.orEmpty()
                }
                else -> fail("$name: unknown action $action")
            }
            if (input.text("action") == "notYet") assertEquals(expected.getValue("result"), result, name)

            val index = kinds.flatMap { stored.records(it) }.associateBy { it.key }
            val written = writes.map { write ->
                when (write) {
                    is RecordWrite.New -> write.record to true
                    is RecordWrite.Edit -> checkNotNull(index[write.key]) { "$name: no stored record to edit" }.edit(write.edits) to false
                }
            }
            for (kind in kinds) {
                val actual = written.filter { it.first.key.kind == kind }
                val want = expected.getValue(kind).jsonArray
                assertEquals(want, JsonArray(actual.map { it.first.data }).readAs(respelled), "$name: $kind")
                // The text a new record is stored as has the fields in the same order as the C# entity's
                actual.forEachIndexed { i, (record, isNew) ->
                    if (isNew && !respelled) assertEquals(want[i].jsonObject.keys.toList(), record.data.keys.toList(), "$name: $kind field order")
                }
            }
            assertEquals(0, ids.asSequence().count(), "$name: every new id was used")
        }
    }

    @Test
    fun putOffIdsMatchCore() {
        var seen = 0
        for (case in cases().filter { it.getValue("input").jsonObject.text("action") == "putOff" }) {
            val input = case.getValue("input").jsonObject
            val id = case.getValue("expected").jsonObject.rows("putOffs").single().text("id")
            assertEquals(id, PutOffs.id(input.text("key")), case.text("name"))
            seen++
        }
        assertTrue(seen >= 4)
        // The ones the web app makes for a plant's watering
        for (case in cases().filter { it.getValue("input").jsonObject.text("action") == "notYet" }) {
            val put = case.getValue("expected").jsonObject.rows("putOffs").singleOrNull() ?: continue
            assertEquals(put.text("id"), PutOffs.id(put.text("key")), case.text("name"))
        }
    }
}

class RespelledRoundWritesGoldenVectorsTest : RoundWritesGoldenVectorsTest() {
    override val respelled = true
}

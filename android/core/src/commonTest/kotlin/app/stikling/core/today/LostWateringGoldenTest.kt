package app.stikling.core.today

import app.stikling.core.care.CareLog
import app.stikling.core.edits.AskFirst
import app.stikling.core.goldenVectors
import app.stikling.core.model.*
import app.stikling.core.storage.*
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class LostWateringGoldenTest {
    private val zone = TimeZone.UTC
    private val space = MainSpaces.collection
    private val ctx = WriteContext(space, Instant.parse("2026-11-01T12:00:00Z"), zone, null) { error("No history entry") }
    private val reader = RecordReader(zone)
    private val cases = Json.parseToJsonElement(goldenVectors("lost-watering")).jsonObject.getValue("cases").jsonArray
    private fun case(mode: LostMode) {
        val c = cases.single { it.jsonObject["name"]?.jsonPrimitive?.content == mode.name }.jsonObject
        val input = c.getValue("input").jsonObject
        val exp = c.getValue("expected").jsonObject
        val records = input.getValue("ids").jsonArray.mapIndexed { i, id ->
            RawRecord.read(space, "plants", buildJsonObject {
                put("id", id); put("nickname", "Paper"); put("futureTop", true)
                if (i == 0) {
                    put("WATERINGSINCE", input.getValue("since"))
                    put("NOTLOGGED", JsonArray(listOf(JsonObject(input.getValue("older").jsonObject + ("futureNested" to JsonPrimitive(17))))))
                }
            }.toString())
        }.toMutableList()
        val logs = input.getValue("logs").jsonArray.mapIndexed { i, row ->
            requireNotNull(reader.decode<CareLog>(JsonObject(row.jsonObject + ("id" to JsonPrimitive("10000000-0000-4000-8000-00000000000$i"))),
                keepDeleted = true))
        }
        fun save(): Int {
            val data = TodayData(plants = records.map { requireNotNull(reader.decode<Plant>(it.data)) }, careLogs = logs)
            val chosen = LostWatering.selection(data, null).associateBy { it.id }
            var count = 0
            records.indices.forEach { index ->
                val row = records[index]
                val base = chosen.getValue(row.key.id)
                val from = input["from"]?.jsonPrimitive?.contentOrNull?.let(LocalDate::parse)
                LostWatering.plan(base, base, row, mode, from, ctx)?.let { records[index] = row.editToSave(it.edits); count++ }
            }
            return count
        }
        assertEquals(exp.getValue("count").jsonPrimitive.int, save())
        assertEquals(exp.getValue("again").jsonPrimitive.int, save())
        for ((i, row) in records.withIndex()) {
            val wanted = exp.getValue("plants").jsonArray[i].jsonObject
            assertEquals(wanted["wateringSince"]?.takeUnless { it is JsonNull }, row.data.webField("wateringSince"))
            val stretches = row.data.webField("notLogged")?.jsonArray.orEmpty()
            assertEquals(wanted.getValue("notLogged").jsonArray, JsonArray(stretches.map { JsonObject(it.jsonObject - "futureNested") }))
            assertEquals(JsonPrimitive(true), row.data["futureTop"])
            if (i == 0) assertEquals(JsonPrimitive(17), stretches.first().jsonObject["futureNested"])
        }
        assertEquals(0, exp.getValue("historyCount").jsonPrimitive.int)
    }
    @Test fun aNullListOrMemberFromAnOlderBackupDoesNotHideThePlantOrLoseAnotherRange() {
        val id = "10000000-0000-4000-8000-000000000001"
        val chosen = LocalDate.parse("2026-10-12")
        val older = """{"From":"2026-09-01","TO":"2026-09-14","futureNested":27}"""
        for (raw in listOf("null", "[null,$older,null]")) {
            val row = RawRecord.read(space, "plants", """{"id":"$id","NOTLOGGED":$raw}""")
            val plant = requireNotNull(reader.decode<Plant>(row.data))
            assertEquals(if (raw == "null") 0 else 1, plant.notLogged.size)
            val base = WateringBase(id, null, null)
            val write = requireNotNull(LostWatering.plan(base, base, row, LostMode.FromDay, chosen, ctx))
            val saved = requireNotNull(row.editToSave(write.edits).data.webField("notLogged")).jsonArray
            assertFalse(JsonNull in saved)
            if (raw != "null") assertEquals(Json.parseToJsonElement(older), saved.first())
            assertEquals(chosen.toString(), saved.last().jsonObject["from"]?.jsonPrimitive?.content)
        }
    }

    @Test fun sinceLastWatering() = case(LostMode.SinceLastWatering)
    @Test fun fromDay() = case(LostMode.FromDay)
    @Test fun startOver() = case(LostMode.StartOver)

    @Test fun conflictingStartOverAsksBeforeWriting() {
        val id = "10000000-0000-4000-8000-000000000001"
        val day = LocalDate.parse("2026-10-09")
        val row = RawRecord.read(space, "plants", """{"id":"$id","nickname":"Paper","wateringSince":"$day"}""")
        val opened = WateringBase(id, null, null)
        assertFailsWith<AskFirst> { LostWatering.plan(opened, opened.copy(since = day), row, LostMode.StartOver, null, ctx) }
    }
}

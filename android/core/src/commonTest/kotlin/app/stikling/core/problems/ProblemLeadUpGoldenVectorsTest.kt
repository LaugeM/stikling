package app.stikling.core.problems

import app.stikling.core.goldenVectors
import app.stikling.core.today.TodayStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

class ProblemLeadUpGoldenVectorsTest {
    private val today = LocalDate(2026, 11, 1)
    private val cases = Json.parseToJsonElement(goldenVectors("problem-lead-up")).jsonObject.getValue("cases").jsonArray.map { it.jsonObject }
    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.contentOrNull

    private suspend fun problem(collection: JsonObject): ProblemRead {
        val store = TodayStore(collection)
        return ProblemReader(store, store.space, store.person, TimeZone.UTC).load(today, "en").problems.single()
    }

    private fun collection(name: String) =
        cases.single { it.text("name") == name }.getValue("input").jsonObject.getValue("collection").jsonObject

    @Test
    fun whatHappenedBeforeIsListedAsOnTheWeb() = runTest {
        assertTrue(cases.size > 10)
        for (case in cases) {
            val name = case.text("name")!!
            val found = problem(case.getValue("input").jsonObject.getValue("collection").jsonObject).leadUp!!
            val want = case.getValue("expected").jsonArray.map { it.jsonObject }
            assertEquals(want.map { "${it.text("day")} ${it.text("kind")}" }, found.map { "${it.day} ${it::class.simpleName}" }, name)
            for ((expected, item) in want.zip(found)) when (item) {
                is LeadUpItem.History -> assertEquals(expected.text("id"), item.id, name)
                is LeadUpItem.Fed -> {
                    assertEquals(expected.text("id"), item.id, name)
                    val line = expected.getValue("line").jsonObject
                    assertEquals(line.text("key"), item.line.text("key"), name)
                    assertEquals(line.getValue("args"), item.line.getValue("args"), name)
                }
                is LeadUpItem.PestNearby ->
                    assertEquals(expected.text("id") to expected.text("plantId"), item.caseId to item.plant.id, name)
                is LeadUpItem.Reading ->
                    assertEquals(expected.text("id") to expected.text("place"), item.id to item.placeName, name)
            }
        }
    }

    @Test
    fun theValuesOfAReadingComeAlong() = runTest {
        val reading = problem(collection("a spot without readings")).leadUp!!.first() as LeadUpItem.Reading
        assertEquals(listOf(null, "21.5", 40), listOf(reading.values.lux, reading.values.temperatureC, reading.values.humidity))
    }

    @Test
    fun aProblemThatIsOverHasNoList() = runTest {
        val collection = collection("the order on a day")
        val over = JsonObject(collection.getValue("problems").jsonArray.single().jsonObject + ("closedOn" to JsonPrimitive("2026-10-30")))
        assertNull(problem(JsonObject(collection + ("problems" to JsonArray(listOf(over))))).leadUp)
    }

    @Test
    fun aRecordThatCannotBeReadIsLeftOut() = runTest {
        val collection = collection("the order on a day")
        fun with(kind: String, record: JsonElement) = kind to JsonArray(collection.getValue(kind).jsonArray + record)
        val changed = JsonObject(
            collection + with("placeReadings", buildJsonObject {
                put("id", "abcdef00-1234-4567-89ab-000000000099")
                put("placeId", "abcdef00-1234-4567-89ab-000000000030")
                put("day", "2026-10-18")
                put("lux", "bright")
            }),
        )
        assertEquals(problem(collection).leadUp, problem(changed).leadUp)
    }
}

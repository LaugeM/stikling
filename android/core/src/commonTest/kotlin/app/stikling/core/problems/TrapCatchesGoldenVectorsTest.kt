package app.stikling.core.problems

import app.stikling.core.goldenVectors
import app.stikling.core.model.PestCase
import app.stikling.core.model.PestTreatment
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class TrapCatchesGoldenVectorsTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun countsSayWhatWasCaughtAsOnTheWeb() {
        val cases = json.parseToJsonElement(goldenVectors("trap-catches")).jsonObject.getValue("cases").jsonArray
        assertTrue(cases.size > 10)
        for (case in cases.map { it.jsonObject }) {
            val input = case.getValue("input").jsonObject
            val rows = input.getValue("treatments").jsonArray.map { it.jsonObject }
            val fresh = rows.filter { it.getValue("newTrap").jsonPrimitive.boolean }.map { it.getValue("id").jsonPrimitive.content }
            val catches = trapCatches(
                json.decodeFromJsonElement<PestCase>(input.getValue("case")),
                rows.map { json.decodeFromJsonElement<PestTreatment>(it) },
            ) { it.id in fresh }
            val expected = case.getValue("expected").jsonArray.map { it.jsonObject }
            assertEquals(
                expected.map {
                    TrapCatch(
                        LocalDate.parse(it.getValue("on").jsonPrimitive.content), it.getValue("caught").jsonPrimitive.int,
                        it.getValue("days").jsonPrimitive.int,
                    ) to it.getValue("perWeek").jsonPrimitive.intOrNull
                },
                catches.map { it to it.wholePerWeek }, case.getValue("name").jsonPrimitive.content,
            )
        }
    }
}

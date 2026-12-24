package app.stikling.core.stats

import app.stikling.core.goldenVectors
import app.stikling.core.sync.wireJson
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*

class PlantStatsReviewTest {
    private val zone = TimeZone.UTC
    private val day = LocalDate(2024, 1, 1)

    private fun cases(kind: String): List<JsonObject> =
        wireJson.parseToJsonElement(goldenVectors("plant-stats-review")).jsonObject.getValue("cases").jsonArray
            .map { it.jsonObject }.filter { it.input.getValue("kind").jsonPrimitive.content == kind }
            .also { assertTrue(it.isNotEmpty(), kind) }

    private val JsonObject.input get() = getValue("input").jsonObject
    private val JsonObject.expected get() = getValue("expected").jsonObject
    private val JsonObject.label get() = getValue("name").jsonPrimitive.content

    @Test fun percentagesMatchHowTheWebFormatsTheUnroundedRate() {
        val c = cases("percent").single()
        val fractions = c.input.getValue("fractions").jsonArray
        val expected = c.getValue("expected").jsonArray
        assertEquals(fractions.size, expected.size)
        for ((i, fraction) in fractions.withIndex()) {
            val won = fraction.jsonObject.getValue("won").jsonPrimitive.int
            val total = fraction.jsonObject.getValue("total").jsonPrimitive.int
            assertEquals(expected[i].jsonPrimitive.int, ResultsRow(1, won, total - won, 0, emptyList()).percent,
                "$won of $total")
        }
    }

    @Test fun bothPagesReadTheSameStoredIntegerSpellingsAsTheWeb() {
        for (c in cases("number")) {
            val batch = listOf(c.input.getValue("row").jsonObject)
            fun loadResults() = results(batch, emptyList(), emptyList(), emptyList(), zone).overall!!
            fun loadYear() = year(2024, day, "en", setOf("Died"), emptyList(), batch, emptyList(), emptyList(), zone)
            if (c.expected["rejected"]?.jsonPrimitive?.boolean == true) {
                assertFailsWith<IllegalArgumentException>(c.label) { loadResults() }
                assertFailsWith<IllegalArgumentException>(c.label) { loadYear() }
            } else {
                val r = loadResults()
                assertEquals(c.expected.getValue("batches").jsonPrimitive.int, r.batches, c.label)
                assertEquals(c.expected.getValue("succeeded").jsonPrimitive.int, r.succeeded, c.label)
                assertEquals(c.expected.getValue("yearSucceeded").jsonPrimitive.int, loadYear().succeeded, c.label)
            }
        }
    }

    @Test fun correctingLossesAtOneInstantKeepsTheSameReasonInEitherInputOrder() {
        for (c in cases("tiedLoss")) {
            val batch = listOf(c.input.getValue("row").jsonObject)
            val timeline = c.input.getValue("entries").jsonArray.map { it.jsonObject }
            val r = results(batch, emptyList(), emptyList(), timeline, zone)
            for (loss in listOf(requireNotNull(r.loss), r.lossByMedium.values.single())) {
                val reason = loss.reasons.single()
                assertEquals(c.expected.getValue("reason").jsonPrimitive.content, reason.first?.name, c.label)
                assertEquals(c.expected.getValue("units").jsonPrimitive.int, reason.second, c.label)
            }
        }
    }
}

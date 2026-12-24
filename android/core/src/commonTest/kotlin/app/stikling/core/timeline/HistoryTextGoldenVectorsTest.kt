package app.stikling.core.timeline

import app.stikling.core.goldenVectors
import kotlin.test.*
import kotlinx.serialization.json.*

class HistoryTextGoldenVectorsTest {
    private val cases = Json.parseToJsonElement(goldenVectors("history-text")).jsonObject.getValue("cases").jsonArray

    @Test
    fun readsSavedTextAsTheWebDoes() {
        assertTrue(cases.isNotEmpty())
        for (case in cases.map { it.jsonObject }) {
            val name = case.getValue("name").jsonPrimitive.content
            val text = case.getValue("input").jsonObject.getValue("text").jsonPrimitive.content
            val expected = case.getValue("expected").jsonObject.getValue("parsed").jsonArray
            val actual = HistoryText.parse(text)
            assertEquals(expected.map(::comparable), actual.map { comparable(it ?: JsonNull) }, name)
        }
    }

    // 2 and 2.0 are the same number, however each side writes it
    private fun comparable(value: JsonElement): Any? = when (value) {
        is JsonNull -> null
        is JsonObject -> value.mapValues { comparable(it.value) }
        is JsonArray -> value.map(::comparable)
        is JsonPrimitive -> if (value.isString) value.content else value.content.toDouble()
    }
}

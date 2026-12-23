package app.stikling.core.names

import app.stikling.core.goldenVectors
import app.stikling.core.sync.wireJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NameSearchTest {
    private val cases = wireJson.parseToJsonElement(goldenVectors("name-search")).jsonObject
        .getValue("cases").jsonArray.map { it.jsonObject }

    private fun JsonObject.text(name: String) = (get(name) as? JsonPrimitive)?.contentOrNull
    private val JsonObject.input get() = getValue("input").jsonObject
    private val JsonObject.title get() = getValue("name").jsonPrimitive.content

    @Test
    fun searchesGiveTheWebResultsInTheWebOrder() {
        val shared = cases.single { it.input.text("kind") == "shared" }.input
        val dictionary = PlantDictionary.read(shared.getValue("data").toString())
        val everyday = shared.getValue("everyday").jsonArray.map { EverydayNames.read(it.toString()) }
        val used = shared.getValue("used").jsonArray.map {
            val row = it.jsonObject
            NameInUse(row.text("genus"), row.text("species"), row.text("cultivar"))
        }
        val searches = cases.filter { it.input.text("kind") == "search" }
        assertTrue(searches.size >= 25)

        for (case in searches) {
            val input = case.input
            val suggester = NameSuggester(dictionary, used, everyday, input.text("shown")!!)
            val expected = case.getValue("expected").jsonArray.map {
                val row = it.jsonObject
                NameSuggestion(row.text("genus")!!, row.text("species"), row.text("cultivar"),
                    row.text("formerly"), row.text("everyday"))
            }
            assertEquals(expected, suggester.search(input.text("text"), input.getValue("max").jsonPrimitive.int), case.title)
        }
    }
}

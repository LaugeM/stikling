package app.stikling.core.crosses

import app.stikling.core.goldenVectors
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*

class BreedingParentHistoryTest {
    @Test fun crossDetailOffersThePairThatTheWebFindsInEachLanguage() {
        val vectors = wireJson.parseToJsonElement(goldenVectors("compare-screen")).jsonObject.getValue("cases").jsonArray
        val pairs = vectors.map { it.jsonObject }.filter { it.getValue("input").jsonObject["action"] == JsonPrimitive("pair") }
        assertEquals(setOf("da", "en"), pairs.map { it.getValue("input").jsonObject.getValue("language").jsonPrimitive.content }.toSet())
        for (c in pairs) {
            val input = c.getValue("input").jsonObject
            val rows = input.getValue("crosses").jsonArray.map { RawRecord.read(MainSpaces.collection, "crosses", it.toString()) }
            val pages = BreedingPages(MainSpaces.collection, rows, TimeZone.UTC, input.getValue("language").jsonPrimitive.content, CollectionRole.Viewer)
            val detail = pages.detail(pages.crosses.single { it.raw.key.id == input.getValue("id").jsonPrimitive.content })
            val expected = c.getValue("expected").jsonObject
            assertEquals(expected.getValue("count").jsonPrimitive.int, detail.pairCount, c.getValue("name").toString())
            assertEquals(expected.getValue("rows").jsonArray.map { it.jsonPrimitive.content },
                pages.pair(detail.view).map { it.raw.key.id }, c.getValue("name").toString())
        }
    }
}

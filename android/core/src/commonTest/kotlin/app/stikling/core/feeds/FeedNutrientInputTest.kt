package app.stikling.core.feeds

import app.stikling.core.goldenVectors
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class FeedNutrientInputTest {
    @Test
    fun incomingEnumsAndNonNullableOffsetsMatchTheWebReader() {
        val cases = wireJson.parseToJsonElement(goldenVectors("feed-review-inputs")).jsonObject.getValue("cases").jsonArray
        assertEquals(22,cases.size)
        val mismatches = mutableListOf<String>()
        for (c in cases.map { it.jsonObject }) {
            val input = c.getValue("input").jsonObject
            val form = input.getValue("form").jsonObject
            val expected = c.getValue("expected").jsonObject
            val kind = input.getValue("kind").jsonPrimitive.content
            val ctx = WriteContext(RecordSpace(RecordOwner.Collection,"review"),Instant.parse(input.getValue("now").jsonPrimitive.content),TimeZone.UTC,null) { input.getValue("id").jsonPrimitive.content }
            val actual = try {
                (FeedWrites(ctx,CollectionRole.Editor).save(FeedCatalogue.entries.single { it.kind == kind },form) as RecordWrite.New).record.data
            } catch (_: IllegalArgumentException) { null }
            if (actual != expected["record"]) mismatches += c.getValue("name").jsonPrimitive.content
        }
        assertTrue(mismatches.isEmpty(), "Different from the C# reader: $mismatches")
    }

    @Test
    fun nutrientTextControlsProduceTheSameProductsAsTheWebPage() {
        val cases = wireJson.parseToJsonElement(goldenVectors("feed-product-nutrient-writes")).jsonObject.getValue("cases").jsonArray
        assertEquals(12,cases.size)
        for (c in cases.map { it.jsonObject }) {
            val name = c.getValue("name").jsonPrimitive.content
            val input = c.getValue("input").jsonObject
            val expected = c.getValue("expected").jsonObject
            val ctx = WriteContext(RecordSpace(RecordOwner.Collection,"nutrient-test"),Instant.parse(input.getValue("now").jsonPrimitive.content),TimeZone.UTC,null) { input.getValue("id").jsonPrimitive.content }
            val fields = input.getValue("fields").jsonArray.map { it.jsonObject.getValue("nutrient").jsonPrimitive.content to it.jsonObject.getValue("text").jsonPrimitive.content }
            val result = try { FeedWrites(ctx,CollectionRole.Editor).saveProduct(input.getValue("form").jsonObject,fields) as RecordWrite.New }
            catch (e: IllegalArgumentException) {
                assertTrue(expected.getValue("refused").jsonPrimitive.boolean,"$name: ${e.message}")
                continue
            }
            assertFalse(expected.getValue("refused").jsonPrimitive.boolean,name)
            assertEquals(expected["record"],result.record.data,name)
        }
    }

    @Test
    fun typingTheLabelAgainKeepsWhatANewerVersionStoredOnANutrient() {
        val space = RecordSpace(RecordOwner.Collection,"nutrient-test")
        val id = "abcdef00-1234-4567-89ab-000000000001"
        val ctx = WriteContext(space,Instant.parse("2026-11-01T12:00:00Z"),TimeZone.UTC,null) { id }
        val prior = RawRecord.read(space,"products","""{"id":"$id","name":"Label","updatedAt":"2026-10-01T12:00:00+00:00","deletedAt":null,
            "nutrients":[{"nutrient":"calcium","percent":2,"future":"kept"},{"nutrient":"Iron","percent":1,"future":"gone"}]}""")

        val write = FeedWrites(ctx,CollectionRole.Editor)
            .saveProduct(JsonObject(emptyMap()),listOf("Magnesium" to "4","Calcium" to "3"),prior) as RecordWrite.Edit

        assertEquals(wireJson.parseToJsonElement(
            """[{"nutrient":"Magnesium","percent":4},{"nutrient":"Calcium","percent":3,"future":"kept"}]"""),
            prior.edit(write.edits).data["nutrients"])
    }
}

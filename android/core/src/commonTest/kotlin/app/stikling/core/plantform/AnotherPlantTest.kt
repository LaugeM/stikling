package app.stikling.core.plantform

import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.WriteContext
import kotlin.test.*
import kotlin.time.Instant
import kotlin.uuid.Uuid
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

class AnotherPlantTest {
    private val source = "00000000-0000-4000-8000-000000000001"
    private val next = "00000000-0000-4000-8000-000000000002"
    private val field = "00000000-0000-4000-8000-000000000007"
    private val space = RecordSpace(RecordOwner.Collection, "synthetic")
    private val now = Instant.parse("2026-03-20T14:00:00Z")
    private val ctx = WriteContext(space, now, TimeZone.UTC, null) { Uuid.random().toString() }
    private val original = RawRecord.read(space, "plants", buildJsonObject {
        put("id", source); put("genus", "Hoya"); put("species", "carnosa"); put("nickname", "Do not copy")
        put("acquiredOn", "2024-06"); put("notes", "Private"); put("collectionNumber", "17"); put("pricePaid", 7.5)
        put("tags", JsonArray(listOf(JsonPrimitive("Test")))); put("ownFields", buildJsonObject { put(field, "Sill") })
        put("favourite", true); put("futureValue", "Only the source knows this")
    }.toString())
    private fun records(vararg rows: RawRecord) = PlantFormRecords(space, TimeZone.UTC,
        listOf("plants", "propagations", "places", "pots", "soilMixes", "soilBatches", "batchMixings", "feeds",
            "sellers", "ownFields", "growLights").associateWith { kind -> rows.filter { it.key.kind == kind } }, null)
    private fun save(draft: PlantFormDraft, records: PlantFormRecords, role: CollectionRole = CollectionRole.Editor) =
        PlantFormSave.plan(draft, records, emptyList(), role, ctx, false) { "" }

    @Test fun draftBeginsLikeTheSourceOnlyWhereTheWebCopiesIt() {
        val draft = records(original).new(next, null, now, copyOf = source)
        assertTrue(draft.isNew); assertFalse(draft.changed); assertEquals(next, draft.id)
        assertEquals("2026-03-20", draft.choice("acquiredOn")); assertEquals("2024-06", draft.copyDate)
        assertEquals("Hoya", draft.text("genus")); assertEquals("carnosa", draft.text("species"))
        assertEquals("7.5", draft.values["pricePaid"].toString()); assertEquals(listOf("Test"), draft.names("tags"))
        assertTrue(draft.text("nickname").isEmpty()); assertTrue(draft.text("notes").isEmpty()); assertFalse(draft.flag("favourite"))
        assertEquals(null, draft.choice("parentPlantId")); assertFalse("futureValue" in draft.values)
        assertEquals(draft, Json.decodeFromString<PlantFormDraft>(Json.encodeToString(draft)))
    }

    @Test fun saveKeepsCopiedCustomValuesAndNeverMutatesTheTemplate() {
        val records = records(original)
        val returned = assertIs<PlantFormOutcome.Save>(save(records.new(next, null, now, copyOf = source), records)).records
        val plant = returned.single { it.key.kind == "plants" }
        assertEquals(next, plant.key.id); assertEquals("Sill", plant.data.getValue("ownFields").jsonObject.getValue(field).jsonPrimitive.content)
        assertEquals(null, plant.data["nickname"]?.jsonPrimitive?.contentOrNull)
        assertFalse("futureValue" in plant.data); assertFalse(returned.any { it.key == original.key })
    }

    @Test fun copyingWithKnownOrFutureWaterAndOtherTolerantChoicesSavesWithoutChangingTheSource() {
        for ((water, expected) in listOf(
            JsonPrimitive("Rain") to "Rain",
            JsonPrimitive("UkendtFremtid") to null,
            JsonPrimitive("2") to "Rain",
            JsonPrimitive(2) to null,
            JsonPrimitive("rain") to null,
        )) {
            val template = RawRecord.read(space, "plants", JsonObject(original.data + mapOf(
                "waterType" to water, "nameQualifier" to JsonPrimitive("FutureName"),
                "raisedAs" to JsonPrimitive("FutureMethod"),
            )).toString())
            val before = template.data
            val records = records(template)
            val draft = records.new(next, null, now, copyOf = source)
            assertEquals(expected, draft.choice("waterType"))
            val result = assertIs<PlantFormOutcome.Save>(save(draft, records)).records
            val plant = result.single { it.key.kind == "plants" }
            assertEquals(next, plant.key.id)
            assertEquals(expected, plant.data["waterType"]?.jsonPrimitive?.contentOrNull)
            assertEquals(null, plant.data["nameQualifier"]?.jsonPrimitive?.contentOrNull)
            assertEquals(null, plant.data["raisedAs"]?.jsonPrimitive?.contentOrNull)
            assertFalse(result.any { it.key == template.key })
            assertEquals(before, records.storedPlant(source)?.data)
            assertEquals(water, records.storedPlant(source)?.data?.get("waterType"))
        }
        val template = RawRecord.read(space, "plants", JsonObject(original.data + mapOf(
            "waterType" to JsonPrimitive("Rain"), "nameQualifier" to JsonPrimitive("Cf"),
            "raisedAs" to JsonPrimitive("Cutting"),
        )).toString())
        val records = records(template)
        val plant = assertIs<PlantFormOutcome.Save>(save(records.new(next, null, now, copyOf = source), records))
            .records.single { it.key.kind == "plants" }
        assertEquals("Cf", plant.data["nameQualifier"]?.jsonPrimitive?.contentOrNull)
        assertEquals("Cutting", plant.data["raisedAs"]?.jsonPrimitive?.contentOrNull)
        assertEquals(template.data, records.storedPlant(source)?.data)
    }

    @Test fun missingTemplateDoesNotBecomeAParentAndReadOnlyRolesCannotSave() {
        val records = records()
        val fresh = records.new(next, null, now, copyOf = source)
        assertNull(fresh.copyOf); assertNull(fresh.choice("parentPlantId"))
        for (role in listOf(CollectionRole.Viewer, CollectionRole.Helper))
            assertFailsWith<IllegalArgumentException> { save(fresh, records, role) }
    }
}

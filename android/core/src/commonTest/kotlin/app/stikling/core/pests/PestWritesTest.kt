package app.stikling.core.pests

import app.stikling.core.goldenVectors
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import app.stikling.core.today.*
import kotlinx.datetime.LocalDate
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class PestWritesTest {
    private val space = RecordSpace(RecordOwner.Collection, "synthetic")
    private val cases get() = wireJson.parseToJsonElement(goldenVectors("pest-service-writes")).jsonObject.getValue("cases").jsonArray
    private fun JsonObject.s(k: String) = getValue(k).jsonPrimitive.content
    private fun JsonObject.list(k: String) = getValue(k).jsonArray.map { it.jsonPrimitive.content }
    private fun raw(kind: String, data: JsonElement) = RawRecord.read(space, kind, data.toString())
    private fun context(input: JsonObject): WriteContext {
        val ids = input.list("newIds").iterator()
        return WriteContext(space, Instant.parse(input.s("now")), UtcOffset(hours = 1).asTimeZone(), input.s("person")) { ids.next() }
    }

    private fun service(ctx: WriteContext, role: CollectionRole = CollectionRole.Editor) = PestWrites(ctx, role) {
        when (it) { "SpiderMites" -> "Spider mites"; "FungusGnats" -> "Fungus gnats"; else -> it }
    }

    @Test
    fun theFoundAndPhotoServicesWriteTheSameRecordsAsCore() {
        for (vector in cases.map { it.jsonObject }) {
            val name = vector.s("name")
            val i = vector.getValue("input").jsonObject
            val expected = vector.getValue("expected").jsonObject
            val c = context(i); val service = service(c)
            val item = raw("pestCases", i.getValue("item")); val treatment = raw("pestTreatments", i.getValue("treatment"))
            val lines = i.getValue("timeline").jsonArray.map { raw("timeline", it) }
            val plant = i.s("plant"); val photos = i.list("photos"); val day = LocalDate.parse(i.s("day"))
            val isNew = i.getValue("isNew").jsonPrimitive.boolean
            val stored = if (isNew) null else item
            fun apply(): List<RecordWrite> = when (i.s("action")) {
                "mark" -> service.mark(item, plant, day)
                "unmark" -> service.unmark(item, plant, lines)
                "resume" -> service.resume(item)
                "save" -> service.save(item, stored, i.list("before"), i.getValue("plants").jsonArray.map { raw("plants", it) }, lines)
                "treatmentPhotos" -> service.addLine(item, treatment, plant, photos)
                "foundPhotos" -> service.addToFoundLine(item, plant, photos, lines)
                else -> error(name)
            }
            if (expected["rejected"]?.jsonPrimitive?.boolean == true) {
                assertFailsWith<IllegalArgumentException>(name) { apply() }
                continue
            }
            val changes = apply()
            val records = (listOfNotNull(stored, treatment) + lines).associateBy { it.key }.toMutableMap()
            val actual = changes.map { w ->
                val row = when (w) {
                    is RecordWrite.New -> w.record.also { assertNull(records[it.key], name) }
                    is RecordWrite.Edit -> records.getValue(w.key).edit(w.edits)
                }
                records[row.key] = row
                row
            }
            for ((store, kind) in listOf("lines" to "timeline", "cases" to "pestCases")) {
                val expectedRows = expected.getValue(store).jsonArray.map { it.jsonObject }
                val rows = actual.filter { it.key.kind == kind }.map { it.data }
                assertEquals(expectedRows, rows, name)
                for ((j, exp) in expectedRows.withIndex()) if (changes.any { it is RecordWrite.New && it.record.key.id == exp.s("id") })
                    assertEquals(exp.keys.toList(), rows[j].keys.toList(), name)
            }
            if (i.s("action") == "mark" && actual.isNotEmpty()) assertEquals("timeline", actual.first().key.kind, name)
            if (i.s("action") == "save") assertEquals("pestCases", actual.first().key.kind, name)
            if (i.s("action") == "unmark") assertEquals("pestCases", actual.last().key.kind, name)
        }
    }

    private fun input(action: String) = cases.first { it.jsonObject.getValue("input").jsonObject.s("action") == action }
        .jsonObject.getValue("input").jsonObject
    private fun JsonObject.alter(block: MutableMap<String,JsonElement>.() -> Unit) = JsonObject(toMutableMap().apply(block))

    @Test
    fun webSpellingAndGuidValuesAreRespectedAndTheEditPreservesUnknownFields() {
        val i = input("mark"); val plant = i.s("plant")
        val item = raw("pestCases", i.getValue("item").jsonObject.alter {
            put("PEST", JsonPrimitive("spidermites"))
            put("FOUNDONPLANTIDS", JsonArray(emptyList())); put("SCOPE", JsonPrimitive(2))
            put("STATUS", JsonPrimitive("monitoring")); put("INTERVALDAYS", JsonPrimitive("4"))
        })
        val change = service(context(i)).mark(item, plant.uppercase(), LocalDate.parse(i.s("day"))).last() as RecordWrite.Edit
        val after = item.edit(change.edits).data
        assertEquals(JsonPrimitive("Active"), after["STATUS"]); assertEquals(after["STATUS"], after["status"])
        assertEquals(after["FOUNDONPLANTIDS"], after["foundOnPlantIds"]); assertEquals(listOf(plant), after.list("FOUNDONPLANTIDS"))
        assertEquals(item.data["futureField"], after["futureField"]); assertEquals(JsonPrimitive("4"), after["INTERVALDAYS"])
        val already = raw("pestCases", after.alter { put("FOUNDONPLANTIDS", JsonArray(listOf(JsonPrimitive(plant.uppercase())))) })
        assertTrue(service(context(i)).mark(already, plant, LocalDate.parse(i.s("day"))).isEmpty())
    }

    @Test
    fun anUnreadableCandidateCannotSilentlyChangeTheSelectedLine() {
        val i = cases.first { it.jsonObject.s("name").startsWith("New photos go") }.jsonObject.getValue("input").jsonObject
        val item = raw("pestCases", i.getValue("item"))
        val bad = raw("timeline", i.getValue("timeline").jsonArray.first().jsonObject.alter {
            put("OccurredAT", JsonPrimitive("not a timestamp"))
        })
        assertFailsWith<IllegalArgumentException> { service(context(i)).addToFoundLine(item, i.s("plant"), i.list("photos"), listOf(bad)) }
        val corrupt = raw("pestCases", item.data.alter { put("FOUNDONPLANTIDS", JsonPrimitive("unreadable")) })
        assertFailsWith<IllegalArgumentException> { service(context(i)).unmark(corrupt, i.s("plant"), emptyList()) }
    }

    @Test
    fun aHelperOrViewerCannotWritePestHistoryAndOtherCollectionsAreRejected() {
        val i = input("foundPhotos"); val c = context(i); val item = raw("pestCases", i.getValue("item"))
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) assertFailsWith<IllegalArgumentException> {
            service(c, role).addToFoundLine(item, i.s("plant"), i.list("photos"), emptyList())
        }
        val foreign = RawRecord.read(RecordSpace(RecordOwner.Collection, "other"), "pestCases", item.json)
        assertFailsWith<IllegalArgumentException> { service(c).unmark(foreign, i.s("plant"), emptyList()) }
    }

    @Test
    fun savingAFullDraftUpdatesItsFormFieldsButKeepsUnknownStoredExtensions() {
        val i = input("save"); val c = context(i); val original = raw("pestCases", i.getValue("item"))
        val submitted = raw("pestCases", original.data.alter { remove("futureField"); put("notes", JsonPrimitive("revised")) })
        val changes = service(c).save(submitted, original, emptyList(), i.getValue("plants").jsonArray.map { raw("plants", it) }, emptyList())
        val saved = original.edit((changes.first() as RecordWrite.Edit).edits).data
        assertEquals("revised", saved.s("notes")); assertEquals(original.data["futureField"], saved["futureField"])
    }

    @Test
    fun savingAnUnchangedEffectiveFieldKeepsItsWireRepresentation() {
        val i = input("save"); val ctx = context(i)
        val before = raw("pestCases", i.getValue("item").jsonObject.alter {
            put("intervalDays", JsonPrimitive(0)); put("INTERVALDAYS", JsonPrimitive("4"))
            put("placeId", JsonPrimitive(i.s("plant").uppercase()))
        })
        val draft = raw("pestCases", before.data.alter {
            remove("intervalDays"); put("INTERVALDAYS", JsonPrimitive(4))
            put("placeId", JsonPrimitive(i.s("plant")))
        })
        val saved = before.edit((service(ctx).save(draft, before, i.list("before"),
            i.getValue("plants").jsonArray.map { raw("plants", it) }, emptyList()).first() as RecordWrite.Edit).edits)
        assertEquals(JsonPrimitive("4"), saved.data["INTERVALDAYS"])
        assertEquals(JsonPrimitive(i.s("plant").uppercase()), saved.data["placeId"])
    }

    @Test
    fun matchingAFoundLineUsesTheCaseSensitiveTolerantEventConverter() {
        val i = cases.first { it.jsonObject.s("name").startsWith("New photos go") }.jsonObject.getValue("input").jsonObject
        val src = i.getValue("timeline").jsonArray.first().jsonObject
        val item = raw("pestCases", i.getValue("item"))
        for ((token, shouldMatch) in listOf(JsonPrimitive("Pest") to true, JsonPrimitive("9") to true,
                JsonPrimitive("pest") to false, JsonPrimitive(9) to false, JsonPrimitive("Future") to false)) {
            val row = raw("timeline", src.alter { put("EVENT", token) })
            val change = service(context(i)).addToFoundLine(item, i.s("plant"), i.list("photos"), listOf(row)).single()
            assertEquals(shouldMatch, change is RecordWrite.Edit)
        }
    }

    @Test
    fun aNewSparseCaseHasTheWebPropertyOrderAndKeepsItsExtensionAtTheEnd() {
        val i = input("save"); val draft = raw("pestCases", buildJsonObject {
            put("id", i.getValue("item").jsonObject.getValue("id")); put("future", 7)
        })
        val made = service(context(i)).save(draft, null, emptyList(), emptyList(), emptyList()).single() as RecordWrite.New
        assertEquals(caseKeys + baseKeys + "future", made.record.data.keys.toList())
        assertEquals(JsonPrimitive(7), made.record.data["future"])
    }

    @Test
    fun anUnrelatedFormEditLeavesStoredPlanStepSpellingAndMetadataUntouched() {
        val i = cases.single { it.jsonObject.s("name").startsWith("Step fields bind") }.jsonObject.getValue("input").jsonObject
        val stored = raw("pestCases", i.getValue("item"))
        val draft = raw("pestCases", stored.data.alter { put("notes", JsonPrimitive("updated")) })
        val write = service(context(i)).save(draft, stored, emptyList(), emptyList(), emptyList()).single() as RecordWrite.Edit
        assertEquals(stored.data["planSteps"], stored.edit(write.edits).data["planSteps"])
    }
}

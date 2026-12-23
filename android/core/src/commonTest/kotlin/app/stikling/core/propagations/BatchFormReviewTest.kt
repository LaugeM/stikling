package app.stikling.core.propagations

import app.stikling.core.goldenVectors
import app.stikling.core.model.Place
import app.stikling.core.plantform.PlantLookups
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.*
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class BatchFormReviewTest {
    private val space = RecordSpace(RecordOwner.Collection,"synthetic")
    private val today = LocalDate(2026,1,6)
    private fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12,'0')
    private fun row(kind: String, n: Int, fields: JsonObject) =
        RawRecord.read(space,kind,JsonObject(fields + ("id" to JsonPrimitive(id(n)))).toString())
    private fun loader(rows: List<RawRecord>) = BatchFormLoader({ k -> rows.filter { it.key.kind == k } },TimeZone.UTC)
    private fun cases(action: String) = Json.parseToJsonElement(goldenVectors("batch-form-review")).jsonObject
        .getValue("cases").jsonArray.map { it.jsonObject }.filter { it.getValue("input").jsonObject.batchText("action") == action }

    @Test
    fun readyByAndPreviousSetupsInterpretStoredEnumsBeforeComparingOrCopyingThem() {
        val cases = cases("ready")
        assertEquals(3,cases.size)
        for (c in cases) {
            val raw = c.getValue("input").jsonObject.getValue("raw").jsonObject
            val wanted = c.getValue("expected").jsonObject
            val rows = (1..3).map { row("propagations",it,JsonObject(raw + ("genus" to JsonPrimitive("Ficta")))) }
            val seed = assertNotNull(BatchFormChecks.readyBy("Seed","Soil","2026-02-01",today,rows))
            val cutting = assertNotNull(BatchFormChecks.readyBy("Cutting","Water","2026-02-01",today,rows))
            assertEquals(wanted.batchCount("seeds"),seed.compared)
            assertEquals(wanted.batchCount("cuttings"),cutting.compared)
            assertEquals(wanted.batchText("startBy"),seed.startBy.toString())
            assertNull(cutting.startBy)
            val draft = buildJsonObject { put("type","Seed"); put("medium","Soil"); put("genus","Ficta")
                put("rootingAids",JsonArray(listOf(JsonPrimitive("HumidityDome")))); put("soilMixId",id(8)) }
            assertEquals(wanted["same"]?.jsonPrimitive?.boolean,BatchFormChoices.lastTime(draft,rows,TimeZone.UTC) == null)
            val applied = BatchFormChoices.useLastTime(draft,raw)
            assertEquals("Seed",applied.batchText("type"))
            assertEquals("Soil",applied.batchText("medium"))
            assertEquals(listOf("HumidityDome"),applied.batchList("rootingAids"))
            assertEquals(draft["soilMixId"],applied["soilMixId"])
            val visible = BatchFormRules.visibility(raw,null,null)
            assertTrue(visible.seeds && visible.mix && !visible.waterChange)
        }
    }

    @Test
    fun seedQuantityUsesTheNullableWebConverterForStringsAndJsonNumbers() = runTest {
        val cases = cases("unit")
        assertEquals(10,cases.size)
        for (c in cases) {
            val raw = c.getValue("input").jsonObject.getValue("raw").jsonObject
            val data = assertNotNull(loader(listOf(row("seedLots",1,raw))).load(BatchFormRequest(lotId=id(1)),
                CollectionRole.Editor,today,"en"))
            assertEquals(c.getValue("expected").jsonPrimitive.int,data.fields.batchCount("initialCount"),c.batchText("name"))
        }
    }

    @Test
    fun oldFreeTextFindsTheSameSellerAndContainerWhenSpacingChanges() = runTest {
        val cases = cases("name")
        assertEquals(3,cases.size)
        for (c in cases) {
            val typed = c.getValue("input").jsonObject.batchText("typed")!!
            val batch = row("propagations",1,buildJsonObject {
                put("nickname","Cutting"); put("startedOn","2026-01-01"); put("source",typed); put("container",typed)
            })
            val pot = row("pots",2,buildJsonObject { put("name","Glass Jar"); put("forPropagation",true) })
            val seller = row("sellers",3,buildJsonObject { put("name","Glass Jar") })
            val data = assertNotNull(loader(listOf(batch,pot,seller)).load(BatchFormRequest(id=id(1)),CollectionRole.Editor,today,"en"))
            assertEquals(c.getValue("expected").jsonObject.getValue("pot").jsonPrimitive.boolean,data.knownContainer)
            assertEquals(c.getValue("expected").jsonObject.getValue("seller").jsonPrimitive.boolean,data.knownSeller)
            assertEquals("Glass Jar",data.sellerText)
            assertEquals("Glass Jar",data.containerText)
            var next = 9
            val ctx = WriteContext(space,Instant.parse("2026-01-06T10:00:00Z"),TimeZone.UTC,null) { id(next++) }
            val result = BatchFormSave.prepare(data,BatchFormSubmission(data.fields,data.sellerText,data.containerText,null,false,null,false),
                id(1),ctx,CollectionRole.Editor,BatchFormReferences(listOf(seller),listOf(pot),Places(),PlantLookups(),emptyList(),emptyList()))
            val edit = result.writes.filterIsInstance<RecordWrite.Edit>().single { it.key == batch.key }
            val saved = batch.edit(edit.edits)
            assertEquals(id(2),saved.data.batchId("containerPotId"))
            assertEquals(id(3),saved.data.batchId("sellerId"))
            assertTrue(result.writes.filterIsInstance<RecordWrite.New>().none { it.record.key.kind in listOf("pots","sellers") })
        }
    }

    @Test
    fun choosingAParentSuggestsItsResolvedLocationOnlyWhenTheEnteredLocationIsBlank() {
        val places = Places(listOf(Place(id(1),"Kitchen"),Place(id(3),"Window",roomId=id(1)),
            Place(id(2),"Old name",mergedIntoId=id(3),deletedAt=Instant.parse("2026-01-01T10:00:00Z"))))
        val parent = row("plants",4,buildJsonObject { put("nickname","Parent"); put("placeId",id(2)) })
        fun changed(location: String?, selected: RawRecord? = parent) =
            BatchFormChoices.parentChanged(JsonObject(emptyMap()),selected,true,null,emptyList(),location,places)
        assertEquals("Kitchen / Window",changed(null).location)
        assertEquals("Kitchen / Window",changed("\u00a0").location)
        assertEquals("My desk",changed("My desk").location)
        assertEquals(id(4),changed(null).fields.batchId("parentPlantId"))
        assertNull(changed(null,null).location)
        assertEquals("My desk",changed("My desk",null).location)
    }
}

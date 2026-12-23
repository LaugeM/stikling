package app.stikling.core.propagations

import app.stikling.core.goldenVectors
import app.stikling.core.plantform.PlantLookups
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.string
import app.stikling.core.today.*
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class BatchFormLoaderTest {
    private val space = RecordSpace(RecordOwner.Collection,"synthetic")
    private val day = LocalDate(2026,1,6)
    private fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12,'0')
    private fun row(kind: String,n: Int,block: JsonObjectBuilder.() -> Unit = {}): RawRecord =
        RawRecord.read(space,kind,buildJsonObject { put("id",id(n)); block() }.toString())
    private fun loader(vararg rows: RawRecord) = BatchFormLoader({ k -> rows.filter { it.key.kind == k } },TimeZone.UTC)

    @Test
    fun aSeedLotWinsOverTheParentAndWishWhileAnExplicitOpenWishStaysAvailable() = runTest {
        val parent = row("plants",1) { put("genus","Podus"); put("species","prima"); put("collectionNumber","#42"); put("nickname","Do not copy") }
        val other = row("plants",2) { put("genus","Other"); put("livesElsewhere",true) }
        val lot = row("seedLots",3) { put("crossId",id(4)); put("amount","2.500000000000000000000000001") }
        val cross = row("crosses",4) { put("podParentPlantId",id(1)) }
        val wish = row("wishes",5) { put("name","Unrelated") }
        val batch = row("propagations",6) { put("collectionNumber","42a") }
        val data = assertNotNull(loader(other,parent,lot,cross,wish,batch).load(BatchFormRequest(parentId=id(2),lotId=id(3),wishId=id(5)),CollectionRole.Editor,day,"en"))
        assertEquals(id(1),data.fields.batchId("parentPlantId"))
        assertEquals("Podus",data.fields.batchText("genus"))
        assertEquals(3,data.fields.batchCount("initialCount"))
        assertEquals("42b",data.fields.batchText("collectionNumber"))
        assertEquals("Soil",data.fields.batchText("medium"))
        assertEquals(listOf(id(1),id(2)),data.parents.map { it.id })
        assertEquals(id(5),data.wish?.key?.id)
        assertTrue(data.sections.numberOnTop)
    }

    @Test
    fun aMissingEditNeverOpensAsANewBatchAndHelperCannotLoadChoices() = runTest {
        val reads = mutableListOf<String>()
        val loader = BatchFormLoader({ kind -> reads.add(kind); emptyList() },TimeZone.UTC)
        assertFailsWith<IllegalArgumentException> { loader.load(BatchFormRequest(),CollectionRole.Helper,day,"da") }
        assertTrue(reads.isEmpty())
        assertNull(loader.load(BatchFormRequest(id=id(1)),CollectionRole.Editor,day,"da"))
    }

    @Test
    fun aWishUsesTheExistingSellerBatchAndWishWritersWithoutChangingTheInput() = runTest {
        val wish = row("wishes",5) { put("name","Synthetic cutting"); put("foundAt","Market") }
        val data = assertNotNull(loader(wish).load(BatchFormRequest(wishId=id(5)),CollectionRole.Editor,day,"en"))
        var next = 9
        val ctx = WriteContext(space,Instant.parse("2026-01-06T10:00:00Z"),TimeZone.UTC,null) { id(next++) }
        val result = BatchFormSave.prepare(data,BatchFormSubmission(data.fields,data.sellerText,data.containerText,null,false,null,false),
            id(8),ctx,CollectionRole.Editor,BatchFormReferences(emptyList(),emptyList(),Places(),PlantLookups(),emptyList(),emptyList()))
        val added = result.writes.filterIsInstance<RecordWrite.New>().map { it.record }
        assertEquals(listOf("sellers","propagations","timeline"),added.map { it.key.kind })
        assertEquals(added.first().key.id,added[1].data.batchId("sellerId"))
        assertNull(data.fields.batchId("sellerId"))
        assertEquals(id(5),result.wishAfterCommit?.key?.id)
        assertTrue(result.replace)
        assertTrue(BatchFormSave.finishWish(wish,emptyList(),id(8),ctx,CollectionRole.Editor).marked)
    }

    @Test
    fun anOlderBatchWithTheSameParentWinsAndDoesNotOverwriteTheNewName() {
        val parent = id(2)
        val same = row("propagations",3) { put("parentPlantId",parent); put("startedOn","2025-01-01"); put("medium","Leca") }
        val newer = row("propagations",4) { put("genus","Demo"); put("startedOn","2026-01-01"); put("medium","Soil") }
        val fields = buildJsonObject { put("parentPlantId",parent); put("genus","Demo"); put("soilMixId",id(7)); put("medium","Water") }
        assertEquals(same.key,BatchFormChoices.lastTime(fields,listOf(newer,same),TimeZone.UTC)?.key)
        val applied = BatchFormChoices.useLastTime(fields,same.data)
        assertEquals("Leca",applied["medium"].string)
        assertEquals("Demo",applied["genus"].string)
        assertEquals(JsonNull,applied["soilMixId"])
        assertNull(BatchFormChoices.lastTime(applied,listOf(newer,same),TimeZone.UTC))
    }

    @Test
    fun parentWishAndEmptyStartsMatchTheRealWebForm() = runTest {
        val cases = Json.parseToJsonElement(goldenVectors("batch-form-start")).jsonObject.getValue("cases").jsonArray
        assertEquals(4,cases.size)
        for (c in cases.map { it.jsonObject }) {
            val input = c.getValue("input").jsonObject
            val wanted = c.getValue("expected").jsonObject
            val p = RawRecord.read(space,"plants",input.getValue("parent").toString())
            val w = RawRecord.read(space,"wishes",input.getValue("wish").toString())
            val data = assertNotNull(loader(p,w).load(BatchFormRequest(parentId=input.batchId("parentId"),wishId=input.batchId("wishId")),
                CollectionRole.Editor,LocalDate.parse(input.batchText("today")!!),"en"))
            for ((key,value) in wanted) {
                val got = if (key == "wishHere") JsonPrimitive(BatchFormChoices.wishHere(data.fields,data.wish,data.wishes,TimeZone.UTC)?.key?.id)
                    else data.fields[key] ?: JsonNull
                assertEquals(value,got,c.batchText("name") + ": " + key)
            }
        }
    }

    @Test
    fun thePlannerExcludesDeletedBatchesAndRoundsHalfDaysAwayFromZero() {
        val rows = (1..4).map { n -> row("propagations",n) {
            put("startedOn","2026-01-01"); put("rootedOn","2026-01-0" + (n+1))
        } }
        assertNull(BatchFormChecks.readyBy("Cutting","Water",day.toString(),day,rows))
        val answer = assertNotNull(BatchFormChecks.readyBy("Cutting","Water","2026-01-12",day,rows))
        assertEquals(3,answer.usual)
        assertEquals(LocalDate(2026,1,8),answer.safeStartBy)
        assertNull(BatchFormChecks.readyBy("Cutting","Water","2026-01-12",day,rows.take(2))?.startBy)
    }

    @Test
    fun validationKeepsTheWebOrderAndDoesNotValidateHiddenSeedOrCormValues() {
        val fields = buildJsonObject {
            put("nameQualifier","Cf"); put("startedOn","2026-01-02"); put("collectionNumber","abc"); put("cormSizeMm",-1)
            put("seedsGerminated",-1); put("givenAwayCount",-1); put("waterChangeDays",61)
        }
        assertEquals(listOf("batch_form_propagations_err_need_name","batch_form_plants_err_qualifier_needs_species",
            "batch_form_plants_number_not_valid","batch_form_propagations_err_counts_negative",
            "batch_form_propagations_err_water_change_days","batch_form_propagations_dry_message","batch_form_propagations_potted_up_below_plants"),
            BatchFormChecks.problems(fields,day,false,true,true,2).map { it.resource })
    }
}

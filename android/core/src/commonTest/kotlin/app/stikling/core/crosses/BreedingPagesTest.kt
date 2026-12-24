package app.stikling.core.crosses

import app.stikling.core.goldenVectors
import app.stikling.core.storage.*
import app.stikling.core.storage.RecordOwner
import app.stikling.core.sync.*
import app.stikling.core.today.*
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class BreedingPagesTest {
    private val space = RecordSpace(RecordOwner.Collection,"synthetic")
    private val today = LocalDate(2026,12,12)
    private fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12,'0')
    private fun raw(kind: String, n: Int, vararg fields: Pair<String,JsonElement>) = RawRecord.read(space,kind,
        JsonObject(fields.toMap() + ("id" to JsonPrimitive(id(n)))).toString())
    private fun pages(vararg r: RawRecord, role: CollectionRole = CollectionRole.Editor) =
        BreedingPages(space,r.toList(),TimeZone.UTC,"en",role)
    private val ctx = WriteContext(space,Instant.parse("2026-12-12T12:00:00Z"),TimeZone.UTC,null) { id(200) }

    @Test
    fun aLocalFilterDoesNotReadTheCollectionAgain() = runTest {
        val reads = mutableListOf<String>()
        val store = object : RecordStore by TodayStore(buildJsonObject {}) {
            override suspend fun list(space: RecordSpace,kind: String): List<RawRecord> {
                assertEquals(this@BreedingPagesTest.space,space)
                reads.add(kind)
                return if(kind=="crosses") listOf(raw("crosses",1)) else emptyList()
            }
        }
        val snap = BreedingPageLoader(store,space,TimeZone.UTC).load("da",CollectionRole.Helper)
        assertEquals(1,snap.log(BreedingFilter.NotKnown).size)
        assertTrue(snap.log(BreedingFilter.Took).isEmpty())
        assertFalse(snap.mayEdit)
        assertEquals(BreedingPages.kinds,reads)
    }

    @Test
    fun anEditPreservesUnknownMembersAndRejectsUnreadableText() {
        val old = raw("pollen",10,"fromName" to JsonPrimitive("A"),"futureField" to JsonPrimitive("saved"))
        val edited = BreedingForms.save(SeedRecordKind.Pollen,old,buildJsonObject { put("note"," New ") },ctx,CollectionRole.Editor) as RecordWrite.Edit
        val after = old.edit(edited.edits)
        assertEquals("saved",after.data["futureField"].string)
        assertEquals("New",after.data["note"].string)
        assertFailsWith<IllegalArgumentException> { BreedingForms.save(SeedRecordKind.Pollen,old,buildJsonObject { put("note",7) },ctx,CollectionRole.Editor) }
    }

    @Test
    fun crossAndLotPagesReadTheSameFamilyAsTheReferenceBook() {
        for (c in wireJson.parseToJsonElement(goldenVectors("crosses-seeds-pages")).jsonObject.getValue("cases").jsonArray) {
            val input = c.jsonObject.getValue("input").jsonObject
            val expected = c.jsonObject.getValue("expected").jsonObject
            val records = input.flatMap { (kind,rows) -> rows.jsonArray.map { RawRecord.read(space,kind,it.toString()) } }
            val pages = BreedingPages(space,records,TimeZone.UTC,"en",CollectionRole.Editor)
            val row = pages.log(BreedingFilter.NotKnown).single()
            val counts = pages.seedlings(row)
            val lot = pages.have.single()
            assertEquals(expected, buildJsonObject {
                put("parent",row.pod.label); put("title",row.title); put("sown",counts.sown); put("cameUp",counts.cameUp)
                put("growing",counts.growing); put("alive",counts.alive); put("kept",counts.kept)
                put("lotTitle",lot.title); put("seedsSown",lot.seedsSown); put("percent",BreedingForms.testPercent(lot.tests.single()))
                val age = BreedingForms.pollenAge(LocalDate(2026,10,13),today)
                put("pollenAge","${age.count} ${age.unit} ago")
                val errors = BreedingForms.errors(SeedRecordKind.Cross,null,buildJsonObject {
                    put("pollinatedOn","2026-12-13"); put("seedRipeOn","2026-12-12"); put("flowersPollinated",0); put("seedAmount",-1)
                },today)
                // Mapping is from Core Resources/Crosses.resx. The Kotlin API returns language-neutral keys.
                val labels = mapOf("need_pod_parent" to "Say which plant the pod grew on, or type a name.",
                    "need_pollen_parent" to "Say which plant the pollen came from, or type a name.",
                    "future" to "That day hasn't come yet.", "ripe_before_pollinated" to "The seed can't be ripe before the flower was pollinated.",
                    "count" to "Flowers and pods have to be whole numbers, with at least one flower.",
                    "amount" to "The amount has to be more than nothing.")
                put("errors",JsonArray(errors.map { JsonPrimitive(labels.getValue(it)) }))
            })
        }
    }

    @Test
    fun pollenQueriesKeepTheChosenParentAndDoNotOfferSpentSamplesForNewCrosses() {
        val plant = raw("plants",1,"nickname" to JsonPrimitive("Fern"),"genus" to JsonPrimitive("Hoya"),
            "species" to JsonPrimitive("old"),"nameQualifier" to JsonPrimitive("Sp"))
        val pollen = raw("pollen",2,"fromPlantId" to JsonPrimitive(id(1)),"fromName" to JsonPrimitive("Original"))
        val spent = raw("pollen",3,"usedUpOn" to JsonPrimitive("2026-12-10"))
        val p = pages(plant,pollen,spent)
        assertEquals(1,p.storedPollen(null).size)
        val f = BreedingForms.newCross(p,today,id(1),null,id(2))
        assertEquals("Original",f["pollenParentName"].string)
        assertEquals("Fern",f["podParentName"].string)
        val sample = BreedingForms.newPollen(p,today,id(1))
        assertEquals(JsonNull,sample["species"])
        assertEquals(listOf("pollenId"),BreedingForms.pickPollen(null).keys.toList())
        assertFalse(BreedingForms.more(SeedRecordKind.Pollen,sample))
        assertTrue(BreedingForms.more(SeedRecordKind.Cross,f))
    }

    @Test
    fun aDerivedLotReopensAndAnotherOneStartsWithoutTheSpentMark() {
        val cross = raw("crosses",1,"podParentName" to JsonPrimitive("A"),"pollenParentName" to JsonPrimitive("B"))
        val first = BreedingForms.newLot(pages(cross),today,id(1),false)
        val lot = RawRecord.read(space,"seedLots",buildJsonObject {
            put("id",first.derived!!.id); put("crossId",id(1)); put("usedUpOn","2026-12-11")
        }.toString())
        val p = pages(cross,lot)
        assertEquals(lot.key.id,BreedingForms.newLot(p,today,id(1),false).redirect)
        val another = BreedingForms.newLot(p,today,id(1),true)
        assertNull(another.derived)
        assertEquals(JsonNull,another.fields["usedUpOn"])
        val new = BreedingForms.saveLot(p,null,another,buildJsonObject { put("amount",2) }," From outside ",ctx,CollectionRole.Editor).single() as RecordWrite.New
        assertEquals("Seeds",new.record.data["amountUnit"].string)
        assertEquals("From outside",new.record.data["source"].string)
    }

    @Test
    fun detailDecisionsAreBasedOnCurrentRoleSeedAndLinkedRows() {
        val cross = raw("crosses",1,"seedAmount" to JsonPrimitive("0.0000000000000000000000000001"),"outcome" to JsonPrimitive("0"))
        val viewer = pages(cross,role=CollectionRole.Helper)
        assertFalse(viewer.detail(viewer.crosses.single()).showFirstLot)
        val editor = pages(cross)
        val view = editor.detail(editor.log(BreedingFilter.Took).single())
        assertFalse(view.showQuickOutcome)
        assertTrue(view.showFirstLot)
        assertFalse(view.showAnotherLot)
        assertFalse(view.canPickForCompare)
    }

    @Test
    fun helpersCannotWriteAndAnEmptyTestResultIsNotZero() {
        val lot = raw("seedLots",1,"genus" to JsonPrimitive("Hoya"))
        assertFalse(pages(lot,role = CollectionRole.Helper).mayEdit)
        assertFailsWith<IllegalArgumentException> { BreedingForms.setUsedUp(lot,true,today,ctx,CollectionRole.Helper) }
        assertFailsWith<IllegalArgumentException> { BreedingForms.addTest(lot,today,10,null,null,ctx,CollectionRole.Editor) }
        val test = BreedingForms.addTest(lot,today,10,0,null,ctx,CollectionRole.Editor) as RecordWrite.New
        assertEquals(0,BreedingForms.testPercent(test.record))
        assertTrue(BreedingForms.delete(SeedRecordKind.Lot,lot,id(99),ctx,CollectionRole.Editor).isEmpty())
    }
}

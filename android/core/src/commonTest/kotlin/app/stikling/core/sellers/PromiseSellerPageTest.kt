package app.stikling.core.sellers

import app.stikling.core.goldenVectors
import app.stikling.core.model.*
import app.stikling.core.promises.*
import app.stikling.core.storage.*
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*

class PromiseSellerPageTest {
    private fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12, '0')
    private fun JsonObject.rows(k: String) = getValue(k).jsonArray.map { it.jsonObject }
    private fun JsonObject.ids(k: String) = getValue(k).jsonArray.map { it.jsonPrimitive.content }
    private fun JsonObject.number(k: String) = getValue(k).jsonPrimitive.int
    private fun case() = wireJson.parseToJsonElement(goldenVectors("promise-seller-pages")).jsonObject.rows("cases").single()

    @Test
    fun followsTheSellerAndSummarizesOnlyItsPlantsAndCuttings() {
        val c = case()
        val i = c.getValue("input").jsonObject
        val e = c.getValue("expected").jsonObject
        val records = mapOf("sellers" to i.rows("sellers"), "plants" to i.rows("plants"), "propagations" to i.rows("batches"), "pestCases" to i.rows("pests"))
        fun read(n: Int, role: CollectionRole = CollectionRole.Editor) = SellerPageLoader.read(records, TimeZone.UTC,"en",role,id(n))
        val r = read(101)
        val d = assertNotNull(r.detail)
        assertEquals(e.ids("plants"),d.plants.map { it.id })
        assertEquals(e.ids("batches"),d.batches.map { it.id })
        assertEquals(e.number("stillHere"),d.stillHere)
        assertEquals(e.number("givenAway"),d.givenAway)
        assertEquals(e.number("pestCases"),d.pestCases)
        assertEquals(e.number("plantsWithPests"),d.plantsWithPests)
        assertEquals(e.number("arrivedGood"),d.ratings["Good"])
        assertEquals(e.number("arrivedPoor"),d.ratings["Poor"])
        assertEquals(e.number("paidCount"),d.paidCount)
        assertEquals(e.getValue("paidTotal").jsonPrimitive.content,d.paid.first)
        assertEquals("1.375",e.getValue("paidAverage").jsonPrimitive.content)
        assertEquals("1.38",d.paid.second)
        assertEquals(mapOf("Damaged" to 2, "RootRot" to 1), d.problems)
        assertEquals(listOf(id(101),id(103)),r.list.map { it.seller.id })
        assertEquals(listOf(id(103)),d.mergeChoices.map { it.seller.id })
        assertEquals(id(101),read(102).redirect)
        assertNull(read(404).detail)
        assertFalse(assertNotNull(read(101,CollectionRole.Helper).detail).editable)
    }

    @Test
    fun matchesThePromiseCardRowsAndDoesNotOfferWritesToHelpers() {
        val c = case()
        val records = c.getValue("input").jsonObject.rows("promises")
        fun read(role: CollectionRole) = PromiseCardLoader.read(records,TimeZone.UTC,role,PromiseOf.Plant,id(201),false)
        val editor = read(CollectionRole.Editor)
        assertEquals(c.getValue("expected").jsonObject.ids("promises"), editor.rows.map { it.promise.id })
        assertTrue(editor.visible && editor.mayAdd)
        val priced = editor.rows.single { it.promise.id == id(502) }
        assertEquals("3.125",priced.price)
        assertEquals("Note",priced.draft().note)
        assertTrue(priced.offersPaid && priced.canHandOver && priced.canEdit)
        val closed = editor.rows.single { it.promise.id == id(501) }
        assertTrue(closed.canDelete)
        assertFalse(closed.canDrop || closed.canHandOver || closed.canEdit)
        val helper = read(CollectionRole.Helper)
        assertTrue(helper.visible)
        assertFalse(helper.mayAdd || helper.rows.any { it.canDelete || it.canDrop || it.canHandOver || it.canEdit })
    }

    @Test
    fun opensEmptyCardsOnlyWhenRequestedAndOffersOwedBackForSeedAndPollenOnly() {
        for (of in PromiseOf.entries) {
            fun read(show: Boolean) = PromiseCardLoader.read(emptyList(),TimeZone.UTC,CollectionRole.Viewer,of,id(87),showWhenEmpty=show)
            assertFalse(read(false).visible)
            assertTrue(read(true).visible)
            assertEquals(of==PromiseOf.SeedLot || of==PromiseOf.Pollen, PromiseState.OwedBack in read(true).choices)
        }
    }

    @Test
    fun roundsPricesAfterAddingAllPlantsIncludingZeroPrices() {
        assertEquals("0" to null,sellerMoney(emptyList()))
        assertEquals("2.75" to "1.38",sellerMoney(listOf("2.75","0")))
        assertEquals("0" to "0",sellerMoney(listOf("-0.4","0.1","0.3")))
        assertEquals("9007199254740993" to "9007199254740993",sellerMoney(listOf("9007199254740993")))
    }

    @Test
    fun newPromisesGoThroughTheWriterAndDoNotKeepAHiddenCount() {
        val space = RecordSpace(RecordOwner.Collection,"synthetic")
        val owner = id(90)
        val plant = RawRecord.read(space,"plants",buildJsonObject { put("id",owner); put("status","Active") }.toString())
        val ctx = WriteContext(space,Instant.parse("2024-04-04T12:00:00Z"),TimeZone.UTC,id(72)){ id(92) }
        val writer = PromiseWrites(ctx,CollectionRole.Editor,PromiseRecords(emptyList(),listOf(plant)))
        val r = PromiseCardLoader.read(emptyList(),TimeZone.UTC,CollectionRole.Editor,PromiseOf.Plant,owner,asksCount=false)
        val d = PromiseCardDraft(" Alex ",9,"2.75",note=" hello ")
        val updates = r.save(writer,d,LocalDate.parse("2024-04-04"))
        val first = (updates.first() as RecordWrite.New).record.data
        assertEquals(JsonNull,first["count"])
        assertEquals(JsonPrimitive("Alex"),first["to"])
        assertEquals("2.75",first.getValue("price").jsonPrimitive.content)
        assertFalse(first.getValue("price").jsonPrimitive.isString)
        assertEquals(JsonPrimitive("hello"),first["note"])
        assertEquals(JsonPrimitive("2024-04-04"),first["madeOn"])
        val viewer = PromiseCardLoader.read(emptyList(),TimeZone.UTC,CollectionRole.Viewer,PromiseOf.Plant,owner)
        assertFailsWith<IllegalArgumentException> { viewer.save(writer,d,LocalDate.parse("2024-04-04")) }
    }

    @Test
    fun keepsAwayAndSharedPotNotesSeparateFromADeadPlantAndUsesTheLastField() {
        fun row(n: Int, extra: JsonObject = JsonObject(emptyMap())) = buildJsonObject {
            put("id",id(n)); put("sellerId",id(1)); put("name","Test"); extra.forEach { (k,v) -> put(k,v) }
        }
        val source = mapOf("sellers" to listOf(row(1)),"plants" to listOf(
            row(2,buildJsonObject { put("livesElsewhere",true); put("LivesWith"," Morgan "); put("arrivedIn","Poor") }),
            row(3,buildJsonObject { put("PottedWithPlantId",id(5)) }),
            row(4,buildJsonObject { put("Status","Active"); put("status","Died") })
        ))
        val d=assertNotNull(SellerPageLoader.read(source,TimeZone.UTC,"en",CollectionRole.Helper,id(1)).detail)
        val by=d.plants.associateBy { it.id }
        assertEquals("StatusLivesWith",by.getValue(id(2)).statusNote)
        assertEquals("Morgan",by.getValue(id(2)).livesWith)
        assertTrue(by.getValue(id(2)).poorArrival)
        assertEquals("StatusPottedWithOther",by.getValue(id(3)).statusNote)
        assertEquals("StatusDied",by.getValue(id(4)).statusNote)
        assertEquals(0,d.stillHere)
    }

    private fun reviewCases() = wireJson.parseToJsonElement(goldenVectors("seller-review-examples")).jsonObject.rows("cases")

    @Test
    fun keepsEntireNamesInCultureOrderOnTheListAndItsTwoDetailPickers() {
        for (c in reviewCases().filter { "language" in it.getValue("input").jsonObject }) {
            val i = c.getValue("input").jsonObject
            val expected = c.getValue("expected").jsonObject
            val language = i.getValue("language").jsonPrimitive.content
            fun check(names: List<String>, order: List<String>) {
                val owner = id(120)
                val entries = (listOf("Main") + names).mapIndexed { n,name -> buildJsonObject {
                    put("id",if(n==0) owner else id(1000+n)); put("name",name)
                } }
                val plants = names.mapIndexed { n,name -> buildJsonObject {
                    put("id",id(2000+n));put("sellerId",owner);put("nickname",name)
                } }
                val all = SellerPageLoader.read(mapOf("sellers" to entries,"plants" to plants),TimeZone.UTC,language,CollectionRole.Editor,owner)
                assertEquals(order,all.list.filterNot { it.seller.id==owner }.map { it.seller.name },language)
                val detail = assertNotNull(all.detail)
                assertEquals(order,detail.mergeChoices.map { it.seller.name },language)
                assertEquals(order,detail.plants.map { it.name },language)
            }
            check(i.ids("words"),expected.ids("ordered"))
            check(i.ids("ligatures"),expected.ids("forward"))
            check(i.ids("ligatures").reversed(),expected.ids("reverse"))
            val marks = expected.ids("marks").map { "p"+it+"z" }
            check(marks.reversed(),marks)
        }
    }

    @Test
    fun showsFutureStatusNumbersAsWrittenByCoreWithoutCountingThemAsDead() {
        val c = reviewCases().single { "values" in it.getValue("input").jsonObject }
        val e = c.getValue("expected").jsonObject
        val owner=id(101)
        val rows=c.getValue("input").jsonObject.getValue("values").jsonArray.mapIndexed { n,v ->
            buildJsonObject { put("id",id(201+n));put("sellerId",owner);put("nickname","Plant "+n);put("status",v) }
        }
        val seller=buildJsonObject { put("id",owner);put("name","Synthetic") }
        val d=assertNotNull(SellerPageLoader.read(mapOf("plants" to rows,"sellers" to listOf(seller)),TimeZone.UTC,"en",CollectionRole.Helper,owner).detail)
        assertEquals(e.number("died"),d.died)
        assertEquals(e.number("stillHere"),d.stillHere)
        assertEquals(e.ids("states"),d.plants.map { it.status })
        assertEquals(e.getValue("notes").jsonArray.map { it.jsonPrimitive.contentOrNull },d.plants.map { it.statusNote })
    }
}

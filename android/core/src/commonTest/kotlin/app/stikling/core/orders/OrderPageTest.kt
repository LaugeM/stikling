package app.stikling.core.orders

import app.stikling.core.goldenVectors
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import app.stikling.core.today.*
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class OrderPageTest {
    private val space = RecordSpace(RecordOwner.Collection,"sample")
    private val c = WriteContext(space,Instant.parse("2026-12-19T13:00:00Z"),TimeZone.UTC,null) { id(95) }
    private val today = LocalDate(2026,12,19)
    private fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12,'0')
    private fun raw(kind: String, n: Int, vararg fields: Pair<String,JsonElement>) = RawRecord.read(space,kind,
        JsonObject(mapOf("id" to JsonPrimitive(id(n))) + fields.toMap()).toString())
    private fun obj(vararg f: Pair<String,String>) = JsonObject(f.associate { it.first to JsonPrimitive(it.second) })
    private fun read(rows: OrderRows, role: CollectionRole = CollectionRole.Editor) =
        OrderPageLoader.read(rows, emptyList(), emptyList(), emptyList(), c, role, "da")

    @Test
    fun pagesMatchTheOrderServiceForAllSevenReferenceCollections() {
        for (v in wireJson.parseToJsonElement(goldenVectors("order-page")).jsonObject.getValue("cases").jsonArray) {
            val name = v.jsonObject.getValue("name").jsonPrimitive.content
            val i = v.jsonObject.getValue("input").jsonObject
            val e = v.jsonObject.getValue("expected").jsonObject
            fun rows(k: String, kind: String = k) = i.getValue(k).jsonArray.map { RawRecord.read(space,kind,it.toString()) }
            val page = read(OrderRows(rows("orders"),rows("items","orderItems"),rows("plants"),sellers=rows("sellers")))
            val p = (page.onWay + page.arrived).single()
            fun s(k: String) = e.getValue(k).jsonPrimitive.contentOrNull
            assertEquals(s("sellerId"),p.sellerId,name); assertEquals(s("sellerName"),p.sellerName,name)
            assertEquals(s("arrivedOn"),p.arrivedOn?.toString(),name); assertEquals(s("isOnTheWay"),p.onWay.toString(),name)
            assertEquals(s("cameCount"),p.came.toString(),name); assertEquals(s("itemsTotal"),p.itemsTotal,name)
            assertEquals(s("total"),p.total,name); assertEquals(s("each"),p.shippingEach,name)
            assertEquals(e.getValue("ids").jsonArray.map { it.jsonPrimitive.content },p.lines.map { it.id },name)
            assertEquals(e.getValue("prices").jsonArray.map { it.jsonPrimitive.contentOrNull },p.lines.map { it.price },name)
        }
    }

    @Test
    fun emptyOrdersAndItemsThatAreStillOnTheWayStayInTheFirstGroup() {
        fun order(n: Int, expected: String? = null) = raw("orders",n,"expectedOn" to JsonPrimitive(expected),"orderedOn" to JsonPrimitive("2026-12-01"))
        val item = raw("orderItems",15,"orderId" to JsonPrimitive(id(1).uppercase()),"Name" to JsonPrimitive("old"),
            "NAME" to JsonPrimitive("new"),"wishId" to JsonPrimitive(id(12)), "price" to JsonPrimitive("2.50"))
        val gone = raw("orderItems",16,"orderId" to JsonPrimitive(id(3)), "didNotCome" to JsonPrimitive(true))
        val r = read(OrderRows(listOf(order(1),order(2,"2026-12-30"),order(3)),listOf(item,gone)))
        assertEquals(listOf(id(2),id(1)),r.onWay.map { it.id })
        assertEquals(listOf(id(3)),r.arrived.map { it.id })
        val p = r.parcel(id(1).uppercase())!!
        assertEquals("2.5",p.itemsTotal)
        assertEquals(ParcelState.WishOnWay,p.lines.single().state)
        assertEquals("new",p.lines.single().displayName)
        assertFalse(r.mayUnpack(r.parcel(id(2))!!))
    }

    @Test
    fun aNewOrderStartsWithAnOpenWishOnlyAndReadsItsSellerAfterAMerge() {
        val old = raw("sellers",7,"deletedAt" to JsonPrimitive("2026-12-10T00:00:00Z"),"mergedIntoId" to JsonPrimitive(id(8)))
        val seller = raw("sellers",8,"name" to JsonPrimitive("Leaf"))
        val wish = raw("wishes",15,"name" to JsonPrimitive("Tiny"),"genus" to JsonPrimitive("Hoya"))
        val got = raw("wishes",16,"gotOn" to JsonPrimitive("2026-12-10"))
        val rows = OrderRows(wishes=listOf(wish,got),sellers=listOf(seller,old))
        val data = read(rows)
        val f = OrderPageRules.form(data,today,null,{ id(91) },id(7).uppercase(),id(15))!!
        assertEquals("Leaf",f.sellerText); assertEquals(JsonPrimitive("Hoya"),f.lines.single()["genus"])
        assertEquals(JsonPrimitive(today.toString()),f.form["orderedOn"])
        assertTrue(OrderPageRules.form(data,today,null,{ id(92) },wish=id(16))!!.lines.isEmpty())
        assertNull(OrderPageRules.form(data,today,id(23),{ error("Existing orders do not need ids.") }))
        assertFailsWith<IllegalArgumentException> { OrderPageRules.form(read(rows,CollectionRole.Helper),today,null,{ id(20) }) }
    }

    @Test
    fun errorsComeOnceAndAnEmptyLineIsNotARequestToDeleteOrSaveAnything() {
        val blank = obj("id" to id(10),"name" to "\u0085","price" to "-7")
        val kept = obj("id" to id(14),"name" to "Moss","price" to "-1")
        val head = obj("id" to id(4),"sellerId" to id(75),"shipping" to "-2","orderedOn" to "2026-05-01","expectedOn" to "2026-04-30")
        val form = OrderDraft(head,"\u00a0",listOf(blank,kept,kept))
        assertEquals(listOf("order_needs_seller","order_shipping_negative","order_expected_before_ordered","order_item_price_negative"),OrderPageRules.errors(form))
        assertEquals(listOf(kept,kept),OrderPageRules.kept(form.lines))
        val f = OrderDraft(obj("id" to id(4),"orderedOn" to "2026-05-01"),"  A\u0085 Shop ",listOf(blank))
        val writes = OrderPageRules.save(f,emptySet(),OrderRows(),c,CollectionRole.Editor)
        assertEquals(listOf("sellers","orders"),writes.map { (it as RecordWrite.New).record.key.kind })
        assertEquals(JsonPrimitive("A Shop"),(writes.last() as RecordWrite.New).record.data["sellerName"])
    }

    @Test
    fun unpackingCanMarkAnItemWithoutCreatingARoomOrAPlant() {
        val order = raw("orders",1,"sellerName" to JsonPrimitive("Leaf"))
        val row = raw("orderItems",2,"name" to JsonPrimitive("B"),"orderId" to JsonPrimitive(id(1)))
        val rows = OrderRows(listOf(order),listOf(row))
        val data = read(rows); val p = data.onWay.single()
        val picked = OrderPageRules.startingChoices(p).single()
        val marked = picked.toggle().copy(missing=true)
        assertTrue(marked.toggle().ticked); assertFalse(marked.toggle().missing)
        assertFalse(OrderPageRules.canSave(listOf(picked.toggle())))
        val done = OrderPageRules.unpack(p,listOf(marked),today,"Unused Room",data,rows,emptyList(),emptyList(),c,CollectionRole.Editor)
        assertEquals("orderItems",(done.writes.single() as RecordWrite.Edit).key.kind)
        assertTrue(done.plantIds.isEmpty())
        assertFailsWith<IllegalArgumentException> { OrderPageRules.unpack(p,listOf(picked),today,null,data,rows, emptyList(),emptyList(),c,CollectionRole.Helper) }
    }

    @Test
    fun suggestionsKeepCultureSensitiveSubstringsSeparateFromSellerIdentity() {
        val sellers = listOf("Åland", "Bark", " A   Shop ", "Moss", "North")
            .mapIndexed { n, name -> raw("sellers", n + 4, "name" to JsonPrimitive(name)) }
        val plants = listOf(raw("plants",17,"status" to JsonPrimitive(0)),raw("plants",18,"status" to JsonPrimitive(78)))
        val data = read(OrderRows(plants=plants,sellers=sellers))
        assertEquals(listOf("Åland"), data.matchingSellers("aal"))
        assertTrue(data.mayOfferNewSeller("Aaland"))
        assertFalse(data.mayOfferNewSeller("a shop"))
        assertTrue(data.matchingSellers("a shop").isEmpty())
        assertEquals(listOf(id(17)),data.plantChoices.map { it.plant.id })
    }

    @Test
    fun pricesAreTypedLikeTheWebAndRoundedOnlyWhenShown() {
        assertEquals("12.5",OrderPageRules.parsePrice(" 12,500 ").jsonPrimitive.content)
        assertEquals("-12.5",OrderPageRules.parsePrice("12,5-").jsonPrimitive.content)
        assertEquals(JsonNull,OrderPageRules.parsePrice("1e3"))
        assertEquals(JsonNull,OrderPageRules.parsePrice("1,2.5"))
        assertEquals("1,24",OrderPageRules.priceText("1.235","da"))
        assertEquals("79228162514264337593543950335",OrderPageAmounts.add("79228162514264337593543950334","1"))
        assertEquals("-1.34",OrderPageAmounts.add("-4.25","2.91"))
        assertEquals("0",OrderPageAmounts.add("-4.25","4.25"))
    }
}

package app.stikling.core.orders

import app.stikling.core.edits.AskFirst
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditChoice
import app.stikling.core.edits.EditQuestion
import app.stikling.core.goldenVectors
import app.stikling.core.names.*
import app.stikling.core.storage.JsonEdit
import app.stikling.core.storage.JsonStep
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
    private fun read(rows: OrderRows, role: CollectionRole = CollectionRole.Editor, propagations: List<RawRecord> = emptyList()) =
        OrderPageLoader.read(records(rows, propagations), c, role, "da")
    private fun records(rows: OrderRows, propagations: List<RawRecord> = emptyList()) = OrderRecords(rows, propagations, emptyList())

    @Test
    fun pagesMatchTheOrderServiceForTheReferenceCollections() {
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
        assertEquals("Leaf",f.draft.seller); assertEquals("Hoya",f.draft.lines.single().genus)
        assertEquals(today.toString(),f.draft.orderedOn); assertFalse(f.changed)
        assertTrue(OrderPageRules.form(data,today,null,{ id(92) },wish=id(16))!!.draft.lines.isEmpty())
        assertNull(OrderPageRules.form(data,today,id(23),{ error("Existing orders do not need ids.") }))
        assertFailsWith<IllegalArgumentException> { OrderPageRules.form(read(rows,CollectionRole.Helper),today,null,{ id(20) }) }
    }

    @Test
    fun aPrefilledWishIsSavedWithItsNamesAndLinkEvenWhenOnlyThePriceChanges() {
        val wish = raw("wishes", 15, "genus" to JsonPrimitive("Hoya"), "species" to JsonPrimitive("carnosa"))
        val rows = OrderRows(wishes = listOf(wish))
        var next = 80
        val form = OrderPageRules.form(read(rows), today, null, { id(next++) }, wish = id(15))!!
        for (price in listOf("", "35")) {
            val draft = form.draft.copy(seller = "Leaf", lines = listOf(form.draft.lines.single().copy(price = price)))
            val item = save(form.copy(draft = draft), rows).filterIsInstance<RecordWrite.New>()
                .single { it.record.key.kind == "orderItems" }.record.data
            assertEquals(JsonPrimitive(id(15)), item["wishId"])
            assertEquals(JsonPrimitive("Hoya"), item["genus"])
            assertEquals(JsonPrimitive("carnosa"), item["species"])
            assertEquals(if (price.isEmpty()) JsonNull else JsonPrimitive(35), item["price"])
        }
    }

    private fun open(draft: OrderDraft) = OpenOrder(OrderDraft(draft.id, true, orderedOn = draft.orderedOn), draft)
    private fun order(vararg f: Pair<String,JsonElement>) = raw("orders",1,"sellerName" to JsonPrimitive("Leaf"),
        "orderedOn" to JsonPrimitive("2026-12-01"),"createdAt" to JsonPrimitive("2026-12-01T00:00:00Z"),"updatedAt" to JsonPrimitive("2026-12-02T00:00:00Z"),*f)
    private fun item(n: Int, name: String, vararg f: Pair<String,JsonElement>) = raw("orderItems",n,"orderId" to JsonPrimitive(id(1)),
        "name" to JsonPrimitive(name),"updatedAt" to JsonPrimitive("2026-12-02T00:00:00Z"),"createdAt" to JsonPrimitive("2026-12-0${n % 9 + 1}T00:00:00Z"),*f)
    private fun edit(rows: OrderRows) = OrderPageRules.form(read(rows),today,id(1),{ id(90) })!!
    private fun save(form: OpenOrder, rows: OrderRows) = OrderPageRules.save(form,rows,c,CollectionRole.Editor)!!
    private fun fields(w: RecordWrite) = (w as RecordWrite.Edit).edits.filterIsInstance<JsonEdit.Set>()
        .associate { (it.path.single() as JsonStep.Field).name to it.value } - "updatedAt"

    @Test
    fun everyErrorNamesItsFieldAndAnUntouchedRowIsNotAnItem() {
        val lines = listOf(OrderLineDraft(id(10)),OrderLineDraft(id(11),price="-7"),OrderLineDraft(id(12),"Moss",price="x"))
        val form = open(OrderDraft(id(4),true,"\u00a0","2026-05-01","2026-04-30","-2",lines=lines))
        assertEquals(listOf(OrderProblem.NeedsSeller to "seller",OrderProblem.ShippingNegative to "shipping",
            OrderProblem.ExpectedBeforeOrdered to "expectedOn",OrderProblem.NameNeeded to id(11),OrderProblem.PriceNegative to id(11),
            OrderProblem.NotANumber to id(12)),OrderPageRules.errors(form).map { it.problem to it.field })
        val writes = save(open(OrderDraft(id(4),true,"  A\u0085 Shop ","2026-05-01",lines=lines.take(1))),OrderRows())
        assertEquals(listOf("sellers","orders"),writes.map { (it as RecordWrite.New).record.key.kind })
        assertEquals(JsonPrimitive("A Shop"),(writes.last() as RecordWrite.New).record.data["sellerName"])
    }

    @Test
    fun savingWritesOnlyWhatThePersonChanged() {
        val form = edit(OrderRows(listOf(order()),listOf(item(2,"A"),item(3,"B"))))
        assertTrue(save(form,OrderRows(listOf(order()),listOf(item(2,"A"),item(3,"B")))).isEmpty())
        val elsewhere = OrderRows(listOf(order("notes" to JsonPrimitive("theirs"))),
            listOf(item(2,"A","price" to JsonPrimitive(4)),item(3,"Theirs"),item(5,"Added")))
        val typed = form.copy(draft=form.draft.copy(shipping="9,5").line(id(2)) { it.typed("A2") })
        val writes = save(typed,elsewhere)
        assertEquals(listOf(id(1),id(2)),writes.map { (it as RecordWrite.Edit).key.id })
        assertEquals(mapOf<String,JsonElement>("shipping" to JsonPrimitive(9.5)).toString(),fields(writes[0]).toString())
        assertEquals(mapOf<String,JsonElement>("name" to JsonPrimitive("A2")),fields(writes[1]))
        val removed = save(form.copy(draft=form.draft.remove(id(3))),elsewhere.copy(items=listOf(item(2,"A"),item(3,"B"),item(5,"Added"))))
        assertEquals(setOf("deletedAt"),fields(removed.single()).keys)
    }

    @Test
    fun newItemsStayInTheOrderTheyWereTyped() {
        val lines = listOf(OrderLineDraft(id(12),"First"),OrderLineDraft(id(10),"Second"),OrderLineDraft(id(11),"Third"))
        val writes = save(open(OrderDraft(id(4),true,"Shop","2026-05-01",lines=lines)),OrderRows()).map { (it as RecordWrite.New).record }
        fun of(kind: String) = writes.filter { it.key.kind == kind }
        val shown = read(OrderRows(of("orders"),of("orderItems"),sellers = of("sellers"))).parcel(id(4))!!.lines
        assertEquals(listOf(id(12),id(10),id(11)),shown.map { it.id })
        assertEquals(3,of("orderItems").map { it.data.getValue("createdAt") }.distinct().size)
    }

    private fun asked(form: OpenOrder, rows: OrderRows, answers: EditAnswers = EditAnswers()) =
        assertFailsWith<AskFirst> { OrderPageRules.save(form,rows,c,CollectionRole.Editor,answers) }.question
    private fun answered(form: OpenOrder, rows: OrderRows, vararg choices: EditChoice): List<RecordWrite> {
        val question = asked(form,rows) as EditQuestion.Newer
        assertEquals(choices.size,question.conflicts.size)
        val answers = question.conflicts.zip(choices).fold(EditAnswers()) { all, (conflict, choice) -> all.pick(conflict,choice) }
        return OrderPageRules.save(form,rows,c,CollectionRole.Editor,answers)!!
    }

    @Test
    fun anOrderDeletedElsewhereComesBackWithItsItemsOnlyWhenAskedTo() {
        val gone = "deletedAt" to JsonPrimitive("2026-12-18T00:00:00Z")
        val form = edit(OrderRows(listOf(order("later" to JsonPrimitive(7))),listOf(item(2,"A"),item(3,"B"),item(4,"C"))))
        val rows = OrderRows(listOf(raw("orders",1,gone)),listOf(raw("orderItems",2,gone),raw("orderItems",3,gone),raw("orderItems",4,gone)))
        val typed = form.copy(draft=form.draft.copy(notes="keep").line(id(2)) { it.typed("A2") }.remove(id(4)))
        assertEquals(EditQuestion.Deleted,asked(typed,rows))
        assertEquals(EditQuestion.Deleted,asked(typed,OrderRows()))
        for (stored in listOf(rows,OrderRows())) {
            val back = OrderPageRules.save(typed,stored,c,CollectionRole.Editor,EditAnswers(bringBack=true))!!.map { (it as RecordWrite.New).record }
            assertEquals(setOf(id(1),id(2),id(3)),back.map { it.key.id }.toSet())
            assertTrue(back.all { it.data["deletedAt"].let { at -> at == null || at == JsonNull } })
            val order = back.single { it.key.kind == "orders" }.data
            assertEquals(listOf(JsonPrimitive("keep"),JsonPrimitive("Leaf"),JsonPrimitive(7)),listOf(order["notes"],order["sellerName"],order["later"]))
            assertEquals(listOf("A2","B"),back.filter { it.key.kind == "orderItems" }.sortedBy { it.key.id }.map { it.data["name"]!!.jsonPrimitive.content })
        }
        val new = open(OrderDraft(id(1),true,"Leaf","2026-12-01"))
        assertNull(OrderPageRules.save(new,rows,c,CollectionRole.Editor))
    }

    @Test
    fun aFieldChangedHereAndElsewhereIsAskedAbout() {
        val form = edit(OrderRows(listOf(order()),listOf(item(2,"A"))))
        val typed = form.copy(draft=form.draft.copy(notes="mine",shipping="9,50"))
        val elsewhere = OrderRows(listOf(order("notes" to JsonPrimitive("theirs"),"shipping" to JsonPrimitive(9.5))),listOf(item(2,"A")))
        val question = asked(typed,elsewhere) as EditQuestion.Newer
        assertEquals(listOf("notes"),question.conflicts.map { it.unit.name })
        assertEquals(mapOf<String,JsonElement>("notes" to JsonPrimitive("mine")),fields(answered(typed,elsewhere,EditChoice.Mine).single()))
        assertTrue(answered(typed,elsewhere,EditChoice.Newer).isEmpty())
    }

    @Test
    fun theNameAndThePriceOfAnItemAreAskedAboutOnTheirOwn() {
        val form = edit(OrderRows(listOf(order()),listOf(item(2,"A","price" to JsonPrimitive(5)),item(3,"B"))))
        val typed = form.copy(draft=form.draft.line(id(2)) { it.typed("A2").copy(price="7") })
        val elsewhere = OrderRows(listOf(order()),listOf(item(2,"A","price" to JsonPrimitive(6)),item(3,"B2")))
        val question = asked(typed,elsewhere) as EditQuestion.Newer
        assertEquals(listOf("prices/${id(2)}"),question.conflicts.map { it.unit.name })
        assertEquals(mapOf<String,JsonElement>("name" to JsonPrimitive("A2")),fields(answered(typed,elsewhere,EditChoice.Newer).single()))
        assertEquals(setOf("name","price"),fields(answered(typed,elsewhere,EditChoice.Mine).single()).keys)
    }

    @Test
    fun anItemTakenOffOnOneSideAndChangedOnTheOtherIsAskedAbout() {
        val gone = "deletedAt" to JsonPrimitive("2026-12-18T00:00:00Z")
        val form = edit(OrderRows(listOf(order()),listOf(item(2,"A"),item(3,"B"))))
        val away = OrderRows(listOf(order()),listOf(item(2,"A"),raw("orderItems",3,gone)))
        assertEquals(listOf(id(1)),save(form.copy(draft=form.draft.copy(notes="x")),away).map { (it as RecordWrite.Edit).key.id })
        val typed = form.copy(draft=form.draft.line(id(3)) { it.typed("B2") })
        assertTrue(answered(typed,away,EditChoice.Newer).isEmpty())
        val back = (answered(typed,away,EditChoice.Mine).single() as RecordWrite.New).record
        assertEquals(id(3),back.key.id)
        assertEquals(listOf("B2",id(1)),listOf("name","orderId").map { back.data[it]!!.jsonPrimitive.content })

        val removed = form.copy(draft=form.draft.remove(id(3)))
        val changed = OrderRows(listOf(order()),listOf(item(2,"A"),item(3,"B","didNotCome" to JsonPrimitive(true))))
        assertTrue(answered(removed,changed,EditChoice.Newer).isEmpty())
        assertEquals(setOf("deletedAt"),fields(answered(removed,changed,EditChoice.Mine).single()).keys)
    }

    @Test
    fun aSellerRenamedElsewhereIsNoChangeToTheOrder() {
        val by = "sellerId" to JsonPrimitive(id(7))
        fun rows(name: String) = OrderRows(listOf(order(by)),sellers=listOf(raw("sellers",7,"name" to JsonPrimitive(name))))
        val form = edit(rows("Leaf"))
        val writes = save(form.copy(draft=form.draft.copy(notes="x")),rows("Leaf and Moss"))
        assertEquals(mapOf<String,JsonElement>("notes" to JsonPrimitive("x")),fields(writes.single()))
    }

    @Test
    fun aDayMovedElsewhereThatDoesNotFitIsAskedAbout() {
        val form = edit(OrderRows(listOf(order())))
        val typed = form.copy(draft=form.draft.copy(expectedOn="2026-12-05"))
        val elsewhere = OrderRows(listOf(order("orderedOn" to JsonPrimitive("2026-12-10"))))
        val question = asked(typed,elsewhere) as EditQuestion.Newer
        assertEquals(listOf<Any>(OrderProblem.ExpectedBeforeOrdered),question.reasons)
        assertEquals("orderedOn" to false,question.conflicts.single().let { it.unit.name to it.wasTyped })
        assertEquals(mapOf<String,JsonElement>("orderedOn" to JsonPrimitive("2026-12-01"),"expectedOn" to JsonPrimitive("2026-12-05")),
            fields(answered(typed,elsewhere,EditChoice.Mine).single()))
    }

    @Test
    fun aPriceTypedOnAPlantReachesThePlant() {
        val plant = raw("plants",17,"status" to JsonPrimitive("Active"),"createdAt" to JsonPrimitive("2026-12-01T00:00:00Z"),"nickname" to JsonPrimitive("P"),"pricePaid" to JsonPrimitive(15),
            "updatedAt" to JsonPrimitive("2026-12-02T00:00:00Z"))
        val rows = OrderRows(listOf(order()),listOf(item(2,"P","price" to JsonPrimitive(10),"plantId" to JsonPrimitive(id(17)))),listOf(plant))
        val form = edit(rows)
        assertEquals("15",form.draft.lines.single().price)
        fun typed(text: String) = save(form.copy(draft=form.draft.line(id(2)) { it.copy(price=text) }),rows)
        assertEquals("10",fields(typed("10").single { (it as RecordWrite.Edit).key.kind == "plants" })["pricePaid"].toString())
        assertEquals(JsonNull,fields(typed("").single { (it as RecordWrite.Edit).key.kind == "plants" })["pricePaid"])
        val renamed = save(form.copy(draft=form.draft.copy(notes="x")),rows)
        assertEquals(listOf("orders"),renamed.map { (it as RecordWrite.Edit).key.kind })
    }

    @Test
    fun aPlantAddedInTheFormGetsTheOrdersSellerAsItIsNow() {
        val plant = raw("plants",17,"status" to JsonPrimitive("Active"),"createdAt" to JsonPrimitive("2026-12-01T00:00:00Z"),"nickname" to JsonPrimitive("P"))
        val gone = "deletedAt" to JsonPrimitive("2026-12-10T00:00:00Z")
        val name = "name" to JsonPrimitive("Moss Cellar")
        fun added(vararg sellers: RawRecord, typed: String? = null): List<RecordWrite> {
            val rows = OrderRows(listOf(order("sellerId" to JsonPrimitive(id(7)))),plants=listOf(plant),sellers=sellers.toList())
            val form = edit(rows)
            val line = OrderLineDraft(id(30),"P",plantId=id(17),state=OrderLineIs.Plant)
            return save(form.copy(draft=form.draft.copy(seller=typed ?: form.draft.seller,lines=listOf(line))),rows)
        }
        fun given(writes: List<RecordWrite>) = fields(writes.single { it is RecordWrite.Edit && it.key.kind == "plants" })
        fun seller(n: Int, text: String) = mapOf<String,JsonElement>("sellerId" to JsonPrimitive(id(n)),"source" to JsonPrimitive(text))
        fun only(text: String) = mapOf<String,JsonElement>("source" to JsonPrimitive(text))

        assertEquals(seller(7,"Moss Cellar"),given(added(raw("sellers",7,name))))
        assertEquals(seller(8,"Moss Cellar"),given(added(raw("sellers",7,gone,"mergedIntoId" to JsonPrimitive(id(8))),raw("sellers",8,name))))
        assertEquals(only("Moss Cellar"),given(added(raw("sellers",7,name,gone))))
        assertEquals(only("Leaf"),given(added(raw("sellers",7,gone))))
        assertEquals(seller(7,"Leaf"),given(added()))

        val writes = added(raw("sellers",7,name,gone),typed="New Stall")
        val made = writes.filterIsInstance<RecordWrite.New>().single { it.record.key.kind == "sellers" }.record
        assertEquals(mapOf<String,JsonElement>("sellerId" to JsonPrimitive(made.key.id),"source" to JsonPrimitive("New Stall")),given(writes))
    }

    @Test
    fun groupedOrderPricesNeverSaveUntilTheAmbiguousInputIsCorrected() {
        val rows = OrderRows(listOf(order()), listOf(item(2, "A")))
        for ((language, typed) in listOf("da" to "1.250", "en" to "1,250")) {
            val form = OrderPageRules.form(OrderPageLoader.read(records(rows), c, CollectionRole.Editor, language),
                today, id(1), { id(90) })!!
            val priced = form.copy(draft = form.draft.copy(shipping = typed).line(id(2)) { it.copy(price = typed) })
            assertEquals(setOf("shipping", id(2)), OrderPageRules.errors(priced)
                .filter { it.problem == OrderProblem.GroupedPrice }.map { it.field }.toSet(), language)
            assertFailsWith<IllegalArgumentException> { save(priced, rows) }
            val corrected = priced.copy(draft = priced.draft.copy(shipping = "1250").line(id(2)) { it.copy(price = "1250") })
            assertEquals(listOf("1250", "1250"), save(corrected, rows).flatMap { w ->
                fields(w).filterKeys { it == "shipping" || it == "price" }.values.map { it.toString() } }, language)
        }
    }

    @Test
    fun anItemWhosePlantHasNoPriceKeepsItsOwnInTheForm() {
        val plant = raw("plants",17,"status" to JsonPrimitive("Active"),"createdAt" to JsonPrimitive("2026-12-01T00:00:00Z"),"nickname" to JsonPrimitive("P"))
        val rows = OrderRows(listOf(order()),listOf(item(2,"P","price" to JsonPrimitive(10),"plantId" to JsonPrimitive(id(17)))),listOf(plant))
        val form = edit(rows)
        assertEquals("10",form.draft.lines.single().price)
        assertFalse(form.changed)
        val noted = save(form.copy(draft=form.draft.copy(notes="x")),rows)
        assertEquals(listOf("orders"),noted.map { (it as RecordWrite.Edit).key.kind })
    }

    @Test
    fun theFormSurvivesBeingKeptAsText() {
        val form = edit(OrderRows(listOf(order()),listOf(item(2,"A"))))
        assertEquals(form,wireJson.decodeFromString<OpenOrder>(wireJson.encodeToString(OpenOrder.serializer(),form)))
    }

    @Test
    fun unpackingSkipsWhatAnotherDeviceDidAndMakesNoRoomForNothing() {
        val waiting = OrderRows(listOf(order()),listOf(item(2,"A"),item(3,"B")))
        val picked = OrderPageRules.startingChoices(read(waiting).onWay.single())
        val marked = picked[0].toggle().copy(missing=true)
        assertTrue(marked.toggle().ticked); assertFalse(marked.toggle().missing)
        assertFalse(OrderPageRules.canSave(listOf(marked.copy(missing=false))))
        fun unpack(choices: List<ParcelChoice>, rows: OrderRows, role: CollectionRole = CollectionRole.Editor) =
            OrderPageRules.unpack(id(1),choices,today,"New Room",records(rows),emptyList(),
                c.copy(newId={ kotlin.uuid.Uuid.random().toString() }),role)
        assertEquals("orderItems",(unpack(listOf(marked),waiting)!!.result.writes.single() as RecordWrite.Edit).key.kind)
        val taken = waiting.copy(items=listOf(item(2,"A","didNotCome" to JsonPrimitive(true)),item(3,"B")))
        val done = unpack(picked,taken)!!
        assertEquals(1,done.skipped); assertEquals(1,done.result.plantIds.size)
        assertEquals("places",(done.result.writes.first() as RecordWrite.New).record.key.kind)
        val late = unpack(picked.take(1),taken)!!
        assertEquals(1,late.skipped); assertTrue(late.result.writes.isEmpty())
        assertNull(unpack(picked,OrderRows()))
        assertFailsWith<IllegalArgumentException> { unpack(picked,waiting,CollectionRole.Helper) }
    }

    @Test
    fun aTidiedNameWithoutAGenusKeepsTheNameItHad() {
        val choice = ParcelChoice(id(2),"Tiny one",false,species="kerrii")
        assertEquals("Tiny one",choice.choice().name)
        assertNull(choice.copy(genus="Hoya").choice().name)
    }

    @Test
    fun plantsThatDiedAreNotOffered() {
        val plants = listOf(raw("plants",17,"status" to JsonPrimitive(0)),raw("plants",18,"status" to JsonPrimitive(78)))
        val data = read(OrderRows(plants=plants))
        assertEquals(listOf(id(17)),data.plantChoices.map { it.plant.id })
        assertTrue(data.choices(listOf(OrderLineDraft(id(3),plantId=id(17)))).isEmpty())
    }

    @Test
    fun orderPriceInputsFollowTheCurrentWebDecimalBoxWithoutThousandsOrCentRounding() {
        fun price(text: String) = app.stikling.core.stock.PurchaseNumbers.read(text)?.let { it.jsonPrimitive.content }
        assertEquals("12.5", price(" 12,500 "))
        assertEquals(JsonNull, app.stikling.core.stock.PurchaseNumbers.read(" "))
        for (bad in listOf("1e3", "abc", "9".repeat(40), "1.250,50", "1,250.50")) assertNull(price(bad), bad)
        assertEquals("1.25", price("1,25"))
        assertEquals("1.25", price("1.25"))
        for ((language, mark) in listOf("da" to ",", "en" to ".")) {
            assertEquals("1" + mark + "235", OrderPageRules.priceText("1.235", language))
            for (typed in listOf("1.250", "1,250", "12,500")) {
                val draft = OrderDraft(id(1), true, seller = "Fern", orderedOn = "2026-04-04", shipping = typed)
                assertEquals(OrderProblem.GroupedPrice, OrderPageRules.errors(open(draft).copy(language = language)).single().problem)
            }
        }
        assertEquals("79228162514264337593543950335",OrderPageAmounts.add("79228162514264337593543950334","1"))
        assertEquals("-1.34",OrderPageAmounts.add("-4.25","2.91"))
        assertEquals("0",OrderPageAmounts.add("-4.25","4.25"))
    }

    @Test
    fun aFormDistinguishesMissingTargetsFromLiveUnpackedItems() {
        val plant = raw("plants", 17, "status" to JsonPrimitive(0))
        val cutting = raw("propagations", 18)
        val rows = OrderRows(
            orders = listOf(order()),
            items = listOf(
                item(2, "Own", "plantId" to JsonPrimitive(id(17))),
                item(3, "Now", "plantId" to JsonPrimitive(id(17)), "arrivedOn" to JsonPrimitive("2026-12-03")),
                item(4, "Gone plant", "plantId" to JsonPrimitive(id(19)), "arrivedOn" to JsonPrimitive("2026-12-03")),
                item(5, "Cutting", "propagationId" to JsonPrimitive(id(18)), "arrivedOn" to JsonPrimitive("2026-12-03")),
                item(6, "Gone cutting", "propagationId" to JsonPrimitive(id(20)), "arrivedOn" to JsonPrimitive("2026-12-03")),
            ),
            plants = listOf(plant),
        )
        val form = OrderPageRules.form(read(rows, propagations = listOf(cutting)), today, id(1), { id(90) })!!
        val states = form.draft.lines.associate { it.id to it.state.name }
        assertEquals("Plant", states.getValue(id(2)))
        assertEquals("Plant", states.getValue(id(3)))
        assertEquals("MissingPlant", states.getValue(id(4)))
        assertEquals("Cutting", states.getValue(id(5)))
        assertEquals("MissingCutting", states.getValue(id(6)))
    }

    private val newOrder = OrderDraft(id(1), true, "Leaf", "2026-12-01", notes = "Typed", lines = listOf(OrderLineDraft(id(2), "Fern", price = "10")))
    private val newer = "updatedAt" to JsonPrimitive("2026-12-05T00:00:00Z")

    @Test
    fun aNewOrderSavedAgainAsksAboutWhatWasChangedElsewhereAfterTheFirstSave() {
        val made = "createdAt" to JsonPrimitive("2026-12-02T00:00:00Z")
        val rows = OrderRows(listOf(order("notes" to JsonPrimitive("Newer"), "shipping" to JsonPrimitive(5), made, newer)),
            listOf(item(2, "Newer fern", "price" to JsonPrimitive(10), made, newer), item(3, "Added elsewhere", made)))
        val form = open(newOrder)

        assertEquals(setOf("notes", "names/${id(2)}"), (asked(form, rows) as EditQuestion.Newer).conflicts.map { it.unit.name }.toSet())

        val saved = answered(form, rows, EditChoice.Mine, EditChoice.Mine)
        val order = fields(saved.single { it is RecordWrite.Edit && it.key.kind == "orders" })
        assertEquals(mapOf<String, JsonElement>("notes" to JsonPrimitive("Typed")), order)
        assertEquals(JsonPrimitive("Fern"), fields(saved.single { it is RecordWrite.Edit && it.key.kind == "orderItems" })["name"])
    }

    @Test
    fun aChangeByADeviceWithASlowClockIsDatedATickAfterTheOrderWasMadeAndIsAskedAbout() {
        val made = "createdAt" to JsonPrimitive("2026-12-02T00:00:00.0000000+00:00")
        val tick = "updatedAt" to JsonPrimitive("2026-12-02T00:00:00.0000001+00:00")
        val rows = OrderRows(listOf(order("notes" to JsonPrimitive("Newer"), made, tick)),
            listOf(item(2, "Newer fern", "price" to JsonPrimitive(10), made, tick)))

        assertEquals(setOf("notes", "names/${id(2)}"), (asked(open(newOrder), rows) as EditQuestion.Newer).conflicts.map { it.unit.name }.toSet())
    }

    @Test
    fun aNewOrderSavedAgainWithNothingChangedElsewhereIsNoQuestion() {
        val made = "updatedAt" to JsonPrimitive("2026-12-01T00:00:00Z")
        val rows = OrderRows(listOf(order(made)), listOf(item(2, "Fern", "createdAt" to JsonPrimitive("2026-12-01T00:00:00Z"), made)))
        val saved = save(open(newOrder), rows)
        assertEquals(mapOf<String, JsonElement>("notes" to JsonPrimitive("Typed")), fields(saved.single { it is RecordWrite.Edit && it.key.kind == "orders" }))
    }

    @Test
    fun anItemThatWasSavedAndThenDeletedElsewhereIsAskedAbout() {
        val gone = raw("orderItems", 2, "updatedAt" to JsonPrimitive("2026-12-05T00:00:00Z"), "deletedAt" to JsonPrimitive("2026-12-05T00:00:00Z"))
        val rows = OrderRows(listOf(order("notes" to JsonPrimitive("Typed"))), listOf(gone))
        val edited = edit(OrderRows(listOf(order("notes" to JsonPrimitive("Typed")))))
        for (form in listOf(open(newOrder), edited.copy(draft = edited.draft.copy(lines = newOrder.lines)))) {
            assertEquals(listOf("items/${id(2)}"), (asked(form, rows) as EditQuestion.Newer).conflicts.map { it.unit.name })

            val kept = (answered(form, rows, EditChoice.Mine).single { it.record("orderItems") } as RecordWrite.New).record.data
            assertEquals(listOf("Fern", id(1), null), listOf("name", "orderId", "deletedAt").map { kept[it]?.jsonPrimitive?.contentOrNull })
            assertTrue(answered(form, rows, EditChoice.Newer).none { it.record("orderItems") })
        }
    }

    private fun RecordWrite.record(kind: String) = when (this) {
        is RecordWrite.New -> record.key.kind == kind
        is RecordWrite.Edit -> key.kind == kind
    }
}

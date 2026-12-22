package app.stikling.core.stock

import app.stikling.core.goldenVectors
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class StockWritesTest {
    private val space = RecordSpace(RecordOwner.Collection,"seed collection")
    private fun JsonObject.text(name: String) = this[name]?.jsonPrimitive?.contentOrNull
    private fun JsonObject.number(name: String) = this[name]?.takeUnless { it == JsonNull }?.jsonPrimitive

    @Test
    fun everyStockActionWritesTheSameRecordsAsCore() {
        val cases = wireJson.parseToJsonElement(goldenVectors("stock-writes")).jsonObject.getValue("cases").jsonArray
        assertTrue(cases.size >= 56)
        for (case in cases.map { it.jsonObject }) {
            val name = case.text("name")!!
            val input = case.getValue("input").jsonObject
            val expected = case.getValue("expected").jsonObject
            val ids = input["newIds"]!!.jsonArray.map { it.jsonPrimitive.content }.iterator()
            val now = Instant.parse(input.text("now")!!)
            val zone = TimeZone.of(input.text("zone")!!)
            val ctx = WriteContext(space,now,zone,input.text("personId")) { ids.next() }
            val stored = input.getValue("stored").jsonObject.flatMap { (kind,rows) ->
                rows.jsonArray.map { RawRecord.read(space,kind,it.toString()) }
            }
            fun rows(kind: String) = stored.filter { it.key.kind == kind }
            fun row(kind: String,id: String) = rows(kind).firstOrNull { it.key.id == id }
            val supplyId = input.text("supplyId")!!
            val item = row("shoppingItems",input.text("itemId")!!)
            val pot = row("pots",input.text("potId")!!)
            val entry = row("supplyEntries",input.text("entryId")!!)
            val productId = input.text("productId")!!
            val source = input.text("sourceId")!!
            val opt = input["options"]!!.jsonObject
            val amount = opt.number("amount")
            val price = opt.number("price")
            val seller = opt.text("sellerId")
            val day = opt.text("day")?.let(LocalDate::parse)
            val linked = opt["linked"]!!.jsonPrimitive.boolean
            val details = PurchaseDetails(day ?: now.toLocalDateTime(zone).date,amount,price,seller,opt["raisePot"]!!.jsonPrimitive.boolean)
            val writes = try {
                val actions = StockWrites(ctx, enumValueOf(input.text("role")!!))
                when (val action = input.text("action")) {
                    "save" -> {
                        val edit = opt["edit"]!!.jsonPrimitive.boolean
                        val prior = if (edit) row("supplies",if (linked) StockWrites.productSupplyId(productId) else supplyId) else null
                        val form = SupplyForm(opt.text("text"), if (edit) prior!!.data.text("kind")?.let(StockKind::valueOf) else StockKind.Mixing,
                            if (edit) prior!!.data.text("unit")?.let(StockUnit::valueOf) else StockUnit.Pieces,
                            productId.takeIf { linked },"  from test  ",keepsMonths = opt.number("keepsMonths")?.int)
                        listOf(actions.saveSupply(form,prior,row("products",productId)))
                    }
                    "deleteSupply" -> actions.deleteSupply(supplyId,row("supplies",supplyId),rows("supplyEntries"))
                    "mark" -> listOf(actions.mark(supplyId,enumValueOf(opt.text("kind")!!),amount,price,seller))
                    "undo" -> actions.undoEntry(entry)
                    "entryBought" -> actions.updateEntryBought(entry,details)
                    "low" -> actions.runningLowForProduct(row("products",productId)!!,row("supplies",StockWrites.productSupplyId(productId)))
                    "addLine" -> actions.addLine(opt.text("text"))
                    "addPot" -> actions.addPot(pot!!,rows("shoppingItems")) { input.text("familyName")!! }
                    "tick" -> listOf(actions.tick(item!!))
                    "untick" -> listOf(actions.untick(item!!))
                    "itemBought" -> actions.updateItemBought(item!!,details,pot)
                    "deleteLine" -> actions.deleteLine(item)
                    "return" -> actions.returnTakeoff(source,rows("supplyEntries"))
                    "takeOff" -> {
                        val lines = if (opt["empty"]!!.jsonPrimitive.boolean) emptyList() else
                            listOf(JsonPrimitive(1.25),null,JsonPrimitive(0),JsonPrimitive(-2),JsonPrimitive(3)).map { SupplyTakeoff(supplyId,it) }
                        actions.takeOff(source,lines,rows("supplyEntries"),day)
                    }
                    else -> fail("Unknown stock action: " + action)
                }
            } catch (e: IllegalArgumentException) {
                assertTrue(expected["refused"]!!.jsonPrimitive.boolean,"$name: ${e.message}")
                assertTrue(expected["writes"]!!.jsonArray.isEmpty(),name)
                continue
            }
            assertFalse(expected["refused"]!!.jsonPrimitive.boolean,name)
            val wanted = expected.getValue("writes").jsonArray
            assertEquals(wanted.size,writes.size,name)
            val state = stored.associateBy { it.key }.toMutableMap()
            writes.zip(wanted).forEach { (write, target) ->
                val result = when (write) {
                    is RecordWrite.New -> write.record
                    is RecordWrite.Edit -> state.getValue(write.key).edit(write.edits)
                }
                state[result.key] = result
                val expectedRow = target.jsonObject.getValue("record").jsonObject
                assertEquals(target.jsonObject.text("kind"),result.key.kind,name)
                assertEquals(expectedRow,result.data,name)
                if (write is RecordWrite.New) assertEquals(expectedRow.keys.toList(), result.data.keys.toList(),name)
            }
            assertFalse(ids.hasNext(),name)
        }
    }

    private val id = "abcdef00-1234-4567-89ab-000000000103"
    private val at = Instant.parse("2026-12-18T07:15:42Z")
    private val actions = StockWrites(WriteContext(space,at,TimeZone.UTC,null) { id },CollectionRole.Editor)

    @Test
    fun unreadableLinksCannotSilentlyDropAStockAdjustment() {
        val e = RawRecord.read(space,"supplyEntries","""{"id":"$id","usedForId":[]}""")
        assertFailsWith<IllegalArgumentException> { actions.returnTakeoff(id,listOf(e)) }
        val s = RawRecord.read(space,"supplyEntries","""{"id":"$id","supplyId":"not a guid"}""")
        assertFailsWith<IllegalArgumentException> { actions.deleteSupply(id,null,listOf(s)) }
    }

    @Test
    fun aDifferentCollectionAndAnInvalidStampAreRejected() {
        val other = RecordSpace(RecordOwner.Collection,"other")
        val item = RawRecord.read(other,"shoppingItems","""{"id":"$id","text":"Tape"}""")
        assertFailsWith<IllegalArgumentException> { actions.tick(item) }
        val bad = RawRecord.read(space,"shoppingItems","""{"id":"$id","updatedAt":"broken","text":"Tape"}""")
        assertFailsWith<IllegalArgumentException> { actions.deleteLine(bad) }
    }

    @Test
    fun aQuotedStoredDecimalDoesNotPermitAQuotedNewPrice() {
        assertEquals("2.5", storedDecimal(JsonPrimitive("2.500")))
        assertEquals("0.0000000000000000000000000002", storedDecimal(JsonPrimitive("1.5e-28")))
        val item = RawRecord.read(space,"shoppingItems","""{"id":"$id","text":"Tape"}""")
        val details = PurchaseDetails(LocalDate(2026,12,18),JsonPrimitive(1),JsonPrimitive("2.50"),null)
        assertFailsWith<IllegalArgumentException> { actions.updateItemBought(item,details) }
        val invalidPot = RawRecord.read(space,"pots","""{"id":"$id","Owned":"three"}""")
        val line = RawRecord.read(space,"shoppingItems","""{"id":"$id","text":"Pot","PotId":"$id"}""")
        assertFailsWith<IllegalArgumentException> { actions.updateItemBought(line,details.copy(price=null,raisePot=true),invalidPot) }
    }

    @Test
    fun exactDecimalsKeepTheLastCentAndDoNotRoundUpAPot() {
        fun decimal(s: String) = Json.parseToJsonElement(s).jsonPrimitive
        assertEquals("9007199254740993.99",decimalParts(decimal("9007199254740993.99")))
        assertEquals("0.0000000000000000000000000001",decimalParts(decimal("1e-28")))
        assertFailsWith<IllegalArgumentException> { decimalParts(decimal("1e29")) }
        val item = RawRecord.read(space,"shoppingItems","""{"id":"$id","text":"Clay","potId":"$id"}""")
        val pot = RawRecord.read(space,"pots","""{"id":"$id","owned":1}""")
        val details = PurchaseDetails(LocalDate(2026,12,18),decimal("1.999999999999999999999999999"),null,null,true)
        val edits = actions.updateItemBought(item,details,pot)
        val after = pot.edit((edits.last() as RecordWrite.Edit).edits)
        assertEquals(2,after.data["owned"]!!.jsonPrimitive.int)
    }
}


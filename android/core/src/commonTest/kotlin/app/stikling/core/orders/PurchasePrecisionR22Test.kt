package app.stikling.core.orders

import app.stikling.core.edits.AskFirst
import app.stikling.core.edits.EditQuestion
import app.stikling.core.stock.PurchaseNumbers
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class PurchasePrecisionR22Test {
    private val space = RecordSpace(RecordOwner.Collection, "synthetic-order")
    private val day = LocalDate(2026, 12, 19)
    private fun id(n: Int) = "ca000000-0000-0000-0000-" + n.toString().padStart(12, '0')
    private val at = WriteContext(space, Instant.parse("2026-12-19T13:00:00Z"), TimeZone.UTC, null) { id(95) }
    private fun rows(price: String) = OrderRows(
        listOf(RawRecord.read(space, "orders", """{"id":"${id(1)}","sellerName":"Example","orderedOn":"2026-12-01","shipping":$price}""")),
        listOf(RawRecord.read(space, "orderItems", """{"id":"${id(2)}","orderId":"${id(1)}","name":"Example plant","price":$price}""")),
    )
    private fun open(rows: OrderRows, lang: String): OpenOrder {
        val page = OrderPageLoader.read(OrderRecords(rows, emptyList(), emptyList()), at, CollectionRole.Editor, lang)
        return OrderPageRules.form(page, day, id(1), { id(32) })!!
    }

    @Test fun smallDifferencesInOrderAndItemPricesStillAskAboutTheNewerValue() {
        for (lang in listOf("da", "en")) {
            val from = open(rows("1.2311"), lang)
            val typed = if (lang == "da") "1,2312" else "1.2312"
            val mine = from.copy(draft = from.draft.copy(shipping = typed).line(id(2)) { it.copy(price = typed) })
            val error = assertFailsWith<AskFirst> {
                OrderPageRules.save(mine, rows("1.2313"), at, CollectionRole.Editor)
            }
            val units = (error.question as EditQuestion.Newer).conflicts.map { it.unit.name }.toSet()
            assertEquals(setOf("shipping", "prices/" + id(2)), units)
        }
    }

    @Test fun aStoredThreeDecimalValueDoesNotBlockEditingASeparateField() {
        for (lang in listOf("da", "en")) {
            val from = open(rows("1.235"), lang)
            assertEquals(if (lang == "da") "1,235" else "1.235", from.draft.shipping)
            assertEquals(from.draft.shipping, from.draft.lines.single().price)
            val mine = from.copy(draft = from.draft.copy(notes = "Sample"))
            assertTrue(OrderPageRules.errors(mine).isEmpty())
            assertEquals(1, OrderPageRules.save(mine, rows("1.235"), at, CollectionRole.Editor)!!.size)
        }
    }

    @Test fun syntaxAndPrecisionMatchTheWebWithoutUsingFloatOrDeviceCulture() {
        assertEquals("0.0000000000000000000000000001", PurchaseNumbers.read(",0000000000000000000000000001")!!.jsonPrimitive.content)
        assertEquals(JsonNull, PurchaseNumbers.read(" "))
        assertEquals("79228162514264337593543950335", PurchaseNumbers.read("79228162514264337593543950335")!!.jsonPrimitive.content)
        for (bad in listOf("79228162514264337593543950336", "1,234.50", "1.234,50", "1e2", "+", "nan")) assertNull(PurchaseNumbers.read(bad))
        for (v in listOf("1,235", "12.000", "1,234,567")) assertTrue(PurchaseNumbers.groupedChange(v, ""))
        for (v in listOf("0,125", "1234.125", "1,2500")) assertFalse(PurchaseNumbers.groupedChange(v, ""))
    }
}

package app.stikling.core.orders

import app.stikling.core.edits.*
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.webField
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class LinkedPlantPriceTest {
    private val space = RecordSpace(RecordOwner.Collection, "sample-order")
    private fun id(n: Int) = "a0000000-0000-4000-8000-" + n.toString().padStart(12, '0')
    private val c = WriteContext(space, Instant.parse("2026-12-19T13:00:00Z"), TimeZone.UTC, null) { id(95) }
    private val day = LocalDate(2026, 12, 19)
    private val role = CollectionRole.Editor

    private fun rows(paid: String, hasItem: Boolean) = OrderRows(
        orders = listOf(RawRecord.read(space, "orders", """{"id":"${id(1)}","sellerName":"Example","orderedOn":"2026-12-01"}""")),
        items = if (!hasItem) emptyList() else listOf(RawRecord.read(space, "orderItems",
            """{"id":"${id(2)}","orderId":"${id(1)}","plantId":"${id(3)}","name":"Sample fern","price":7.5}""")),
        plants = listOf(RawRecord.read(space, "plants",
            """{"id":"${id(3)}","nickname":"Sample fern","source":"Example","PricePaid":$paid,"future":{"keep":true}}""")),
    )

    private fun draft(paid: String, existing: Boolean, hasItem: Boolean, typed: String, lang: String = "en"): OpenOrder {
        val starting = rows(paid, hasItem)
        val data = OrderPageLoader.read(OrderRecords(starting, emptyList(), emptyList()), c, role, lang)
        val opening = OrderPageRules.form(data, day, id(1).takeIf { existing }, { id(4) })!!
        val line = if (hasItem) opening.draft.lines.single() else OrderPageRules.plantLine(data.plantChoices.single(), lang, id(2))
        val form = opening.copy(draft = opening.draft.copy(seller = "Example", lines = listOf(line.copy(price = typed))))
        return Json.decodeFromString<OpenOrder>(Json.encodeToString(form))
    }

    private fun question(form: OpenOrder, rows: OrderRows) = assertIs<EditQuestion.Newer>(
        assertFailsWith<AskFirst> { OrderPageRules.save(form, rows, c, role) }.question).conflicts.single()

    private fun plantAfter(rows: OrderRows, writes: List<RecordWrite>): RawRecord =
        writes.filterIsInstance<RecordWrite.Edit>().filter { it.key == rows.plants.single().key }
            .fold(rows.plants.single()) { row, step -> row.editToSave(step.edits) }

    @Test fun changingAPickedPriceNeedsTheShownPerItemAnswerBeforeANewOrExistingOrderIsWritten() {
        for (existing in listOf(false, true)) for (lang in listOf("en", "da")) {
            val form = draft("7.5", existing, false, if (lang == "da") "12,5" else "12.5", lang)
            val latest = rows("19.75", false)
            val conflict = question(form, latest)
            assertEquals("prices/${id(2)}", conflict.unit.name)
            assertEquals(if (lang == "da") "19,75" else "19.75", conflict.newer.getValue(OrderEdits.PRICES).jsonPrimitive.content)
            for (choice in EditChoice.entries) {
                val answer = EditAnswers().pick(conflict, choice)
                val writes = OrderPageRules.save(form, latest, c, role, answer)!!
                val expected = if (choice == EditChoice.Newer) "19.75" else "12.5"
                val after = plantAfter(latest, writes)
                assertEquals(expected, after.data.webField("pricePaid")!!.jsonPrimitive.content)
                assertEquals(latest.plants.single().data["future"], after.data["future"])
                val item = writes.filterIsInstance<RecordWrite.New>().single { it.record.key.kind == "orderItems" }.record
                assertEquals(expected, item.data.webField("price")!!.jsonPrimitive.content)
                assertFailsWith<AskFirst> { OrderPageRules.save(form, rows("20", false), c, role, answer) }
            }
        }
    }

    @Test fun aFormattingOnlyEditOfAPickedPriceKeepsTheOtherDevicesClear() {
        val form = draft("7.5", false, false, "7,50", "da")
        val latest = rows("null", false)
        val writes = OrderPageRules.save(form, latest, c, role)!!
        assertFalse(writes.filterIsInstance<RecordWrite.Edit>().any { it.key.kind == "plants" })
        val item = writes.filterIsInstance<RecordWrite.New>().single { it.record.key.kind == "orderItems" }.record
        assertEquals(JsonNull, item.data.webField("price"))
    }

    @Test fun aLinkedPlantsClearIsNotHiddenByTheItemsOlderMatchingPrice() {
        val form = draft("7.5", true, true, "12")
        val latest = rows("null", true)
        val conflict = question(form, latest)
        assertEquals(JsonNull, conflict.newer.getValue(OrderEdits.PRICES))
        for (choice in EditChoice.entries) {
            val writes = OrderPageRules.save(form, latest, c, role, EditAnswers().pick(conflict, choice))!!
            assertEquals(if (choice == EditChoice.Newer) JsonNull else JsonPrimitive(12), plantAfter(latest, writes).data.webField("pricePaid"))
        }
        // Opening with an already empty plant price really does show the old item price.
        // Neither the fallback itself nor another field edited in the order is a conflict.
        val fallback = draft("null", true, true, "12")
        assertEquals(JsonPrimitive(12), plantAfter(latest, OrderPageRules.save(fallback, latest, c, role)!!).data.webField("pricePaid"))
        val note = form.copy(draft = form.opened.copy(notes = "Sample note"))
        assertFalse(OrderPageRules.save(note, latest, c, role)!!.filterIsInstance<RecordWrite.Edit>().any { it.key.kind == "plants" })
    }
}

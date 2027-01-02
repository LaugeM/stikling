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

class OrderPriceChoicesTest {
    @Test fun differentAnswersForTwoNewlyPickedPlantsReachBothMaterialisedItemPricesAfterTheOrderAlsoChanged() {
        val space = RecordSpace(RecordOwner.Collection, "synthetic-orders")
        fun id(n: Int) = "d0000000-0000-4000-8000-" + n.toString().padStart(12, '0')
        val now = WriteContext(space, Instant.parse("2026-11-12T10:00:00Z"), TimeZone.UTC, null) { id(99) }
        val role = CollectionRole.Editor
        fun order(note: String) = RawRecord.read(space, "orders",
            """{"id":"${id(1)}","sellerName":"Sample","orderedOn":"2026-11-01","notes":"$note"}""")
        fun plant(n: Int, price: String) = RawRecord.read(space, "plants",
            """{"id":"${id(n)}","nickname":"Sample $n","pricePaid":$price,"extra":"keep"}""")
        val before = OrderRows(orders = listOf(order("Before")), plants = listOf(plant(10, "3.5"), plant(11, "4.5")))
        val read = OrderPageLoader.read(OrderRecords(before, emptyList(), emptyList()), now, role, "da")
        val opened = checkNotNull(OrderPageRules.form(read, LocalDate(2026,11,12), id(1), { id(99) }))
        fun selected(n: Int, row: Int, text: String) =
            OrderPageRules.plantLine(read.plantChoices.single { it.plant.id == id(n) }, "da", id(row)).copy(price = text)
        val form = opened.copy(draft = opened.draft.copy(lines = listOf(selected(10, 2, "7,5"), selected(11, 3, "8,5"))))
        val latest = OrderRows(orders = listOf(order("Remote note")), plants = listOf(plant(10, "5.25"), plant(11, "6.75")))
        val questions = assertIs<EditQuestion.Newer>(
            assertFailsWith<AskFirst> { OrderPageRules.save(form, latest, now, role) }.question).conflicts
        assertEquals(setOf("prices/${id(2)}", "prices/${id(3)}"), questions.map { it.unit.name }.toSet())
        val answers = questions.fold(EditAnswers()) { a, q ->
            a.pick(q, if (q.unit.name == "prices/${id(2)}") EditChoice.Newer else EditChoice.Mine)
        }
        val writes = checkNotNull(OrderPageRules.save(form, latest, now, role, answers))
        val items = writes.filterIsInstance<RecordWrite.New>().map { it.record }.filter { it.key.kind == "orderItems" }
        assertEquals(mapOf(id(2) to "5.25", id(3) to "8.5"), items.associate { it.key.id to it.data.webField("price")!!.jsonPrimitive.content })
        fun saved(row: RawRecord) = writes.filterIsInstance<RecordWrite.Edit>().filter { it.key == row.key }
            .fold(row) { previous, change -> previous.editToSave(change.edits) }
        assertEquals("Remote note", saved(latest.orders.single()).data.webField("notes")!!.jsonPrimitive.content)
        assertEquals(listOf("5.25", "8.5"), latest.plants.map { saved(it).data.webField("pricePaid")!!.jsonPrimitive.content })
        assertTrue(latest.plants.all { saved(it).data.webField("extra") == JsonPrimitive("keep") })
    }
}

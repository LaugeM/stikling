package app.stikling.core.orders

import app.stikling.core.goldenVectors
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class OrderReviewTest {
    @Test
    fun mixedCaseKeysAndStringPricesFollowTheOrderService() {
        val vectors = wireJson.parseToJsonElement(goldenVectors("order-review")).jsonObject.getValue("cases").jsonArray
        val space = RecordSpace(RecordOwner.Collection, "review")
        val ctx = WriteContext(space, Instant.parse("2026-12-18T07:15:42Z"), TimeZone.UTC, null) { error("No new IDs.") }
        for (vector in vectors) {
            val name = vector.jsonObject.getValue("name").jsonPrimitive.content
            val i = vector.jsonObject.getValue("input").jsonObject
            val exp = vector.jsonObject.getValue("expected").jsonObject
            fun id(k: String) = i.getValue(k).jsonPrimitive.content
            val order = RawRecord.read(space, "orders", i.getValue("order").toString())
            val item = RawRecord.read(space, "orderItems", i.getValue("item").toString())
            val rows = OrderRows(listOf(order), listOf(item))
            fun writes() = when (id("action")) {
                "delete" -> OrderWrites.delete(id("orderId"), rows, ctx, CollectionRole.Editor)
                "remove" -> OrderWrites.save(buildJsonObject { put("id", order.key.id) }, emptyList(),
                    setOf(id("removedId")), rows, rows, ctx, CollectionRole.Editor)
                else -> OrderWrites.setDidNotCome(id("itemId"), true, rows, ctx, CollectionRole.Editor)
            }
            if (exp.getValue("refused").jsonPrimitive.boolean) {
                assertFailsWith<IllegalArgumentException>(name) { writes() }
                continue
            }
            val edits = writes().map { it as RecordWrite.Edit }
            val changedItem = edits.filter { it.key == item.key }.fold(item) { r, w -> r.edit(w.edits) }
            val changedOrder = edits.filter { it.key == order.key }.fold(order) { r, w -> r.edit(w.edits) }
            assertEquals(exp.getValue("itemDeleted").jsonPrimitive.boolean, changedItem.data["deletedAt"] != null, name)
            assertEquals(exp.getValue("orderDeleted").jsonPrimitive.boolean, changedOrder.data["deletedAt"] != null, name)
            assertEquals(exp.getValue("missing").jsonPrimitive.boolean, changedItem.data["didNotCome"] == JsonPrimitive(true), name)
            for ((k, v) in item.data) assertEquals(v, changedItem.data[k], "$name: preserve $k.")
            assertFalse("orderId" in changedItem.data || "price" in changedItem.data, name)
            val typed = exp["typed"]
            if (typed != null && typed != JsonNull) {
                val form = buildJsonObject { put("id", order.key.id) }
                val line = buildJsonObject { put("id", item.key.id); put("price", typed) }
                val save = OrderWrites.save(form, listOf(line), emptySet(), rows, rows, ctx, CollectionRole.Editor)
                val updated = save.filterIsInstance<RecordWrite.Edit>().single { it.key == item.key }
                assertEquals(item.data["pRiCe"], item.edit(updated.edits).data["pRiCe"],
                    "$name: the C# decimal equals the original text and does not rewrite it.")
            }
        }
    }
}

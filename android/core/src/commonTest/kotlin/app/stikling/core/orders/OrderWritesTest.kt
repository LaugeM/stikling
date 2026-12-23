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

class OrderWritesTest {
    private val space = RecordSpace(RecordOwner.Collection, "synthetic")
    private val id = "abcdef00-1234-4567-89ab-000000000101"

    @Test
    fun actionsWriteTheSameRecordsAsCore() {
        val cases = wireJson.parseToJsonElement(goldenVectors("order-writes")).jsonObject.getValue("cases").jsonArray
        assertTrue(cases.size >= 37)
        for (case in cases.map { it.jsonObject }) {
            val name = case.getValue("name").jsonPrimitive.content
            val i = case.getValue("input").jsonObject
            val expected = case.getValue("expected").jsonObject
            fun text(key: String) = i.getValue(key).jsonPrimitive.content
            fun list(row: JsonObject, key: String) = (row[key] as? JsonArray).orEmpty()
            fun data(kind: String) = list(i.getValue("stored").jsonObject, kind).map { RawRecord.read(space, kind, it.toString()) }
            val rows = OrderRows(data("orders"), data("orderItems"), data("plants"), data("wishes"), data("sellers"))
            fun opened(kind: String) = list(i.getValue("opened").jsonObject, kind).map { RawRecord.read(space, kind, it.toString()) }
            var allocated = 0
            val ctx = WriteContext(space, Instant.parse(text("now")), TimeZone.UTC, text("personId")) { allocated++; text("newId") }
            val role = CollectionRole.valueOf(text("role"))
            fun run(): OrderLink = when (text("action")) {
                "save" -> OrderLink(null, OrderWrites.save(i.getValue("form").jsonObject,
                    list(i, "lines").map { it.jsonObject }, list(i, "removed").map { it.jsonPrimitive.content }.toSet(), rows,
                    OrderRows(opened("orders"), opened("orderItems")), ctx, role))
                "setDidNotCome" -> OrderLink(null, OrderWrites.setDidNotCome(text("itemId"), i.getValue("didNotCome").jsonPrimitive.boolean, rows, ctx, role))
                "delete" -> OrderLink(null, OrderWrites.delete(text("orderId"), rows, ctx, role))
                "addPlant" -> OrderWrites.addPlant(text("orderId"), text("plantId"), rows, ctx, role)
                "addWish" -> OrderWrites.addWish(text("orderId"), text("wishId"), rows, ctx, role)
                else -> fail(name)
            }
            if (expected.getValue("refused").jsonPrimitive.boolean) {
                assertFailsWith<IllegalArgumentException>(name) { run() }
                assertEquals(0, allocated, name)
                continue
            }
            val (itemId, writes) = run()
            assertEquals(expected["result"]?.jsonPrimitive?.contentOrNull, itemId, name)
            val actualRows = (rows.orders + rows.items + rows.plants + rows.wishes + rows.sellers).associateBy { it.key }.toMutableMap()
            val expectedWrites = expected.getValue("writes").jsonArray
            assertEquals(expectedWrites.size, writes.size, name)
            writes.forEachIndexed { index, write ->
                val row = when (write) {
                    is RecordWrite.New -> write.record
                    is RecordWrite.Edit -> actualRows.getValue(write.key).edit(write.edits)
                }
                actualRows[row.key] = row
                val exp = expectedWrites[index].jsonObject
                assertEquals(exp.getValue("kind").jsonPrimitive.content, row.key.kind, name)
                assertEquals(exp.getValue("record"), row.data, name)
                if (write is RecordWrite.New) assertEquals(exp.getValue("record").jsonObject.keys.toList(), row.data.keys.toList(), name)
            }
        }
    }

    @Test
    fun aDeletedOrderComesBackOnlyFromTheCopyTheFormOpenedAndPastItsDeletion() {
        val gone = "2026-01-01T10:03:00Z"
        val stored = OrderRows(listOf(RawRecord.read(space, "orders", """{"id":"$id","updatedAt":"$gone","deletedAt":"$gone"}""")))
        val opened = OrderRows(listOf(RawRecord.read(space, "orders", """{"id":"$id","sellerName":"Leaf","orderedOn":"2025-12-30","notes":"Two boxes"}""")))
        val ctx = WriteContext(space, Instant.parse("2026-01-01T10:00:00Z"), TimeZone.UTC, null) { error("No ID is needed.") }
        val form = buildJsonObject { put("id", id); put("notes", "One box") }
        fun save(before: OrderRows) = OrderWrites.save(form, emptyList(), emptySet(), stored, before, ctx, CollectionRole.Editor)
        assertFailsWith<IllegalArgumentException> { save(OrderRows()) }
        assertFailsWith<IllegalArgumentException> { save(stored) }
        val row = stored.orders.single().edit((save(opened).single() as RecordWrite.Edit).edits).data
        assertEquals(listOf("Leaf", "2025-12-30", "One box"), listOf("sellerName", "orderedOn", "notes").map { row.getValue(it).jsonPrimitive.content })
        assertTrue(Instant.parse(row.getValue("updatedAt").jsonPrimitive.content) > Instant.parse(gone))
    }

    @Test
    fun anOrderWithoutItsDayIsRefused() {
        val ctx = WriteContext(space, Instant.parse("2026-01-01T10:00:00Z"), TimeZone.UTC, null) { error("No ID is needed.") }
        val form = buildJsonObject { put("id", id); put("sellerName", "Leaf") }
        assertFailsWith<IllegalArgumentException> {
            OrderWrites.save(form, emptyList(), emptySet(), OrderRows(), OrderRows(), ctx, CollectionRole.Editor)
        }
    }

    @Test
    fun unreadableOrderLinksAreNotSkippedWhenDeletingAnOrder() {
        val row = RawRecord.read(space, "orderItems", """{"id":"$id","orderId":22}""")
        val ctx = WriteContext(space, Instant.parse("2026-01-01T10:00:00Z"), TimeZone.UTC, null) { error("No ID is needed.") }
        assertFailsWith<IllegalArgumentException> { OrderWrites.delete(id, OrderRows(items = listOf(row)), ctx, CollectionRole.Editor) }
    }

    @Test
    fun rowsFromAnotherCollectionCannotBeUsed() {
        val other = RecordSpace(RecordOwner.Collection, "other")
        val row = RawRecord.read(other, "orders", """{"id":"$id"}""")
        val ctx = WriteContext(space, Instant.parse("2026-01-01T10:00:00Z"), TimeZone.UTC, null) { error("No ID is needed.") }
        assertFailsWith<IllegalArgumentException> { OrderWrites.delete(id, OrderRows(orders = listOf(row)), ctx, CollectionRole.Editor) }
    }
}

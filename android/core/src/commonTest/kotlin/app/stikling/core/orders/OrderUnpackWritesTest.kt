package app.stikling.core.orders

import app.stikling.core.goldenVectors
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import app.stikling.core.today.*
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlin.uuid.Uuid

class OrderUnpackWritesTest {
    private val space = RecordSpace(RecordOwner.Collection, "synthetic")

    @Test
    fun selectedItemsAndTheirRelatedRecordsMatchTheRealServices() {
        val cases = wireJson.parseToJsonElement(goldenVectors("order-unpacking")).jsonObject.getValue("cases").jsonArray
        assertTrue(cases.size >= 40)
        for (case in cases.map { it.jsonObject }) {
            val name = case.getValue("name").jsonPrimitive.content
            val i = case.getValue("input").jsonObject
            val exp = case.getValue("expected").jsonObject
            fun JsonObject.s(k: String) = this[k]?.jsonPrimitive?.contentOrNull
            fun data(kind: String) = i.getValue("stored").jsonObject.getValue(kind).jsonArray.map { RawRecord.read(space, kind, it.toString()) }
            val orders = OrderRows(data("orders"), data("orderItems"), data("plants"), data("wishes"), data("sellers"))
            val cuttings = data("propagations"); val photos = data("photos")
            val choices = i.getValue("choices").jsonArray.map { x -> x.jsonObject.let { o ->
                UnpackChoice(o.s("itemId")!!, UnpackAs.valueOf(o.s("unpackAs")!!), o.s("rating"),
                    o.getValue("problems").jsonArray.map { it.jsonPrimitive.content }, o.s("arrivalNote"),
                    o.s("genus"), o.s("species"), o.s("cultivar"), o.s("name"))
            } }
            val ids = i.getValue("ids").jsonArray.iterator()
            val ctx = WriteContext(space, Instant.parse(i.s("now")!!), TimeZone.of("+01:00"), i.s("personId")) { ids.next().jsonPrimitive.content }
            fun unpack() = OrderUnpackWrites.unpack(i.s("orderId")!!, LocalDate.parse(i.s("arrivedOn")!!), i.s("placeId"), choices,
                orders, cuttings, photos, ctx, CollectionRole.valueOf(i.s("role")!!))
            if (exp.getValue("refused").jsonPrimitive.boolean) {
                assertFailsWith<IllegalArgumentException>(name) { unpack() }
                continue
            }
            val out = unpack()
            val idsOut = exp.getValue("result").jsonObject
            assertEquals(idsOut.getValue("plantIds").jsonArray.map { it.jsonPrimitive.content }, out.plantIds, name)
            assertEquals(idsOut.getValue("propagationIds").jsonArray.map { it.jsonPrimitive.content }, out.propagationIds, name)
            val state = (orders.orders + orders.items + orders.sellers + orders.plants + orders.wishes + cuttings + photos).associateBy { it.key }.toMutableMap()
            val writes = out.writes.map { write ->
                val row = when(write) { is RecordWrite.New -> write.record; is RecordWrite.Edit -> state.getValue(write.key).edit(write.edits) }
                state[row.key] = row
                row to (write is RecordWrite.New)
            }.groupBy { it.first.key.kind }
            var count = 0
            for ((kind, list) in exp.getValue("writes").jsonObject) {
                val expected = list.jsonArray; count += expected.size
                val actual = writes[kind].orEmpty()
                assertEquals(expected.size, actual.size, "$name $kind")
                expected.zip(actual).forEach { (w, pair) ->
                    val (row, isNew) = pair
                    for (field in w.jsonObject.keys + row.data.keys)
                        assertEquals(w.jsonObject[field], row.data[field], "$name $kind.$field")
                    if (isNew) assertEquals(w.jsonObject.keys.toList(), row.data.keys.toList(), "$name $kind field order")
                }
            }
            assertEquals(count, out.writes.size, name)
        }
    }

    @Test
    fun aLocalRetryLeavesAnExistingOrderLinkAloneAndReturnsNoWrites() {
        val id = "bbbbbbbb-1111-2222-3333-444444444444"
        val item = "cccccccc-1111-2222-3333-444444444444"
        val target = "dddddddd-1111-2222-3333-444444444444"
        val now = Instant.parse("2026-03-17T17:00:00Z")
        val ctx = WriteContext(space, now, TimeZone.UTC, null) { error("A retry does not need an ID.") }
        val order = RawRecord.read(space, "orders", """{"id":"$id"}""")
        val line = RawRecord.read(space, "orderItems", """{"id":"$item","OrderId":"${id.uppercase()}","PlantId":"$target","future":1}""")
        val result = OrderUnpackWrites.unpack(id.uppercase(), LocalDate.parse("2026-03-17"), null, listOf(UnpackChoice(item, UnpackAs.Plant)),
            OrderRows(orders=listOf(order),items=listOf(line)), emptyList(), emptyList(), ctx, CollectionRole.Editor)
        assertTrue(result.writes.isEmpty())
    }

    @Test
    fun unreadablePricesAndCrossCollectionInputAreRefusedInsteadOfPartiallyApplied() {
        val id = "bbbbbbbb-1111-2222-3333-444444444444"
        val item = "cccccccc-1111-2222-3333-444444444444"
        val ctx = WriteContext(space, Instant.parse("2026-03-17T17:00:00Z"), TimeZone.UTC, null) { error("No history ID is needed.") }
        val order = RawRecord.read(space, "orders", """{"id":"$id"}""")
        val wire = """{"id":"$item","orderId":"$id","name":"Example","price":{"bad":1}}"""
        for (collection in listOf(space, RecordSpace(RecordOwner.Collection, "other"))) {
            assertFailsWith<IllegalArgumentException> {
                OrderUnpackWrites.unpack(id, LocalDate.parse("2026-03-17"), null, listOf(UnpackChoice(item, UnpackAs.Plant)),
                    OrderRows(orders=listOf(order), items=listOf(RawRecord.read(collection, "orderItems", wire))),
                    emptyList(), emptyList(), ctx, CollectionRole.Editor)
            }
        }
    }

    @Test
    fun aDeletedPlantIsWrittenPastItsOwnTimestamp() = deletedTargetIsWrittenForward(true)

    @Test
    fun aDeletedCuttingIsWrittenPastItsOwnTimestamp() = deletedTargetIsWrittenForward(false)

    @Test
    fun unpackingBySellerNameChoosesThePersonSellerOverAnInferredOne() {
        val orderId = "bbbbbbbb-1111-2222-3333-444444444444"
        val itemId = "cccccccc-1111-2222-3333-444444444444"
        val inferredId = "dddddddd-1111-2222-3333-444444444444"
        val personId = "eeeeeeee-1111-2222-3333-444444444444"
        val now = Instant.parse("2026-03-17T17:00:00Z")
        val ctx = WriteContext(space, now, TimeZone.UTC, null) { "ffffffff-1111-2222-3333-444444444444" }
        val order = RawRecord.read(space, "orders",
            """{"id":"$orderId","sellerName":"Oak","orderedOn":"2026-03-17","createdAt":"2026-03-17T16:00:00Z"}""")
        val item = RawRecord.read(space, "orderItems",
            """{"id":"$itemId","orderId":"$orderId","name":"Fern","genus":"Ficus","price":null}""")
        val inferred = RawRecord.read(space, "sellers",
            """{"id":"$inferredId","name":"Oak","createdAt":"1970-01-01T00:00:00Z","updatedAt":"2026-03-17T17:00:00Z"}""")
        val person = RawRecord.read(space, "sellers",
            """{"id":"$personId","name":"Oak","createdAt":"1970-01-02T00:00:00Z","updatedAt":"2026-03-17T17:00:00Z"}""")

        val result = OrderUnpackWrites.unpack(orderId, LocalDate.parse("2026-03-17"), null,
            listOf(UnpackChoice(itemId)), OrderRows(orders = listOf(order), items = listOf(item), sellers = listOf(inferred, person)),
            emptyList(), emptyList(), ctx, CollectionRole.Editor)

        val made = result.writes.filterIsInstance<RecordWrite.New>().single { it.record.key.kind == "plants" }
        assertEquals(personId, made.record.data["sellerId"]?.jsonPrimitive?.content)
    }

    private fun deletedTargetIsWrittenForward(plant: Boolean) {
        val orderId = "bbbbbbbb-1111-2222-3333-444444444444"
        val itemId = "cccccccc-1111-2222-3333-444444444444"
        val now = Instant.parse("2026-03-17T17:00:00Z")
        val ctx = WriteContext(space, now, TimeZone.UTC, null) { Uuid.random().toString() }
        val order = RawRecord.read(space, "orders", """{"id":"$orderId","sellerName":"Leaf","orderedOn":"2026-03-17","createdAt":"2026-03-17T16:00:00Z","updatedAt":"2026-03-17T16:00:00Z"}""")
        val item = RawRecord.read(space, "orderItems", """{"id":"$itemId","orderId":"$orderId","name":"Fern","createdAt":"2026-03-17T16:00:00Z","updatedAt":"2026-03-17T16:00:00Z"}""")
        val rows = OrderRows(orders = listOf(order), items = listOf(item))
        val choice = UnpackChoice(itemId, if (plant) UnpackAs.Plant else UnpackAs.Cutting)
        fun unpack(rows: OrderRows, propagations: List<RawRecord> = emptyList()) =
            OrderUnpackWrites.unpack(orderId, LocalDate.parse("2026-03-17"), null, listOf(choice), rows,
                propagations, emptyList(), ctx, CollectionRole.Editor)

        val first = unpack(rows)
        val target = if (plant) first.plantIds.single() else first.propagationIds.single()
        val kind = if (plant) "plants" else "propagations"
        val ahead = now + 2.minutes
        val deleted = RawRecord.read(space, kind, """{"id":"$target","createdAt":"2026-03-17T16:00:00Z","updatedAt":"$ahead","deletedAt":"$ahead"}""")
        val result = if (plant) unpack(rows.copy(plants = listOf(deleted))) else unpack(rows, listOf(deleted))
        val edit = result.writes.filterIsInstance<RecordWrite.Edit>().single { it.key == deleted.key }
        val updated = edit.edits.filterIsInstance<JsonEdit.Set>().single {
            (it.path.single() as JsonStep.Field).name.equals("updatedAt", ignoreCase = true)
        }.value.jsonPrimitive.content
        assertTrue(Instant.parse(updated) > ahead)
    }
}

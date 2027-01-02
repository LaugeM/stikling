package app.stikling.core.orders

import app.stikling.core.stock.PurchaseNumbers

import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditBase
import app.stikling.core.edits.EditShape
import app.stikling.core.edits.changedSinceMade
import app.stikling.core.edits.same
import app.stikling.core.measurements.live
import app.stikling.core.measurements.text
import app.stikling.core.model.DotNetText
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.webField
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.WriteContext
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Puts an order's form together with the order as it is stored now, when another device changed it while the form was open.
 * The seller, each day, the shipping, the note, and the name and the price of each item are chosen one by one. An item that
 * one side took off and the other changed is chosen whole.
 */
object OrderEdits {
    /** The fields of a question that have an entry for each item. [ITEMS] is about whether the item is on the order at all. */
    const val NAMES = "names"
    const val PRICES = "prices"
    const val ITEMS = "items"

    private val shape = EditShape(keyed = setOf(NAMES, PRICES, ITEMS))

    /** [form] as if it had been opened from [rows], and the records in [back] are deleted ones that the save brings back. */
    internal class Onto(val form: OpenOrder, val rows: OrderRows, val back: List<EditBase>)

    internal fun onto(form: OpenOrder, rows: OrderRows, c: WriteContext, role: CollectionRole, answers: EditAnswers): Onto {
        val draft = form.draft
        // A new order that is stored already goes on as an edit of that one
        val before = if (draft.isNew) OrderRows(rows.orders.filter { it.key.id == draft.id }) else form.rows(c)
        val opened = before.orders.single()
        val order = EditBase.of(rows.orders.firstOrNull { it.key == opened.key }, opened, answers, c)
        val back = mutableListOf<EditBase>()
        var now = rows

        // An item someone took off comes back from the copy the form read, like the order itself
        fun bringBack(ids: Collection<String>) {
            val read = before.items.filter { it.key.id in ids }
            val typed = draft.lines.filter { line -> line.id in ids && read.none { it.key.id == line.id } }
                .mapNotNull { line -> now.items.firstOrNull { it.key.id == line.id }?.let { typedItem(line, form, it, c) } }
            val items = (read + typed).map { item ->
                EditBase.of(now.items.firstOrNull { it.key == item.key }, item, answers.copy(bringBack = true), c)
            }.filter { it.comesBack }
            back += items
            now = now.copy(items = now.items.with(items.map { it.row }))
        }
        if (order.comesBack) {
            back += order
            now = now.copy(orders = now.orders.with(listOf(order.row)))
            // The items were deleted with it
            bringBack((form.opened.lines + draft.lines).map { it.id }.distinct() - draft.removed.toSet())
        }

        val openingLines = form.opened.lines.associateBy { it.id }
        fun stored(): OrderDraft {
            val read = checkNotNull(OrderPageRules.form(
                OrderPageLoader.read(OrderRecords(now, emptyList(), emptyList()), c, role, form.language), c.now.toLocalDateTime(c.zone).date, draft.id, c.newId)).opened
            // The order item can still have yesterday's price after the plant's price was cleared.
            // Compare that clearing, not the field's display fallback. An old saved draft lacks the
            // separate opening price: asking in this ambiguous case is safer than silently writing.
            return read.copy(lines = read.lines.map { line ->
                val old = openingLines[line.id]
                if (line.plantPriceAtOpen == "" && old != null && old.plantId == line.plantId &&
                    (old.plantPriceAtOpen ?: old.priceWas).isNotEmpty()) line.copy(price = "", priceWas = "") else line
            })
        }
        var newer = stored()
        // Another name on the same seller isn't a change to the order
        val sameSeller = listOf("sellerId", "sellerName").all { key -> sameText(opened.data.text(key), order.row.data.text(key)) }
        val start = if (sameSeller) form.opened.copy(seller = newer.seller) else form.opened
        val (opening, mine) = if (draft.isNew) savedBefore(form, newer, now)
            else start to draft.copy(seller = if (tidySeller(draft.seller) == tidySeller(form.opened.seller)) start.seller else draft.seller)
        // An item that an earlier save of this form made, and that was taken off somewhere else since
        val lost = draft.lines.filter { line -> listOf(form.opened, newer).all { it.lines.none { known -> known.id == line.id } } &&
            now.items.any { it.key.id == line.id && !it.live(c) } }
        val from = opening.copy(lines = opening.lines + lost.map { it.copy(name = UNKNOWN) })

        val merged = Merging(form.language, from, mine, newer)
        if (merged.unchanged && !draft.isNew) return Onto(form, now, back)
        val values = shape.merge(merged.json(from), merged.json(mine), merged.json(newer), answers) { values ->
            OrderPageRules.errors(form.copy(opened = newer, draft = merged.draft(values, newer))).map { it.problem }.distinct()
        }
        val returning = merged.returning(values)
        if (returning.isNotEmpty()) {
            bringBack(returning)
            newer = stored()
        }
        return Onto(form.copy(opened = newer, draft = merged.draft(values, newer)), now, back)
    }

    /** Stands for a text nobody knows, which is like nothing that can be typed. */
    private const val UNKNOWN = "\u0000"

    /**
     * The form for a new order as an edit of [newer], which an earlier save of it made: what it started from, and what is
     * typed. In a record that was changed after it was made, nothing says whether what differs is typed since or changed
     * somewhere else, so it starts from a value that is neither and is asked about. What was left as a new form has it is no
     * choice the person made.
     */
    private fun savedBefore(form: OpenOrder, newer: OrderDraft, rows: OrderRows): Pair<OrderDraft, OrderDraft> {
        val blank = form.opened
        val typed = form.draft
        // No price can be typed below zero
        val unknownPrice = OrderPageRules.priceText("-0.01", form.language)
        fun changed(kind: List<RawRecord>, id: String) = kind.first { it.key.id == id }.data.changedSinceMade()

        val lines = newer.lines.associateBy { it.id }
        val opening = newer.copy(lines = newer.lines.mapNotNull { line ->
            val my = typed.lines.firstOrNull { it.id == line.id }
            when {
                // One added somewhere else is no question
                my == null && line.id !in typed.removed -> null
                !changed(rows.items, line.id) -> line
                my == null -> line.copy(name = UNKNOWN)
                else -> line.copy(name = UNKNOWN, price = if (my.price == my.priceWas) line.price else unknownPrice)
            }
        })
        val mine = typed.copy(lines = typed.lines.map { my ->
            val line = lines[my.id]
            if (line == null || my.price != my.priceWas || my.plantId == null && !changed(rows.items, my.id)) my else my.copy(price = line.price)
        })
        if (!changed(rows.orders, typed.id)) return opening to mine
        val (seller, ordered, expected) = Triple(typed.seller == blank.seller, typed.orderedOn == blank.orderedOn, typed.expectedOn == blank.expectedOn)
        val (shipping, notes) = (typed.shipping == blank.shipping) to (typed.notes == blank.notes)
        return opening.copy(
            seller = if (seller) newer.seller else UNKNOWN, orderedOn = if (ordered) newer.orderedOn else UNKNOWN,
            expectedOn = if (expected) newer.expectedOn else UNKNOWN, shipping = if (shipping) newer.shipping else unknownPrice,
            notes = if (notes) newer.notes else UNKNOWN,
        ) to mine.copy(
            seller = if (seller) newer.seller else typed.seller, orderedOn = if (ordered) newer.orderedOn else typed.orderedOn,
            expectedOn = if (expected) newer.expectedOn else typed.expectedOn, shipping = if (shipping) newer.shipping else typed.shipping,
            notes = if (notes) newer.notes else typed.notes,
        )
    }

    /** A typed item as the record it was saved as before it was deleted, with the dates of the copy that is left in [gone]. */
    private fun typedItem(line: OrderLineDraft, form: OpenOrder, gone: RawRecord, c: WriteContext) = RawRecord.read(c.space, "orderItems", buildJsonObject {
        put("id", line.id)
        put("orderId", form.draft.id)
        put("name", line.name.ifEmpty { null }); put("genus", line.genus); put("species", line.species); put("cultivar", line.cultivar)
        put("price", PurchaseNumbers.read(line.price) ?: JsonNull)
        put("wishId", line.wishId)
        put("plantId", line.plantId)
        put("propagationId", JsonNull); put("arrivedOn", JsonNull); put("didNotCome", false)
        for (date in listOf("createdAt", "updatedAt")) gone.data.webField(date)?.let { put(date, it) }
        put("deletedAt", JsonNull)
    }.toString())

    private fun sameText(a: String?, b: String?) = same(JsonPrimitive(a), JsonPrimitive(b))

    private fun List<RawRecord>.with(changed: List<RawRecord>): List<RawRecord> {
        val keys = changed.map { it.key }.toSet()
        return filterNot { it.key in keys } + changed
    }

    private class Merging(private val language: String, private val opened: OrderDraft, private val mine: OrderDraft, private val newer: OrderDraft) {
        private val wasIds = opened.lines.map { it.id }.toSet()
        private val mineIds = mine.lines.map { it.id }.toSet()
        private val newerIds = newer.lines.map { it.id }.toSet()
        private val both = mineIds intersect newerIds
        // One that only one side has was taken off by the other, or else it was added, and an added one is no question
        private val oneSided = wasIds intersect ((mineIds union newerIds) - both)

        val unchanged = head(opened) == head(newer) && opened.lines.map(::whole).toSet() == newer.lines.map(::whole).toSet()

        fun json(draft: OrderDraft) = JsonObject(head(draft) + mapOf(
            NAMES to entries(draft, both, ::names),
            PRICES to JsonObject(draft.lines.filter { it.id in both }.associate { it.id to price(it.price) }),
            ITEMS to entries(draft, oneSided, ::whole),
        ))

        /** The items that were taken off somewhere else and are kept all the same. */
        fun returning(values: JsonObject) = (oneSided - newerIds).filter { it in kept(values) }

        /** What the form would hold if it had been opened from [onto] and the same had been typed. */
        fun draft(values: JsonObject, onto: OrderDraft): OrderDraft {
            val head = head(onto)
            fun isNewer(field: String) = same(values[field], head[field])
            val kept = kept(values)
            val gone = mine.removed.filter { id -> onto.lines.any { it.id == id } && id !in kept }
            val typed = mine.lines.associateBy { it.id }
            val lines = onto.lines.filter { it.id !in gone }.map { line ->
                val my = typed[line.id] ?: return@map line
                val names = names(line)
                val price = price(line.price)
                val named = if (same(entry(values, NAMES, line.id) ?: names(my), names)) line
                    else line.copy(name = my.name, genus = my.genus, species = my.species, cultivar = my.cultivar)
                if (same(entry(values, PRICES, line.id) ?: price(my.price), price)) named else named.copy(price = my.price)
            }
            val added = mine.lines.filter { line -> onto.lines.none { it.id == line.id } && (line.id !in wasIds || line.id in kept) }
            return OrderDraft(
                onto.id, false,
                seller = if (isNewer("seller")) onto.seller else mine.seller,
                orderedOn = if (isNewer("orderedOn")) onto.orderedOn else mine.orderedOn,
                expectedOn = if (isNewer("expectedOn")) onto.expectedOn else mine.expectedOn,
                shipping = if (isNewer("shipping")) onto.shipping else mine.shipping,
                notes = if (isNewer("notes")) onto.notes else mine.notes,
                lines = lines + added, removed = gone,
            )
        }

        private fun kept(values: JsonObject) = (values[ITEMS] as? JsonObject)?.keys.orEmpty()
        private fun entry(values: JsonObject, field: String, id: String) = (values[field] as? JsonObject)?.get(id)
        private fun entries(draft: OrderDraft, ids: Set<String>, of: (OrderLineDraft) -> JsonObject) =
            JsonObject(draft.lines.filter { it.id in ids }.associate { it.id to of(it) })

        private fun head(draft: OrderDraft) = buildJsonObject {
            put("seller", sellerName(draft.seller))
            put("orderedOn", draft.orderedOn)
            put("expectedOn", draft.expectedOn)
            put("shipping", price(draft.shipping))
            put("notes", draft.notes)
        }

        // Sellers are found by name whatever the case, so the same name in another case is the same seller
        private fun sellerName(typed: String): String? {
            val name = tidySeller(typed) ?: return null
            return tidySeller(newer.seller)?.takeIf { DotNetText.ignoreCaseKey(it) == DotNetText.ignoreCaseKey(name) } ?: name
        }

        private fun names(line: OrderLineDraft) = buildJsonObject {
            put("name", line.name); put("genus", line.genus); put("species", line.species); put("cultivar", line.cultivar)
        }

        // The id tells two items with the same name apart
        private fun whole(line: OrderLineDraft) = JsonObject(names(line) + mapOf(
            "id" to JsonPrimitive(line.id), "price" to price(line.price), "state" to JsonPrimitive(when (line.state) {
                // Whether the plant is still here says nothing about the order
                OrderLineIs.MissingPlant -> OrderLineIs.Plant
                OrderLineIs.MissingCutting -> OrderLineIs.Cutting
                else -> line.state
            }.name),
        ))

        /** As the form shows it, so "9,5" and "9,50" are the same. */
        private fun price(typed: String): JsonElement = PurchaseNumbers.read(typed)?.takeIf { it != JsonNull }
            ?.let { JsonPrimitive(OrderPageRules.priceText(it.jsonPrimitive.content, language)) } ?: JsonNull
    }
}

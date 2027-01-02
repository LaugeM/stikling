package app.stikling.core.orders

import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditShape
import app.stikling.core.measurements.live
import app.stikling.core.stock.PurchaseNumbers
import app.stikling.core.stock.storedDecimal
import app.stikling.core.storage.webField
import app.stikling.core.today.WriteContext
import kotlinx.serialization.json.*

private val pickedPrices = EditShape(keyed = setOf(OrderEdits.PRICES))

/**
 * A newly linked line isn't stored yet, but its plant is. Use the price shown by the picker as
 * its opening value. Under the save lock, ask the same per-item price question as for an old line.
 */
internal fun pickedPlantPrices(form: OpenOrder, rows: OrderRows, c: WriteContext, answers: EditAnswers): OrderDraft {
    val draft = form.draft
    val known = form.opened.lines.mapTo(mutableSetOf()) { it.id }
    rows.items.mapTo(known) { it.key.id } // Includes items of a submitted draft being retried.
    val picked = draft.lines.filter { it.plantId != null && it.id !in known }
    if (picked.isEmpty()) return draft
    val plants = rows.plants.associateBy { it.key.id }
    val current = picked.mapNotNull { line ->
        plants[line.plantId]?.takeIf { it.live(c) }?.let { row ->
            line.id to OrderPageRules.priceText(storedDecimal(row.data.webField("pricePaid")), form.language)
        }
    }.toMap()
    if (current.isEmpty()) return draft
    // Canonical, localized text: the existing order question displays it directly.
    fun price(typed: String): JsonElement = requireNotNull(PurchaseNumbers.read(typed)).let {
        if (it == JsonNull) JsonNull else JsonPrimitive(OrderPageRules.priceText(it.jsonPrimitive.content, form.language))
    }
    fun prices(of: (OrderLineDraft) -> String) = buildJsonObject {
        put(OrderEdits.PRICES, JsonObject(picked.filter { it.id in current }.associate { it.id to price(of(it)) }))
    }
    val latest = prices { current.getValue(it.id) }
    val chosen = pickedPrices.merge(prices { it.priceWas }, prices { it.price }, latest, answers).getValue(OrderEdits.PRICES).jsonObject
    return draft.copy(lines = draft.lines.map { line ->
        val now = current[line.id] ?: return@map line
        line.copy(priceWas = now, price = if (chosen[line.id] == price(now)) now else line.price)
    })
}

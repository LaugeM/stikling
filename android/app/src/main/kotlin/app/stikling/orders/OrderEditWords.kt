package app.stikling.orders

import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalResources
import app.stikling.R
import app.stikling.core.edits.EditUnit
import app.stikling.core.names.PlantNames
import app.stikling.core.orders.OrderDraft
import app.stikling.core.orders.OrderEdits
import app.stikling.core.orders.OrderLineIs
import app.stikling.core.orders.OrderProblem
import app.stikling.edits.EditWords
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

@Composable
internal fun orderWords(draft: OrderDraft, today: LocalDate): EditWords = OrderEditWords(LocalResources.current, orderText(), draft, today)

/** What the question about a newer version calls the parts of an order, which is what the form calls them. */
private class OrderEditWords(
    private val resources: Resources, private val text: OrderText, private val draft: OrderDraft, private val today: LocalDate,
) : EditWords {
    override fun heading(unit: EditUnit) = when (unit.fields.first()) {
        "seller" -> text(R.string.orders_form_seller)
        "orderedOn" -> text(R.string.orders_form_ordered_on)
        "expectedOn" -> text(R.string.orders_form_expected)
        "shipping" -> text(R.string.orders_form_shipping)
        "notes" -> text(R.string.act_note_field)
        OrderEdits.NAMES -> text(R.string.orders_form_item_name)
        OrderEdits.PRICES -> {
            // An order can have many prices, so this says whose it is
            val name = draft.lines.firstOrNull { it.id == unit.key }?.shown?.trim()?.ifEmpty { null }
            text(R.string.prop_pair, text(R.string.orders_form_item_price), name ?: text(R.string.orders_order_item_unnamed))
        }
        else -> text(R.string.orders_form_items)
    }

    override fun value(unit: EditUnit, values: JsonObject): String? {
        val field = unit.fields.first()
        val value = values[field]
        return when (field) {
            "orderedOn", "expectedOn" -> value.text()?.let { text.days.picked(LocalDate.parse(it), today) }
            OrderEdits.NAMES -> (value as? JsonObject)?.let(::name)
            // One side took it off
            OrderEdits.ITEMS -> (value as? JsonObject)?.let(::item) ?: text(R.string.orders_newer_removed)
            else -> value.text()
        }
    }

    override fun reason(reason: Any) = text((reason as OrderProblem).message)

    private fun name(item: JsonObject) =
        PlantNames.botanical(item["genus"].text(), item["species"].text(), item["cultivar"].text()) ?: item["name"].text()?.trim()?.ifEmpty { null }

    private fun item(item: JsonObject) = listOfNotNull(
        name(item) ?: text(R.string.orders_order_item_unnamed), item["price"].text(),
        when (item["state"].text()) {
            OrderLineIs.Plant.name -> text(R.string.orders_state_aplant_you_have)
            OrderLineIs.Cutting.name -> text(R.string.orders_form_became_cutting)
            OrderLineIs.DidNotCome.name -> text(R.string.orders_did_not_come)
            else -> null
        },
    ).joinToString(" · ")

    private fun text(id: Int, vararg args: Any) = resources.getString(id, *args)
    private fun Any?.text() = (this as? JsonPrimitive)?.contentOrNull
}

package app.stikling.supplies

import android.content.res.Resources
import app.stikling.R
import app.stikling.core.edits.EditUnit
import app.stikling.core.stock.StockKind
import app.stikling.core.stock.StockSellers
import app.stikling.core.stock.StockUnit
import app.stikling.core.stock.SupplyError
import app.stikling.edits.EditWords
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

private fun JsonObject.shown(field: String) = (this[field] as? JsonPrimitive)?.contentOrNull

/** What the question about a newer version calls the parts of a supply, which is what the form calls them. */
internal class SupplyFormWords(private val resources: Resources, private val text: StockText, private val today: LocalDate) : EditWords {
    override fun heading(unit: EditUnit) = resources.getString(when (unit.fields.first()) {
        "kind" -> R.string.supplies_stock_stock_form_name
        "unit" -> R.string.supplies_stock_stock_form_unit
        "openedOn" -> R.string.supplies_stock_stock_form_opened_on
        "keepsMonths" -> R.string.supplies_stock_stock_form_keeps
        else -> R.string.plant_page_notes
    })

    override fun value(unit: EditUnit, values: JsonObject): String? = when (val field = unit.fields.first()) {
        // The name and what it is for go together
        "kind" -> listOfNotNull(values.shown("name"), values.shown("kind")?.let { text.kind(StockKind.valueOf(it)) })
            .ifEmpty { null }?.joinToString(" · ")
        "unit" -> values.shown(field)?.let { text.unit(StockUnit.valueOf(it)) }
        "openedOn" -> values.shown(field)?.let { text.picked(LocalDate.parse(it), today) }
        else -> values.shown(field)
    }

    override fun reason(reason: Any) = text.error(reason as SupplyError)
}

/** The same for a purchase. A seller that isn't made yet goes by the name typed in the [sheet]. */
internal class BoughtFormWords(
    private val resources: Resources, private val text: StockText, private val sellers: StockSellers, private val sheet: BoughtSheet,
    private val today: LocalDate,
) : EditWords {
    override fun heading(unit: EditUnit) = resources.getString(when (unit.fields.first()) {
        "day" -> R.string.supplies_stock_bought_day
        "amount" -> R.string.supplies_stock_bought_amount
        "price" -> R.string.supplies_stock_bought_price
        else -> R.string.plant_form_seller
    })

    override fun value(unit: EditUnit, values: JsonObject): String? {
        val field = unit.fields.first()
        val value = values.shown(field) ?: return null
        return when (field) {
            "day" -> text.picked(LocalDate.parse(value), today)
            "amount" -> text.amount(value, sheet.unit)
            "price" -> boxed(value, text.danish)
            else -> sellers.name(value) ?: sheet.fields.seller
        }
    }

    // Every version of a purchase can be saved, so there is never one to give
    override fun reason(reason: Any) = reason.toString()
}

package app.stikling.core.money

import app.stikling.core.stock.addDecimal
import app.stikling.core.stock.roundedSize
import app.stikling.core.stock.storedDecimal
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.JsonPrimitive

enum class MoneyPart { Plants, Shipping, Supplies, Other, BroughtIn }
enum class MoneyLink { Plant, Propagation, Order, Supply, ShoppingList, SeedLot, Pollen }

/** The amount is the exact decimal number, not cents, a double or a converted currency. */
data class MoneyLine(val date: LocalDate, val name: String?, val amount: String, val part: MoneyPart,
    val link: MoneyLink, val linkId: String?) {
    val href: String get() = when (link) {
        MoneyLink.Plant -> "plants/$linkId"
        MoneyLink.Propagation -> "propagations/$linkId"
        MoneyLink.Order -> "orders/$linkId"
        MoneyLink.Supply -> "stock"
        MoneyLink.ShoppingList -> "shopping-list"
        MoneyLink.SeedLot -> "seedlots/$linkId"
        MoneyLink.Pollen -> "pollen/$linkId/edit"
    }
}

private fun sum(values: Iterable<String>): String = values.fold("0") { a, b ->
    requireNotNull(storedDecimal(JsonPrimitive(addDecimal(a, b))))
}

data class MoneyYear(val year: Int, val lines: List<MoneyLine>) {
    val totals = MoneyPart.entries.associateWith { part -> sum(lines.filter { it.part == part }.map { it.amount }) }
    val spent = sum(MoneyPart.entries.filterNot { it == MoneyPart.BroughtIn }.map(totals::getValue))
    val spentParts = MoneyPart.entries.filter { it != MoneyPart.BroughtIn && totals.getValue(it) != "0" }
    val showBroughtIn get() = totals.getValue(MoneyPart.BroughtIn) != "0"
    val sections = MoneyPart.entries.mapNotNull { part -> lines.filter { it.part == part }.takeIf { it.isNotEmpty() }?.let { part to it } }
}

data class MoneyPage(val years: List<MoneyYear>, val today: LocalDate) {
    val showPicker get() = years.size > 1
    fun yearOnLoad(picked: Int? = null) = years.firstOrNull { it.year == (picked ?: today.year) } ?: years.firstOrNull()
    fun yearAfterPick(input: String?, current: MoneyYear?) = years.firstOrNull { it.year == input?.trim()?.toIntOrNull() } ?: current
    fun showSoFar(year: Int) = year == today.year
}

/** Labels.Money: at most two fraction digits after summing, no symbol or thousands separators. */
fun showMoney(exact: String, language: String): String = roundedSize(exact).let {
    if (language.substringBefore('-').equals("da", true)) it.replace('.', ',') else it
}

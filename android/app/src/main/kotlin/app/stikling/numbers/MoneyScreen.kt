package app.stikling.numbers

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.stikling.CollectionView
import app.stikling.OutlineButton
import app.stikling.R
import app.stikling.core.money.*
import app.stikling.orders.spendingLabel
import app.stikling.plants.DiaryText
import app.stikling.problems.Muted
import app.stikling.problems.Panel

/** From More, omit [onSupplies]; a host offering the existing Supplies shortcut supplies that callback. */
@Composable
internal fun NumbersMoneyScreen(view: CollectionView, onBack: () -> Unit, onSupplies: (() -> Unit)? = null,
    onSeedLot: ((String) -> Unit)? = null, onPollen: ((String) -> Unit)? = null) {
    NumbersRoute(view, NumbersPage.Money, { onSupplies?.invoke() }, onBack, {}, {}, onSeedLot, onPollen,
        namedParent = { if (onSupplies == null) null else R.string.supplies_supplies_back_to_supplies })
}

@Composable
internal fun MoneyBody(page: MoneyPage, selected: Int?, pick: (Int) -> Unit, language: String,
    dates: DiaryText, back: () -> Unit, link: (MoneyLine) -> Unit,
    crossDestinationAvailable: (MoneyLink) -> Boolean = { false }, backLabel: Int = R.string.supplies_supplies_back_to_supplies) {
    NumbersBody(backLabel, back, stringResource(R.string.money_title)) {
        val year = page.yearOnLoad(selected)
        Muted(stringResource(R.string.money_intro))
        if (year != null) YearPicker(page.years.map { it.year }, year.year, page.today.year, pick, primary = true)
        if (year == null) Panel { Muted(stringResource(R.string.money_empty)) } else {
            NumberCard {
                Section(stringResource(R.string.money_spent_in, year.year))
                Text(showMoney(year.spent, language), style = MaterialTheme.typography.headlineMedium)
                year.spentParts.forEach {
                    Text(stringResource(it.spendingLabel) + ": " + showMoney(year.totals.getValue(it), language))
                }
            }
            if (year.showBroughtIn) NumberCard {
                Section(stringResource(R.string.money_brought_in))
                Text(showMoney(year.totals.getValue(MoneyPart.BroughtIn), language), style = MaterialTheme.typography.headlineMedium)
            }
            year.sections.forEach { (part, lines) ->
                Section(stringResource(part.spendingLabel))
                lines.forEach { line ->
                    val text = listOf(line.name ?: stringResource(R.string.money_order_fallback),
                        dates.date(line.date, page.today), showMoney(line.amount, language)).joinToString(" · ")
                    val canOpen = when (line.link) {
                        MoneyLink.SeedLot, MoneyLink.Pollen -> line.linkId != null && crossDestinationAvailable(line.link)
                        MoneyLink.Plant, MoneyLink.Propagation, MoneyLink.Order -> line.linkId != null
                        MoneyLink.Supply, MoneyLink.ShoppingList -> true
                    }
                    Panel {
                        if (canOpen) OutlineButton(text, { link(line) }) else Text(text)
                    }
                }
            }
        }
    }
}

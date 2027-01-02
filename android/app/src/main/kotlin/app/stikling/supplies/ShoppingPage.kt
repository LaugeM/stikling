package app.stikling.supplies

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.stock.ShoppingLine
import app.stikling.core.stock.ShoppingPageData
import app.stikling.core.stock.SupplyScreenRules
import app.stikling.plantform.TextBox
import app.stikling.plants.Meta
import app.stikling.problems.Muted
import app.stikling.problems.Panel
import app.stikling.problems.PrimaryButton
import app.stikling.rooms.LinkButton
import app.stikling.rooms.SectionLabel
import kotlin.uuid.Uuid

// A page belongs to one collection. Both kinds of line can have the same id.
private val ShoppingLine.actionKey get() = "${recordKey.kind}:${recordKey.id}"

/** What there is to buy, and what was bought today: `ShoppingList.razor`. */
@Composable
internal fun ShoppingPage(
    model: SuppliesViewModel, data: ShoppingPageData, text: StockText, back: () -> Unit,
    backLabel: Int = R.string.supplies_supplies_back_to_supplies, openStock: () -> Unit,
) {
    var sheet by rememberSaveable(model.space?.id, stateSaver = stockSheetSaver) { mutableStateOf(null) }
    var typed by rememberSaveable(model.space?.id) { mutableStateOf("") }
    // The line that is being added, as its id and its text. Trying again after a failure gives the same id.
    var adding by rememberSaveable(model.space?.id) { mutableStateOf("") }
    var added by rememberSaveable(model.space?.id) { mutableStateOf("") }
    LaunchedEffect(model.done) {
        if (adding.isEmpty() || model.done != adding) return@LaunchedEffect
        adding = ""
        // What was typed after the tap stays
        if (typed == added) typed = ""
    }
    val add = {
        if (SupplyScreenRules.canAdd(data.mayEdit, model.busy, typed)) {
            if (adding.isEmpty() || typed != added) adding = Uuid.random().toString()
            added = typed
            val (id, line) = adding to typed
            model.save(id) { add(id, line) }
        }
    }
    PageGrid(R.string.supplies_stock_shopping_page_title, back, backLabel = backLabel) {
        wide { Muted(text.shoppingRow(data.shelf)) }
        if (data.mayEdit) wide("add") {
            Column {
                TextBox(typed, { typed = it }, stringResource(R.string.supplies_stock_shopping_add_label),
                    example = stringResource(R.string.supplies_stock_shopping_add_placeholder), done = add)
                NotSaved(model, adding, R.string.plant_form_not_saved)
                PrimaryButton(stringResource(R.string.supplies_stock_shopping_add_button),
                    SupplyScreenRules.canAdd(data.mayEdit, model.busy, typed), add, Modifier.padding(top = 8.dp))
            }
        }
        if (data.shelf.toBuy.isEmpty()) wide {
            Column {
                val stock = stringResource(R.string.supplies_stock_shopping_stock_link)
                Muted(stringResource(R.string.supplies_stock_shopping_empty, stock))
                LinkButton(stock, openStock)
            }
        } else {
            wide { SectionLabel(stringResource(R.string.supplies_stock_shopping_to_buy_heading)) }
            for (line in data.shelf.toBuy) item(key = "buy:${line.actionKey}") { ToBuy(model, data, line, text) }
        }
        if (data.shelf.boughtToday.isNotEmpty()) {
            wide { SectionLabel(stringResource(R.string.supplies_stock_shopping_bought_today)) }
            for (line in data.shelf.boughtToday) item(key = "bought:${line.actionKey}") {
                Bought(model, data, line, text) {
                    val start = SupplyScreenRules.purchase(line, model.today(), model.zone)
                    model.clearProblem()
                    sheet = BoughtSheet.edit(line, start, data.sellers.name(start.sellerId), text.danish)
                }
            }
        }
    }
    if (data.mayEdit) StockSheets(model, sheet, text, data.sellers, stock = null, update = { sheet = it })
}

@Composable
private fun ToBuy(model: SuppliesViewModel, data: ShoppingPageData, line: ShoppingLine, text: StockText) {
    val tick = stringResource(R.string.supplies_stock_shopping_tick, line.name)
    val removed = stringResource(R.string.supplies_stock_shopping_removed, line.name)
    val below = LocalDensity.current.fontScale >= 1.5f
    val canRemove = line.item != null && data.mayEdit
    val removeLine = { model.save(line.actionKey, says = removed) { remove(line) } }
    Panel {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // Ticking off saves the purchase at once. What it cost can be added afterwards.
            if (data.mayEdit) Checkbox(false, { model.save(line.actionKey, says = tick) { tick(line) } },
                Modifier.size(48.dp).semantics { contentDescription = tick }, enabled = !model.busy)
            Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                Text(line.name, style = MaterialTheme.typography.titleMedium)
                line.supply?.let { row ->
                    text.badge(row.level)?.let { Meta(it) }
                    val seller = SupplyScreenRules.lastPurchase(row, model.today(), model.zone)?.sellerId
                    data.sellers.name(seller)?.let { Meta(stringResource(R.string.supplies_stock_shopping_last_from, it)) }
                }
            }
            if (canRemove && !below) Named(R.string.rooms_remove, line.name, !model.busy, removeLine)
        }
        if (canRemove && below) Named(R.string.rooms_remove, line.name, !model.busy, removeLine)
        NotSaved(model, line.actionKey)
    }
}

@Composable
private fun Bought(model: SuppliesViewModel, data: ShoppingPageData, line: ShoppingLine, text: StockText, open: () -> Unit) {
    val details = text.details(SupplyScreenRules.purchase(line, model.today(), model.zone), data.sellers)
    val undone = stringResource(R.string.supplies_stock_shopping_undone, line.name)
    val below = LocalDensity.current.fontScale >= 1.5f
    val undoLine = { model.save(line.actionKey, says = undone) { undo(line) } }
    Panel {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(48.dp), Alignment.Center) {
                Icon(painterResource(R.drawable.ic_check), null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.primary)
            }
            Column(
                (if (data.mayEdit) Modifier.clickable(role = Role.Button, onClick = open) else Modifier.semantics(mergeDescendants = true) {})
                    .weight(1f).heightIn(min = 48.dp),
                verticalArrangement = Arrangement.Center,
            ) {
                Text(line.name, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                // Only someone who can add the details is asked to
                (details ?: stringResource(R.string.supplies_stock_shopping_add_details).takeIf { data.mayEdit })?.let { Meta(it) }
            }
            if (data.mayEdit && !below) Named(R.string.plant_page_undo, line.name, !model.busy, undoLine)
        }
        if (data.mayEdit && below) Named(R.string.plant_page_undo, line.name, !model.busy, undoLine)
        NotSaved(model, line.actionKey)
    }
}

/** A button in a row that says which row it is about. */
@Composable
private fun Named(label: Int, name: String, enabled: Boolean, click: () -> Unit) {
    val says = stringResource(label)
    LinkButton(says, click, Modifier.semantics { contentDescription = "$says $name" }, enabled)
}

package app.stikling.supplies

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.stikling.FirstRunCard
import app.stikling.OutlineButton
import app.stikling.R
import app.stikling.core.stock.ShelfLevel
import app.stikling.core.stock.ShelfRow
import app.stikling.core.stock.StockPageData
import app.stikling.plants.Meta
import app.stikling.rooms.Hint
import app.stikling.rooms.LinkButton
import app.stikling.rooms.MainButton
import app.stikling.rooms.SectionLabel
import app.stikling.takesFocus

/** What there is of each supply, in groups by what it is for: `Stock.razor`. [show] is a supply to scroll to and mark. */
@Composable
internal fun StockPage(model: SuppliesViewModel, data: StockPageData, text: StockText, back: () -> Unit, show: String?, openPots: (() -> Unit)? = null, openShopping: () -> Unit) {
    var sheet by rememberSaveable(stateSaver = stockSheetSaver) { mutableStateOf(null) }
    fun open(next: StockSheet) {
        model.clearProblem()
        sheet = next
    }
    val scroll = rememberLazyGridState()
    val groups = data.shelf.groups
    var shown by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(show) {
        if (show == null || shown) return@LaunchedEffect
        shown = true
        // The title and the top of the page come first, then a heading for each group
        var at = 2
        for ((_, rows) in groups) {
            val row = rows.indexOfFirst { it.raw.key.id == show }
            if (row >= 0) {
                scroll.scrollToItem(at + 1 + row)
                break
            }
            at += 1 + rows.size
        }
    }
    PageGrid(R.string.supplies_stock_shopping_stock_link, back, scroll) {
        wide {
            Column {
                Hint(stringResource(R.string.supplies_stock_stock_intro))
                FlowRow(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                    if (data.mayEdit) MainButton(stringResource(R.string.supplies_stock_stock_add_button), { open(SupplySheet.new()) })
                    LinkButton(stringResource(R.string.supplies_stock_shopping_page_title), openShopping)
                }
            }
        }
        if (data.shelf.supplies.isEmpty()) wide {
            Column {
                FirstRunCard(stringResource(R.string.supplies_stock_stock_empty_title), stringResource(R.string.supplies_stock_empty_hint))
                if (data.mayEdit) openPots?.let { LinkButton(stringResource(R.string.supplies_stock_stock_pots_link), it) }
            }
        }
        for ((kind, rows) in groups) {
            wide("kind:$kind") { SectionLabel(text.kind(kind)) }
            for (row in rows) item(key = row.raw.key.id) {
                SupplyCard(model, data, row, text, marked = row.raw.key.id == show, ::open)
            }
        }
    }
    // Someone who may no longer edit has nothing to save
    if (data.mayEdit) StockSheets(model, sheet, text, data.sellers, data, update = { sheet = it })
}

@Composable
private fun SupplyCard(
    model: SuppliesViewModel, data: StockPageData, row: ShelfRow, text: StockText, marked: Boolean, open: (StockSheet) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val today = model.today()
    val id = row.raw.key.id
    Surface(
        Modifier.fillMaxWidth().then(if (marked) Modifier.takesFocus(true) else Modifier), shape = MaterialTheme.shapes.medium,
        border = if (marked) BorderStroke(2.dp, colors.primary) else BorderStroke(1.dp, colors.outlineVariant),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Column(Modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                    Text(row.name, style = MaterialTheme.typography.titleMedium)
                    text.badge(row.level)?.let { Badge(it, out = row.level == ShelfLevel.Out) }
                }
                text.subline(row, data.sellers, today, model.zone)?.let { Meta(it) }
                text.opened(row, today)?.let {
                    val past = row.useBy?.let { by -> by < today } == true
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = if (past) colors.error else colors.onSurfaceVariant)
                }
                row.form.notes?.takeIf { it.isNotBlank() }?.let { Meta(it) }
            }
            if (!data.mayEdit) return@Column
            FlowRow(Modifier.padding(top = 6.dp), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) {
                for (level in ShelfLevel.entries.filter { it != row.level }) {
                    val label = stringResource(R.string.supplies_stock_stock_level_aria, row.name) + ": " + text.level(level)
                    OutlineButton({ model.save(id, says = "${row.name}: ${text.level(level)}") { setLevel(id, level) } },
                        Modifier.semantics { contentDescription = label }, enabled = !model.busy,
                        contentPadding = PaddingValues(horizontal = 14.dp)) { Text(text.level(level)) }
                }
            }
            FlowRow {
                for ((label, sheet) in listOf(
                    R.string.supplies_stock_action_bought to { BoughtSheet.new(row, text.danish) },
                    R.string.supplies_stock_action_counted to { CountSheet.of(row, text.danish) },
                    R.string.rooms_edit to { SupplySheet.edit(row) }, R.string.plant_page_delete_yes to { DeleteSheet.of(row) },
                )) {
                    val name = stringResource(label)
                    LinkButton(name, { open(sheet()) }, Modifier.semantics { contentDescription = "$name ${row.name}" }, enabled = !model.busy)
                }
            }
            NotSaved(model, id)
        }
    }
}

/** Running low or out, in the quiet outline of the web: red is for pests and what is overdue. */
@Composable
private fun Badge(label: String, out: Boolean) {
    val color = if (out) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
    Surface(shape = RoundedCornerShape(10.dp), border = BorderStroke(1.dp, color)) {
        Text(label, Modifier.padding(horizontal = 8.dp, vertical = 2.dp), style = MaterialTheme.typography.labelMedium, color = color)
    }
}

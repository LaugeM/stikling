package app.stikling.supplies

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.stikling.LeaveDialog
import app.stikling.R
import app.stikling.core.stock.StockKind
import app.stikling.core.stock.StockPageData
import app.stikling.core.stock.StockSellers
import app.stikling.core.stock.StockUnit
import app.stikling.core.stock.ShelfLevel
import app.stikling.core.stock.SupplyError
import app.stikling.core.stock.SupplyScreenRules
import app.stikling.edits.NewerVersion
import app.stikling.plantform.Below
import app.stikling.plantform.ChipLabel
import app.stikling.plantform.Chips
import app.stikling.plantform.GuardForm
import app.stikling.plantform.SellerBox
import app.stikling.plantform.TextBox
import app.stikling.plantform.Tick
import app.stikling.plants.DayField
import app.stikling.rooms.Hint
import app.stikling.rooms.LinkButton
import app.stikling.rooms.MainButton
import app.stikling.rooms.Message
import app.stikling.rooms.PickChip
import app.stikling.rooms.PlaceSheet

/** The open [sheet], if there is one. [stock] is what the form for a supply offers, on the page that has that form. */
@Composable
internal fun StockSheets(
    model: SuppliesViewModel, sheet: StockSheet?, text: StockText, sellers: StockSellers, stock: StockPageData?, update: (StockSheet?) -> Unit,
) {
    if (sheet == null) return
    LaunchedEffect(model.done, sheet.key) { if (model.done == sheet.key) update(null) }
    // What is typed while a save runs would be lost when the sheet closes
    val change = { next: StockSheet -> if (!model.busy && model.done != sheet.key) update(next) }
    val close = {
        model.clearProblem()
        model.question.clear()
        update(null)
    }
    LaunchedEffect(sheet.key) { model.question.opened(sheet.key) }
    key(sheet.key) {
        when (sheet) {
            is SupplySheet -> if (stock != null) SheetFrame(
                stringResource(if (sheet.isNew) R.string.supplies_stock_stock_add_button else R.string.supplies_stock_stock_form_edit), model, sheet, close,
            ) { cancel -> SupplyForm(model, sheet, text, stock, change, cancel, close) }
            is BoughtSheet -> SheetFrame(stringResource(R.string.supplies_stock_bought_title, sheet.name), model, sheet, close) { cancel ->
                BoughtForm(model, sheet, text, sellers, change, cancel, close)
            }
            is CountSheet -> SheetFrame(stringResource(R.string.supplies_stock_counted_title, sheet.name), model, sheet, close) { cancel ->
                CountForm(model, sheet, text, change, cancel)
            }
            is DeleteSheet -> DeleteQuestion(model, sheet, close)
        }
    }
}

/** A sheet whose Cancel asks before something that was changed is dropped, as Back does. */
@Composable
private fun SheetFrame(
    title: String, model: SuppliesViewModel, sheet: StockSheet, close: () -> Unit, content: @Composable ColumnScope.(cancel: () -> Unit) -> Unit,
) {
    var asking by rememberSaveable { mutableStateOf(false) }
    // The sheet asks about a tap beside it. This is for what comes from outside the app, like the widget.
    GuardForm(sheet.key, model.space?.id.orEmpty(), makes = null, unsaved = model.done != sheet.key && (sheet.changed || model.busy), photos = false, leave = close,
        saving = model.busy)
    PlaceSheet(title, close, changed = sheet.changed, saving = model.busy) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            content { if (sheet.changed) asking = true else close() }
        }
        if (asking) LeaveDialog(stay = { asking = false }) {
            asking = false
            close()
        }
    }
}

@Composable
private fun SaveRow(
    model: SuppliesViewModel, key: String, label: Int, enabled: Boolean, cancel: () -> Unit, save: () -> Unit, question: @Composable () -> Unit = {},
) {
    Column {
        question()
        NotSaved(model, key, R.string.plant_form_not_saved)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MainButton(stringResource(label), save, enabled = enabled && !model.busy)
            LinkButton(stringResource(R.string.rooms_cancel), cancel, enabled = !model.busy)
        }
    }
}

@Composable
private fun SupplyForm(
    model: SuppliesViewModel, sheet: SupplySheet, text: StockText, stock: StockPageData, change: (StockSheet) -> Unit, cancel: () -> Unit,
    leave: () -> Unit,
) {
    val fields = sheet.fields
    val form = fields.form
    val today = model.today()
    val kind = form.kind ?: StockKind.Other
    fun set(next: SupplyFields) = change(sheet.copy(fields = next))
    // Nothing is wrong before the first try to save
    var tries by rememberSaveable { mutableIntStateOf(0) }
    val errors = if (tries == 0) emptyList() else SupplyScreenRules.errors(form, today)
    fun error(one: SupplyError) = if (one in errors) text.error(one) else null

    ChipLabel(stringResource(R.string.supplies_stock_stock_form_kind))
    Chips { for (one in StockKind.entries) PickChip(text.kind(one), one == kind, { set(fields.pick(one)) }) }

    if (fields.productId != null) {
        ChipLabel(stringResource(R.string.supplies_stock_stock_form_name))
        Column {
            Text(fields.name, style = MaterialTheme.typography.titleMedium)
            Below(null, stringResource(R.string.supplies_stock_stock_form_is_product))
        }
    } else {
        val names = stock.suggestions(kind, sheet.id)
        if (names.isNotEmpty()) {
            ChipLabel(stringResource(R.string.supplies_stock_stock_form_suggestions))
            Chips { for (name in names) PickChip(name, name.trim().equals(fields.name.trim(), ignoreCase = true), { set(fields.copy(name = name)) }) }
        }
        // Not while editing: a supply made from a product has an id of its own, and this one would be left behind
        if (SupplyScreenRules.offersProducts(form, !sheet.isNew) && stock.products.isNotEmpty()) {
            ChipLabel(stringResource(R.string.supplies_stock_stock_form_products))
            Chips { for (product in stock.products) PickChip(SupplyScreenRules.productName(product), false, { set(fields.pick(product)) }) }
        }
        TextBox(fields.name, { set(fields.copy(name = it)) }, stringResource(R.string.supplies_stock_stock_form_name),
            example = stringResource(R.string.supplies_stock_stock_form_name_placeholder), correct = false, error = error(SupplyError.NeedsName),
            help = if (kind == StockKind.Water) stringResource(R.string.supplies_stock_stock_form_product_hint) else null)
    }

    ChipLabel(stringResource(R.string.supplies_stock_stock_form_unit))
    Chips { for (unit in StockUnit.entries) PickChip(text.unit(unit), unit == form.unit, { set(fields.toggle(unit)) }) }

    Column {
        DayField(stringResource(R.string.supplies_stock_stock_form_opened_on),
            fields.openedOn?.let { text.picked(it, today) } ?: stringResource(R.string.plant_form_not_set), fields.openedOn ?: today, today, today) {
            set(fields.copy(openedOn = it))
        }
        Below(error(SupplyError.OpenedInFuture), null)
        if (fields.openedOn != null) LinkButton(stringResource(R.string.plant_form_clear), { set(fields.copy(openedOn = null)) })
    }
    TextBox(fields.keeps, { set(fields.copy(keeps = it)) }, stringResource(R.string.supplies_stock_stock_form_keeps),
        help = stringResource(R.string.supplies_stock_stock_form_keeps_hint), error = error(SupplyError.KeepsMonthsRange), keyboard = KeyboardType.Number)

    if (sheet.isNew) {
        ChipLabel(stringResource(R.string.supplies_stock_stock_form_level))
        Chips { for (level in ShelfLevel.entries) PickChip(text.level(level), level == sheet.level, { change(sheet.copy(level = level)) }) }
    }
    TextBox(fields.notes, { set(fields.copy(notes = it)) }, stringResource(R.string.plant_page_notes), lines = 2)

    // The fields can be above the edge of the screen, so what is wrong is said by the button too
    if (errors.isNotEmpty()) key(tries) { Message(errors.joinToString(" ") { text.error(it) }, error = true) }
    val save = {
        tries++
        val answers = model.question.answers
        if (SupplyScreenRules.errors(form, today).isEmpty()) model.save(sheet.key) { save(sheet, answers) } else model.question.hide()
    }
    val resources = LocalResources.current
    SaveRow(model, sheet.key, if (sheet.isNew) R.string.supplies_stock_stock_submit_add else R.string.supplies_supplies_save_changes, true, cancel, save) {
        NewerVersion(model.question, remember(resources, text, today) { SupplyFormWords(resources, text, today) }, enabled = !model.busy,
            onBringBack = save, onLeave = leave, modifier = Modifier.padding(bottom = 12.dp),
            goneNote = if (sheet.hadMarks) stringResource(R.string.newer_gone_marks) else null)
    }
}

@Composable
private fun BoughtForm(
    model: SuppliesViewModel, sheet: BoughtSheet, text: StockText, sellers: StockSellers, change: (StockSheet) -> Unit, cancel: () -> Unit,
    leave: () -> Unit,
) {
    val fields = sheet.fields
    val today = model.today()
    val notNumber = stringResource(R.string.plant_form_err_not_number)
    fun set(next: BoughtFields) = change(sheet.copy(fields = next))
    val day = fields.day ?: today
    DayField(stringResource(R.string.supplies_stock_bought_day), text.picked(day, today), day, today, today) { picked ->
        set(fields.copy(day = picked.takeIf { it != today || sheet.opened.day != null }))
    }
    TextBox(fields.amount, { set(fields.copy(amount = it)) },
        text.withUnit(R.string.supplies_stock_bought_amount, R.string.supplies_stock_bought_amount_unit, sheet.unit),
        error = notNumber.takeIf { sheet.amountWrong }, keyboard = KeyboardType.Decimal)
    TextBox(fields.price, { set(fields.copy(price = it)) }, stringResource(R.string.supplies_stock_bought_price),
        error = if (sheet.groupedPrice) stringResource(R.string.r22_purchase_grouped_price) else notNumber.takeIf { sheet.priceWrong }, keyboard = KeyboardType.Decimal)
    SellerBox(fields.seller, sellers.choices, sheet.opened.seller) { set(fields.copy(seller = it)) }
    if (sheet.showsPots) Tick(stringResource(R.string.supplies_stock_bought_raise_pot), fields.raisePot) { set(fields.copy(raisePot = it)) }
    Hint(stringResource(R.string.supplies_stock_bought_hint))
    val save = {
        val answers = model.question.answers
        model.save(sheet.key) { save(sheet, answers) }
    }
    val resources = LocalResources.current
    SaveRow(model, sheet.key, R.string.rooms_save, sheet.ready(today), cancel, save) {
        NewerVersion(model.question, remember(resources, text, sellers, sheet, today) { BoughtFormWords(resources, text, sellers, sheet, today) },
            enabled = !model.busy && sheet.ready(today), onBringBack = save, onLeave = leave, modifier = Modifier.padding(bottom = 12.dp))
    }
}

@Composable
private fun CountForm(model: SuppliesViewModel, sheet: CountSheet, text: StockText, change: (StockSheet) -> Unit, cancel: () -> Unit) {
    val save = { if (sheet.counted != null) model.save(sheet.key) { save(sheet) } }
    TextBox(sheet.amount, { change(sheet.copy(amount = it)) },
        text.withUnit(R.string.supplies_stock_counted_amount, R.string.supplies_stock_counted_amount_unit, sheet.unit),
        help = stringResource(R.string.supplies_stock_counted_hint), keyboard = KeyboardType.Decimal, done = save,
        error = if (sheet.isWrong) stringResource(R.string.plant_form_err_not_number) else null)
    SaveRow(model, sheet.key, R.string.rooms_save, sheet.counted != null, cancel, save)
}

@Composable
private fun DeleteQuestion(model: SuppliesViewModel, sheet: DeleteSheet, close: () -> Unit) {
    AlertDialog(
        { if (!model.busy) close() }, containerColor = MaterialTheme.colorScheme.surface,
        text = {
            Column {
                Text(stringResource(R.string.supplies_stock_stock_delete_confirm, sheet.name), Modifier.padding(bottom = 4.dp),
                    style = MaterialTheme.typography.bodyLarge)
                NotSaved(model, sheet.key)
            }
        },
        confirmButton = {
            TextButton({ model.save(sheet.key) { delete(sheet.supplyId) } }, enabled = !model.busy,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                Text(stringResource(R.string.plant_page_delete_yes))
            }
        },
        dismissButton = { TextButton(close, enabled = !model.busy) { Text(stringResource(R.string.rooms_cancel)) } },
    )
}

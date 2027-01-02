package app.stikling.orders

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.stikling.Announced
import app.stikling.Loading
import app.stikling.R
import app.stikling.core.orders.OrderPageLine
import app.stikling.core.orders.Parcel
import app.stikling.core.orders.ParcelState
import app.stikling.plantform.LocalUnsavedForms
import app.stikling.plants.ProblemLine
import app.stikling.plants.Retry
import app.stikling.problems.BackButton
import app.stikling.problems.Buttons
import app.stikling.problems.Muted
import app.stikling.problems.Page
import app.stikling.problems.PrimaryButton
import app.stikling.problems.SecondaryButton

/**
 * One order. [open] gets the seller or the plant or propagation an item became. [unpackNow] opens the box at once, the first time the
 * page is shown.
 */
@Composable
internal fun OrderPage(
    model: OrdersViewModel, id: String, unpackNow: Boolean, backLabel: Int, back: () -> Unit, open: (String) -> Unit, edit: () -> Unit,
) {
    val data = model.data
    val order = data?.parcel(id)
    val fileSave = rememberOrderFileSave(model.attachments, id)
    var renaming by rememberSaveable(model.attachments.fileOwner, id, stateSaver = renameFileSaver) { mutableStateOf(null) }
    val owner = model.unpackOwner
    val boxSaver = remember(owner, id) { unpackSaver(owner, id) }
    var asked by rememberSaveable(owner, id) { mutableStateOf(unpackNow) }
    var unpacking by rememberSaveable(owner, id, stateSaver = boxSaver) { mutableStateOf(null) }
    // The items another device had changed, from the last time this box was unpacked
    var skipped by rememberSaveable(owner, id) { mutableIntStateOf(0) }
    LaunchedEffect(owner, id, asked, order == null) {
        if (!asked || order == null) return@LaunchedEffect
        asked = false
        if (data.mayUnpack(order)) unpacking = UnpackInput.of(order)
    }
    val guard = LocalUnsavedForms.current
    val gone = data != null && order == null
    // A clean box can be dismissed. A dirty one stays available even if a pull deleted the order.
    LaunchedEffect(owner, id, gone, data?.canEdit) {
        if (gone || (data != null && !data.canEdit)) renaming?.let {
            guard?.forget(it.form)
            renaming = null
        }
        if (data != null) unpacking?.takeIf { !it.changed && (gone || !data.canEdit) }?.let {
            guard?.forget(it.id)
            unpacking = null
        }
    }
    unpacking?.takeIf { it.changed || (data?.canEdit == true && order != null) }?.let { input ->
        UnpackSheet(model, data, order, input, orderText(), change = { change -> unpacking = unpacking?.let(change) }) { left ->
            model.seen(input.id)
            unpacking = null
            skipped = left
        }
    }
    if (data == null || order == null) {
        Page {
            BackButton(stringResource(backLabel), back)
            when {
                data != null -> Text(stringResource(R.string.orders_detail_missing))
                model.failed -> Retry(R.string.plants_failed, model::refresh)
                else -> Loading(Modifier.padding(16.dp))
            }
        }
        return
    }
    val covers by produceState(emptyMap<String, String>(), model, data, order.id) {
        value = model.covers(order.lines.mapNotNull { it.plantId }, order.lines.mapNotNull { it.propagationId })
    }
    val text = orderText()
    val failed = model.job?.takeIf { it.box == order.id && it.state == OrderWorkState.Failed }
    Page {
        BackButton(stringResource(backLabel), back)
        OrderSellerTitle(order, open)
        Muted(text.days(order, model.today))
        if (data.canEdit) Buttons {
            if (data.mayUnpack(order)) PrimaryButton(stringResource(R.string.orders_unpack), true, {
                skipped = 0
                failed?.let { model.seen(it.from) }
                unpacking = UnpackInput.of(order)
            })
            SecondaryButton(stringResource(R.string.problems_app_edit), true, edit)
        }
        if (failed != null && unpacking == null) ProblemLine(stringResource(R.string.orders_unpack_failed))
        Announced { if (skipped > 0) Text(pluralStringResource(R.plurals.orders_unpack_skipped, skipped, skipped)) }
        for (line in order.lines) key(line.id) {
            ItemRow(line, text, model, (line.plantId ?: line.propagationId)?.let(covers::get)) { page ->
                skipped = 0
                open(page)
            }
        }
        if (order.lines.isNotEmpty() && order.showTotals) Totals(order, text)
        order.notes?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
        key(model.attachments.fileOwner, id) {
            OrderAttachments(model.attachments, id, data.canEdit, model.revision, fileSave) { file ->
                renaming = RenameFile.open(model.attachments.fileOwner, id, file)
            }
        }
    }
    renaming?.takeIf { data.canEdit && it.owner == model.attachments.fileOwner && it.order == id }?.let { input ->
        key(input.form) { RenameFileSheet(model.attachments, input, change = { renaming = input.copy(draft = it) }) { renaming = null } }
    }
}

@Composable
private fun ItemRow(line: OrderPageLine, text: OrderText, model: OrdersViewModel, cover: String?, open: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val page = when (line.state) {
        ParcelState.OwnPlant, ParcelState.NowPlant -> "plant:${line.plantId}"
        ParcelState.NowCutting -> "propagation:${line.propagationId}"
        else -> null
    }
    val state = when (line.state) {
        ParcelState.OwnPlant -> stringResource(R.string.orders_state_aplant_you_have)
        ParcelState.NowPlant -> stringResource(R.string.act_now_plant)
        ParcelState.NowCutting -> stringResource(R.string.orders_state_now_cutting)
        ParcelState.MissingPlant -> stringResource(R.string.orders_state_became_plant_gone)
        ParcelState.MissingCutting -> stringResource(R.string.orders_state_became_cutting_gone)
        ParcelState.DidNotCome -> stringResource(R.string.orders_did_not_come)
        ParcelState.Waiting -> stringResource(R.string.orders_state_on_the_way)
        ParcelState.WishOnWay -> stringResource(R.string.orders_state_on_the_way) + " · " + stringResource(R.string.orders_state_from_wishlist)
    }
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), border = BorderStroke(1.dp, colors.outlineVariant)) {
        Row(
            (if (page == null) Modifier else Modifier.clickable(role = Role.Button) { open(page) }).semantics(mergeDescendants = true) {}
                .heightIn(min = 56.dp).padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (page != null) app.stikling.plants.LocalPhoto(
                model.media, model.space, cover?.let { app.stikling.core.plants.PlantPicture(it, null, null) },
                line.displayName.orEmpty(), Modifier.size(44.dp), inRow = true, revision = model.revision,
            )
            Column(Modifier.weight(1f)) {
                Text(line.displayName ?: stringResource(R.string.orders_order_item_unnamed), style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold, fontStyle = if (line.isBotanical) FontStyle.Italic else null)
                Text(state, style = MaterialTheme.typography.bodyMedium, color = if (page == null) colors.onSurfaceVariant else colors.secondary)
            }
            line.price?.let {
                Text(text.money(it), style = MaterialTheme.typography.labelLarge, color = if (line.counts) colors.onSurface else colors.onSurfaceVariant)
            }
            if (page != null) Icon(painterResource(R.drawable.ic_chevron_right), null, Modifier.size(18.dp), tint = colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun Totals(order: Parcel, text: OrderText) {
    @Composable
    fun line(label: Int, amount: String, bold: Boolean = false) = Row(
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        val style = if (bold) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyLarge
        Text(stringResource(label), Modifier.weight(1f), style = style)
        Text(text.money(amount), style = style)
    }
    Column(Modifier.padding(horizontal = 14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (order.itemsTotal.isAmount()) line(R.string.search_group_plants, order.itemsTotal)
        order.shipping?.takeIf { it.isAmount() }?.let { line(R.string.orders_form_shipping, it) }
        line(R.string.orders_total_total, order.total, bold = true)
        order.shippingEach?.let { Muted(stringResource(R.string.orders_shipping_each, text.money(it))) }
    }
}

private fun String.isAmount() = this != "0" && !startsWith('-')

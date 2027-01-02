package app.stikling.orders

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.stikling.LeaveDialog
import app.stikling.Loading
import app.stikling.R
import app.stikling.core.edits.EditQuestion
import app.stikling.core.names.NameSuggester
import app.stikling.core.names.NameSuggestion
import app.stikling.core.orders.OpenOrder
import app.stikling.core.orders.OrderDraft
import app.stikling.core.orders.OrderLineDraft
import app.stikling.core.orders.OrderLineIs
import app.stikling.core.orders.OrderPageData
import app.stikling.core.orders.OrderPageRules
import app.stikling.core.orders.OrderProblem
import app.stikling.edits.NewerVersion
import app.stikling.lowScreen
import app.stikling.plantform.FormHeader
import app.stikling.plantform.GuardForm
import app.stikling.plantform.NameResults
import app.stikling.plantform.Group
import app.stikling.plantform.Notice
import app.stikling.plantform.PickSheet
import app.stikling.plantform.SaveButton
import app.stikling.plantform.SellerBox
import app.stikling.plantform.TextBox
import app.stikling.plantform.findNames
import app.stikling.plantform.Below
import app.stikling.plants.DayField
import app.stikling.plants.ProblemLine
import app.stikling.plants.Retry
import app.stikling.problems.Confirm
import app.stikling.problems.QuietButton
import app.stikling.rooms.Hint
import app.stikling.rooms.LinkButton
import kotlin.uuid.Uuid
import kotlinx.coroutines.delay
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json

private val formSaver = Saver<OpenOrder?, String>({ it?.let { form -> Json.encodeToString(form) } }, { Json.decodeFromString(it) })

internal val OrderProblem.message get() = when (this) {
    OrderProblem.NeedsSeller -> R.string.orders_order_needs_seller
    OrderProblem.ShippingNegative -> R.string.orders_order_shipping_negative
    OrderProblem.ExpectedBeforeOrdered -> R.string.orders_order_expected_before_ordered
    OrderProblem.PriceNegative -> R.string.orders_order_item_price_negative
    OrderProblem.NameNeeded -> R.string.orders_order_item_needs_name
    OrderProblem.GroupedPrice -> R.string.purchase_grouped_price
    OrderProblem.NotANumber -> R.string.plant_form_err_not_number
}

/**
 * The form for an order, or for a new one when [orderId] is null. A new one can start with the [seller] that has this id and
 * with the open [wish] put on it. [formId] is new each time a form is opened. What is typed is
 * kept with the screen, and a sync changes nothing in it.
 */
@Composable
internal fun OrderForm(
    model: OrdersViewModel, orderId: String?, formId: String, backLabel: Int, leave: () -> Unit, saved: (String) -> Unit, deleted: () -> Unit,
    /** Opens the page of a plant that is already on the order. The form keeps what is typed while that page is on top. */
    open: (String) -> Unit = {},
    seller: String? = null, wish: String? = null,
) {
    val data = model.data
    var form by rememberSaveable(stateSaver = formSaver) { mutableStateOf(null) }
    LaunchedEffect(data) {
        if (form != null || data == null || !data.canEdit) return@LaunchedEffect
        // The list can still have the old seller name or lack the line just added from the wishlist.
        val from = if (orderId == null && seller == null && wish == null) data else model.latest() ?: return@LaunchedEffect
        form = OrderPageRules.form(from, model.today, orderId, { Uuid.random().toString() }, seller = seller, wish = wish)
    }
    LaunchedEffect(formId) { model.opened(formId) }
    val job = model.job?.takeIf { it.from == formId }
    val busy = job?.state == OrderWorkState.Busy
    val draft = form?.draft
    val done = when {
        job?.state == OrderWorkState.Done && job.work == OrderWork.Delete -> null
        job?.state == OrderWorkState.Done -> draft?.id
        // Saved just before the app was stopped, so the form came back with an order that is there already
        !busy && draft?.isNew == true && data?.parcel(draft.id) != null -> draft.id
        else -> null
    }
    val gone = job?.state == OrderWorkState.Done && job.work == OrderWork.Delete
    LaunchedEffect(done, gone) { if (gone) deleted() else if (done != null) saved(done) }

    var tries by rememberSaveable { mutableIntStateOf(0) }
    val problems = form?.let(OrderPageRules::errors).orEmpty()
    // A number that can't be read is said at once, the rest once Save was tapped
    val shown = if (tries > 0) problems else problems.filter { it.problem == OrderProblem.NotANumber || it.problem == OrderProblem.GroupedPrice }
    val errorIn = @Composable { field: String -> shown.firstOrNull { it.field == field }?.let { stringResource(it.problem.message) } }
    val save = { form?.let {
        tries++
        if (OrderPageRules.errors(it).isEmpty()) model.save(formId, it) else model.question.hide()
    } ?: Unit }
    // What is typed while a save runs would be lost when the form closes
    val update = { change: (OrderDraft) -> OrderDraft ->
        if (model.job.let { it?.from != formId || it.state == OrderWorkState.Failed || it.state == OrderWorkState.Gone })
            form = form?.let { it.copy(draft = change(it.draft)) }
    }
    val unsaved = done == null && !gone && (form?.changed == true || busy)
    var asking by rememberSaveable { mutableStateOf(false) }
    val back = { if (busy) Unit else if (unsaved) asking = true else leave() }
    BackHandler(enabled = unsaved || busy, onBack = back)
    GuardForm(formId, model.space.id, makes = null, unsaved = if (unsaved) true else if (form != null) false else null, photos = false, leave = leave,
        saving = busy)
    if (asking) LeaveDialog(stay = { asking = false }) {
        asking = false
        leave()
    }
    val low = lowScreen()
    val canSave = data?.canEdit == true && done == null && !gone
    Column(Modifier.fillMaxSize().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        FormHeader(stringResource(if (orderId == null) R.string.orders_form_new_title else R.string.orders_form_edit_title), backLabel, back) {
            if (low && draft != null) SaveButton(busy, false, R.string.act_save, canSave, save, Modifier.heightIn(min = 48.dp))
        }
        when {
            draft == null || data == null -> Column(Modifier.widthIn(max = 660.dp).fillMaxWidth().padding(16.dp)) {
                when {
                    data != null && !data.canEdit -> Text(stringResource(R.string.plant_form_not_allowed))
                    data != null && orderId != null && data.parcel(orderId) == null -> Text(stringResource(R.string.orders_detail_missing))
                    model.failed -> Retry(R.string.plants_failed, model::refresh)
                    else -> Loading(Modifier.padding(16.dp))
                }
            }
            else -> {
                val scroll = rememberScrollState()
                val focus = LocalFocusManager.current
                val top = remember { FocusRequester() }
                var seen by rememberSaveable { mutableIntStateOf(tries) }
                LaunchedEffect(tries) {
                    if (tries == seen) return@LaunchedEffect
                    seen = tries
                    if (problems.isEmpty()) return@LaunchedEffect
                    // The keyboard goes away, and TalkBack comes along to the list on top
                    focus.clearFocus()
                    scroll.animateScrollTo(0)
                    delay(300)
                    try { top.requestFocus() } catch (_: IllegalStateException) { }
                }
                Column(
                    Modifier.weight(1f).widthIn(max = 660.dp).fillMaxWidth().verticalScroll(scroll).padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    if (tries > 0 && problems.isNotEmpty()) Notice(stringResource(R.string.plant_form_errors), Modifier.focusRequester(top).focusable(),
                        problems.map { stringResource(it.problem.message) }.distinct())
                    TheOrder(model, data, form!!, errorIn, update)
                    Items(model, data, draft, errorIn, update, open)
                    if (!draft.isNew && model.question.question != EditQuestion.Deleted) DeleteOrder(model, formId, draft.id, job)
                    NewerVersion(model.question, orderWords(draft, model.today), !busy, onBringBack = save, onLeave = leave)
                }
                val trouble = when (job?.state) {
                    OrderWorkState.Failed -> R.string.plant_form_not_saved.takeIf { job.work == OrderWork.Save }
                    OrderWorkState.Gone -> R.string.orders_gone
                    else -> null
                }
                if (!low || trouble != null) {
                    HorizontalDivider()
                    Column(Modifier.widthIn(max = 660.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        // Read out each time, also when the same thing went wrong again
                        if (trouble != null) key(tries) { ProblemLine(stringResource(trouble)) }
                        if (!low) SaveButton(busy, false, R.string.act_save, canSave, save, Modifier.fillMaxWidth().heightIn(min = 52.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun TheOrder(
    model: OrdersViewModel, data: OrderPageData, form: OpenOrder, errorIn: @Composable (String) -> String?, update: ((OrderDraft) -> OrderDraft) -> Unit,
) {
    val draft = form.draft
    val days = orderText().days
    Group(R.string.orders_form_the_order) {
        SellerBox(draft.seller, data.sellerNames, form.opened.seller, R.string.orders_form_seller_placeholder, R.string.orders_form_seller,
            errorIn("seller")) { typed -> update { it.copy(seller = typed) } }
        val ordered = LocalDate.parse(draft.orderedOn)
        DayField(stringResource(R.string.orders_form_ordered_on), days.picked(ordered, model.today), ordered, model.today, null) { day ->
            update { it.copy(orderedOn = day.toString()) }
        }
        Column {
            val expected = draft.expectedOn?.let(LocalDate::parse)
            DayField(stringResource(R.string.orders_form_expected), expected?.let { days.picked(it, model.today) } ?: stringResource(R.string.plant_form_not_set),
                expected ?: maxOf(ordered, model.today), model.today, null, ordered) { day -> update { it.copy(expectedOn = day.toString()) } }
            Below(errorIn("expectedOn"), stringResource(R.string.orders_form_expected_hint))
            if (expected != null) LinkButton(stringResource(R.string.plant_form_clear), { update { it.copy(expectedOn = null) } })
        }
        TextBox(draft.shipping, { typed -> update { it.copy(shipping = typed) } }, stringResource(R.string.orders_form_shipping), error = errorIn("shipping"),
            keyboard = KeyboardType.Decimal)
        TextBox(draft.notes, { typed -> update { it.copy(notes = typed) } }, stringResource(R.string.act_note_field), lines = 2)
    }
}

@Composable
private fun Items(
    model: OrdersViewModel, data: OrderPageData, draft: OrderDraft, errorIn: @Composable (String) -> String?, update: ((OrderDraft) -> OrderDraft) -> Unit,
    open: (String) -> Unit,
) {
    var added by remember { mutableStateOf<String?>(null) }
    var picking by rememberSaveable { mutableStateOf(false) }
    val language = stringResource(R.string.today_language)
    val plants = draft.lines.filter { it.state == OrderLineIs.Plant }.mapNotNull { it.plantId }
    val covers by produceState(emptyMap<String, String>(), data, plants) { value = model.covers(plants) }
    Group(R.string.orders_form_items) {
        for (line in draft.lines) key(line.id) {
            Item(line, data, model, line.plantId?.let(covers::get), line.id == added, data.plantName(line.plantId) != null,
                errorIn(line.id), { change -> update { it.line(line.id, change) } }, open) { update { it.remove(line.id) } }
            HorizontalDivider()
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LinkButton(stringResource(R.string.orders_form_add_item), {
                val line = OrderLineDraft(Uuid.random().toString())
                added = line.id
                update { it.copy(lines = it.lines + line) }
            })
            if (data.choices(draft.lines).isNotEmpty()) LinkButton(stringResource(R.string.orders_form_add_plant), { picking = true })
        }
    }
    if (picking) PickSheet(stringResource(R.string.orders_form_pick_plant), null, data.choices(draft.lines).map { it.plant.id to it.name }, null, { picking = false }) { id ->
        picking = false
        data.choices(draft.lines).firstOrNull { it.plant.id == id }?.let { plant ->
            val line = OrderPageRules.plantLine(plant, language, Uuid.random().toString())
            update { it.copy(lines = it.lines + line) }
        }
    }
}

@Composable
private fun Item(
    line: OrderLineDraft, data: OrderPageData, model: OrdersViewModel, cover: String?, focused: Boolean, linked: Boolean, error: String?,
    change: ((OrderLineDraft) -> OrderLineDraft) -> Unit, open: (String) -> Unit, remove: () -> Unit,
) {
    val name = data.plantName(line.plantId) ?: line.shown.trim().ifEmpty { stringResource(R.string.orders_order_item_unnamed) }
    val label = stringResource(R.string.orders_form_remove_item, name)
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        if (cover != null) app.stikling.plants.LocalPhoto(
            model.media, model.space, app.stikling.core.plants.PlantPicture(cover, null, null),
            name, Modifier.size(44.dp), inRow = true, revision = model.revision,
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (line.state == OrderLineIs.Waiting) ItemName(line, model.names, focused, change)
            else Column(Modifier.semantics(mergeDescendants = true) {}) {
                if (linked) PlantItemName(name, line.botanical == name) { open("plant:${line.plantId}") }
                else Text(name, style = MaterialTheme.typography.bodyLarge, fontStyle = if (line.botanical == name) FontStyle.Italic else null)
                Hint(stringResource(when (line.state) {
                    OrderLineIs.Cutting -> R.string.orders_form_became_cutting
                    OrderLineIs.MissingPlant -> R.string.orders_state_became_plant_gone
                    OrderLineIs.MissingCutting -> R.string.orders_state_became_cutting_gone
                    OrderLineIs.DidNotCome -> R.string.orders_did_not_come
                    else -> R.string.orders_state_aplant_you_have
                }))
            }
            if (line.state != OrderLineIs.DidNotCome) TextBox(line.price, { typed -> change { it.copy(price = typed) } }, stringResource(R.string.orders_form_item_price),
                Modifier.widthIn(max = 200.dp), keyboard = KeyboardType.Decimal)
            else if (line.price.isNotEmpty()) Hint(stringResource(R.string.orders_form_item_price) + " " + line.price)
            // Said here, since it can be about the name or the price
            if (error != null) Text(error, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium)
        }
        IconButton(remove, Modifier.size(48.dp)) {
            Icon(painterResource(R.drawable.ic_close), label, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** The name of a plant already on the order, which opens its page. The form keeps what is typed while that page is on top. */
@Composable
private fun PlantItemName(name: String, italic: Boolean, open: () -> Unit) {
    Text(
        name,
        Modifier.clickable(role = Role.Button, onClickLabel = stringResource(R.string.orders_form_open_plant, name)) { open() }.heightIn(min = 48.dp),
        style = MaterialTheme.typography.bodyLarge,
        fontStyle = if (italic) FontStyle.Italic else null,
        color = MaterialTheme.colorScheme.primary,
        textDecoration = TextDecoration.Underline,
    )
}

/** One line for the whole name. A picked suggestion fills in genus, species and cultivar, and typing again goes back to what is typed. */
@Composable
private fun ItemName(line: OrderLineDraft, names: NameSuggester?, focused: Boolean, change: ((OrderLineDraft) -> OrderLineDraft) -> Unit) {
    val focus = remember { FocusRequester() }
    val view = remember { BringIntoViewRequester() }
    if (focused) LaunchedEffect(Unit) { focus.requestFocus() }
    var typing by remember { mutableStateOf(false) }
    val typed = line.name.takeIf { typing && line.botanical == null }
    val found by produceState(emptyList<NameSuggestion>(), typed, names) {
        value = if (typed == null || names == null) emptyList() else findNames(names, typed)
    }
    LaunchedEffect(found.isEmpty()) { if (found.isNotEmpty()) view.bringIntoView() }
    Column(Modifier.bringIntoViewRequester(view)) {
        TextBox(line.shown, { text -> change { it.typed(text) } }, stringResource(R.string.orders_form_item_name),
            Modifier.focusRequester(focus).onFocusChanged { typing = it.hasFocus }, example = stringResource(R.string.orders_form_item_name_placeholder),
            correct = false, capitals = KeyboardCapitalization.Words)
        if (found.isNotEmpty()) NameResults(found) { one -> change { it.picked(one) } }
    }
}

@Composable
private fun DeleteOrder(model: OrdersViewModel, formId: String, id: String, job: OrderJob?) {
    var asking by rememberSaveable { mutableStateOf(false) }
    Column {
        QuietButton(stringResource(R.string.orders_form_delete), job?.state != OrderWorkState.Busy, { asking = true }, danger = true)
        if (job?.work == OrderWork.Delete && job.state == OrderWorkState.Failed) ProblemLine(stringResource(R.string.orders_delete_failed))
    }
    if (asking) Confirm(stringResource(R.string.orders_form_delete_confirm), stringResource(R.string.problems_app_delete), {
        asking = false
        model.delete(formId, id)
    }) { asking = false }
}

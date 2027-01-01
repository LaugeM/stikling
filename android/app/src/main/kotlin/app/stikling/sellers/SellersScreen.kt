package app.stikling.sellers

import app.stikling.LocalMenuLabel
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.LocalPinnableContainer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import app.stikling.CollectionView
import app.stikling.LeaveDialog
import app.stikling.Loading
import app.stikling.R
import app.stikling.ShownWhole
import app.stikling.StiklingApplication
import app.stikling.core.sellers.SellerEntry
import app.stikling.core.sellers.SellerKind
import app.stikling.core.sellers.SellerPages
import app.stikling.core.sellers.SellerThing
import app.stikling.core.today.OrderView
import app.stikling.core.storage.RecordSpace
import app.stikling.edits.NewerVersion
import app.stikling.plantform.ChipLabel
import app.stikling.plantform.FormPlace
import app.stikling.plantform.GuardForm
import app.stikling.plantform.GuardFormPlace
import app.stikling.plantform.KeepPage
import app.stikling.plantform.LocalUnsavedForms
import app.stikling.plants.OpenPages
import app.stikling.plants.Retry
import app.stikling.plants.newOrderPage
import app.stikling.problems.BackButton
import app.stikling.problems.SecondaryButton
import app.stikling.rooms.Hint
import app.stikling.rooms.LinkButton
import app.stikling.rooms.Message
import app.stikling.rooms.PickChip
import app.stikling.rooms.SectionLabel
import app.stikling.supplies.wide
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.Json

/** Saved state for the edit form, so a turn of the phone and a stop by Android don't lose it. */
private val sellerDraftSaver = Saver<SellerDraft?, String>(
    { it?.let { draft -> Json.encodeToString(SellerDraft.serializer(), draft) } },
    { Json.decodeFromString(SellerDraft.serializer(), it) },
)

private val sellerModeSaver = Saver<SellerMode, String>(
    { it.name },
    { SellerMode.valueOf(it) },
)

/** The id the edit form of a seller is guarded under. The same seller can be open more than once, at each [depth]. */
internal fun sellerForm(space: RecordSpace, sellerId: String, depth: Int = 0) =
    "seller|${space.id}|$sellerId" + if (depth == 0) "" else "|$depth"

// A seller can open another seller through a cutting or an order. Each keeps its own load and form.
private val LocalSellerDepth = compositionLocalOf { 0 }

internal fun sellersViewModelKey(space: RecordSpace, depth: Int = 0) =
    "sellers|${space.owner.name}|${space.id}" + if (depth == 0) "" else "|$depth"

/** The sellers pages, opened from More or Supplies. */
@Composable
internal fun SellersScreen(
    collection: CollectionView, onBack: () -> Unit, fromSupplies: Boolean = true, initialSeller: String? = null,
    detailBackLabel: Int = R.string.promises_sellers_supplies_seller_back,
) {
    val app = LocalContext.current.applicationContext as StiklingApplication
    val resources = LocalResources.current
    val language = stringResource(R.string.today_language)
    val text = remember(resources, language) { SellersText(resources, language) }
    val depth = LocalSellerDepth.current
    val model: SellersViewModel = viewModel(key = sellersViewModelKey(collection.space, depth), factory = SellersViewModel.Factory)
    val sync by app.sync.state.collectAsStateWithLifecycle()
    val active = sync.active?.takeIf { it.space == collection.space }

    // The open seller, or null for the list. The pages opened from a seller, the last one shown.
    var openSellerId by rememberSaveable(initialSeller) { mutableStateOf(initialSeller) }
    var openPages by rememberSaveable { mutableStateOf(emptyList<String>()) }
    // The seller whose form has something typed in it that isn't saved, also while a page covers it
    var typedIn by rememberSaveable { mutableStateOf<String?>(null) }
    val holder = rememberSaveableStateHolder()
    val load = { model.load(collection, language, openSellerId) }
    LaunchedEffect(collection, active, openSellerId, language) {
        load()
    }

    GuardFormPlace(FormPlace.More)

    // A seller that is merged or deleted takes its form with it, so no tap asks about it. The
    // pages opened from it stay as they are, and Back leads to what is open underneath by then.
    val guard = LocalUnsavedForms.current
    fun drop(sellerId: String) {
        holder.removeState("seller|$sellerId")
        guard?.forget(sellerForm(collection.space, sellerId, depth))
        if (typedIn == sellerId) typedIn = null
        if (model.question.form == sellerId) model.question.clear()
    }

    val pages = model.data(collection.space, openSellerId)

    // A merge or delete that ended acts once. A save is for the seller's own form.
    val done = model.done
    val formHidden = openPages.isNotEmpty() || pages == null
    LaunchedEffect(done, openSellerId, formHidden) {
        if (done == null) return@LaunchedEffect
        if (done.action == SellerAction.Saved && done.targetId == null) {
            // The form can't take it while it isn't drawn, and what was typed in it is stored
            if (formHidden || done.sellerId != openSellerId) {
                guard?.forget(sellerForm(collection.space, done.sellerId, depth))
                if (typedIn == done.sellerId) typedIn = null
            }
            return@LaunchedEffect
        }
        model.clearDone()
        drop(done.sellerId)
        // Another one is open by now: read it again, since what it shows may have changed
        if (done.sellerId != openSellerId) {
            load()
            return@LaunchedEffect
        }
        // The target after a merge or a save that went to it, and the list after a delete
        openSellerId = done.targetId
    }

    // A seller that was merged opens the one it was merged into. Done here, where the open
    // seller is known, so a late reading of the old id cannot close the target. What is typed stays
    // where it is, and Save puts it onto the target and opens that.
    val redirect = pages?.redirect
    LaunchedEffect(redirect, openSellerId) {
        val old = openSellerId
        if (redirect != null && redirect != old && (old == null || typedIn != old)) {
            if (old != null) drop(old)
            openSellerId = redirect
        }
    }

    // A seller deleted on another device has no form to ask about, also while a page covers it,
    // unless something is typed in it, which Save then asks about
    val gone = pages != null && pages.redirect == null && pages.detail == null
    LaunchedEffect(gone, openSellerId) {
        if (gone) openSellerId?.takeIf { it != typedIn }?.let { guard?.forget(sellerForm(collection.space, it, depth)) }
    }

    var askingUndrawn by rememberSaveable(openSellerId) { mutableStateOf(false) }
    // A seller that is left starts over the next time
    fun leaveSeller(sellerId: String) {
        drop(sellerId)
        openSellerId = null
        if (initialSeller != null) onBack()
    }
    val back: () -> Unit = {
        model.clearProblem()
        val id = openSellerId
        if (openPages.isNotEmpty()) openPages = openPages.dropLast(1)
        else if (id == null) onBack()
        // Before the form is drawn, only the guard knows that something was typed in it
        else if (pages == null && guard?.knows(sellerForm(collection.space, id, depth)) == true) askingUndrawn = true
        else leaveSeller(id)
    }
    BackHandler(onBack = back)
    if (askingUndrawn) LeaveDialog(stay = { askingUndrawn = false }) {
        askingUndrawn = false
        openSellerId?.let(::leaveSeller)
    }

    if (openPages.isNotEmpty()) {
        CompositionLocalProvider(LocalSellerDepth provides depth + 1) {
            OpenPages(app, collection, openPages, R.string.back) { openPages = it }
        }
        return
    }

    val openId = openSellerId
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        when {
            model.failed && pages == null -> Retry(R.string.supplies_failed, load)
            pages == null -> Loading(Modifier.padding(32.dp))
            openId == null -> holder.KeepPage("list") {
                SellersList(pages, text, back, fromSupplies) { id ->
                    model.clearProblem()
                    openSellerId = id
                }
            }
            else -> holder.KeepPage("seller|$openId") {
                SellerDetail(pages, text, model, collection, openId, active?.canEdit == true,
                    backLabel = detailBackLabel,
                    typed = { if (it) typedIn = openId else if (typedIn == openId) typedIn = null }, back,
                    openPlant = { openPages = listOf("plant:$it") },
                    openPropagation = { openPages = listOf("propagation:$it") },
                    openOrder = { openPages = listOf("order:$it") },
                    newOrder = { openPages = listOf(newOrderPage(openId)) })
            }
        }
    }
}

/** The list of sellers, with the way back, the heading and the intro inside one scrolling list. */
@Composable
private fun SellersList(
    pages: SellerPages,
    text: SellersText,
    back: () -> Unit,
    fromSupplies: Boolean,
    open: (String) -> Unit,
) {
    LazyVerticalGrid(
        GridCells.Adaptive(320.dp),
        Modifier.widthIn(max = 1240.dp).fillMaxSize().imePadding(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        wide { Row { BackButton(stringResource(if (fromSupplies) R.string.promises_sellers_supplies_back_to_supplies else LocalMenuLabel.current), back) } }
        wide {
            Text(stringResource(R.string.promises_sellers_supplies_sellers_title),
                Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineLarge)
        }
        wide { Hint(stringResource(R.string.promises_sellers_supplies_sellers_intro)) }
        val list = pages.list
        if (list.isEmpty()) {
            wide {
                Column(Modifier.fillMaxWidth().padding(vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.promises_sellers_supplies_sellers_empty_title),
                        style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.promises_sellers_supplies_sellers_empty_hint),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        } else {
            wide { SectionLabel(stringResource(R.string.promises_sellers_supplies_sellers_your)) }
            items(list, key = { it.seller.id }) { entry ->
                SellerRow(entry, text, open)
            }
        }
    }
}

/** One seller on the list: the name, the kind and how many plants and propagations. */
@Composable
private fun SellerRow(entry: SellerEntry, text: SellersText, open: (String) -> Unit) {
    Surface(
        onClick = { open(entry.seller.id) },
        Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics { role = Role.Button },
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(entry.seller.name, style = MaterialTheme.typography.titleMedium)
            Text(text.used(entry), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** One seller: the numbers, the plants and propagations, the orders, and for an editor the form. */
@Composable
private fun SellerDetail(
    pages: SellerPages,
    text: SellersText,
    model: SellersViewModel,
    collection: CollectionView,
    sellerId: String,
    canEdit: Boolean,
    backLabel: Int,
    /** Hears whether something is typed that isn't saved. */
    typed: (Boolean) -> Unit,
    back: () -> Unit,
    openPlant: (String) -> Unit,
    openPropagation: (String) -> Unit,
    openOrder: (String) -> Unit,
    newOrder: () -> Unit,
) {
    val detail = pages.detail
    val entry = detail?.entry
    val today = model.clock.now().toLocalDateTime(model.zone).date
    val guard = LocalUnsavedForms.current
    val formId = sellerForm(collection.space, sellerId, LocalSellerDepth.current)

    // What is typed, kept through a turn of the phone and a stop by Android
    var draft by rememberSaveable(sellerId, stateSaver = sellerDraftSaver) { mutableStateOf<SellerDraft?>(null) }
    var mode by rememberSaveable(sellerId, stateSaver = sellerModeSaver) { mutableStateOf(SellerMode.None) }
    var mergeTarget by rememberSaveable(sellerId) { mutableStateOf<String?>(null) }
    var nameError by rememberSaveable(sellerId) { mutableStateOf(false) }
    var pickAnother by rememberSaveable(sellerId) { mutableStateOf(false) }
    var asking by rememberSaveable(sellerId) { mutableStateOf(false) }
    var askingMerge by rememberSaveable(sellerId) { mutableStateOf(false) }

    // The draft opens from what is stored, and a new reading replaces it when nothing is typed.
    // After a save it starts again from what is stored, as on the web. The fields are locked until
    // that has been read, so nothing typed can be lost by it.
    val saved = model.done?.takeIf { it.sellerId == sellerId && it.action == SellerAction.Saved && it.targetId == null }
    LaunchedEffect(detail, saved) {
        if (detail == null) {
            // It was deleted or merged elsewhere. What is typed stays, for Save to ask about.
            if (draft?.changed == false) draft = null
            return@LaunchedEffect
        }
        val e = detail.entry
        val stored = OpenedSeller(e.seller.name, e.kind, e.notes, detail.row)
        val fresh = SellerDraft(sellerId, stored, e.seller.name, e.kind, e.notes.orEmpty())
        val current = draft
        when {
            saved != null -> {
                model.clearDone()
                draft = fresh
            }
            current == null -> draft = fresh
            current.name.trim() == e.seller.name && current.kind == e.kind &&
                current.notes.trim() == e.notes.orEmpty() -> {
                // What would be saved is what is stored already, so leaving has nothing to ask about
                if (current.opened != stored) draft = current.copy(opened = stored)
            }
            !current.changed -> {
                model.question.clear()
                draft = fresh
            }
            // Kept from before the app remembered the whole seller
            current.opened.row == null -> draft = current.copy(opened = current.opened.copy(row = detail.row))
            // Something is typed that differs from what is stored: the draft stays
        }
    }

    val current = draft
    val changed = current?.changed == true
    val editable = detail?.editable ?: canEdit
    // Told right away and not a frame later, since a merge can be read in the same frame and would take the form with it
    val change = { next: SellerDraft ->
        draft = next
        typed(next.changed)
    }
    LaunchedEffect(sellerId) { model.question.opened(sellerId) }
    // The draft is read into the form after it is drawn, so before that nothing is known
    LaunchedEffect(changed, current == null) { if (current != null || detail == null) typed(changed) }
    val leaveForm = {
        guard?.forget(formId)
        draft = null
        mode = SellerMode.None
        asking = false
        back()
    }
    val closeForm = {
        if (model.busy) Unit
        else if (changed) asking = true
        else leaveForm()
    }
    if (current != null && editable) {
        GuardForm(formId, collection.space.id, makes = null, unsaved = changed || model.busy,
            photos = false, leave = leaveForm, saving = model.busy)
        // Back from the form asks before what was changed is dropped, and does nothing while a save runs
        BackHandler { closeForm() }
    }
    if (asking) LeaveDialog(stay = { asking = false }) { leaveForm() }
    val merge: () -> Unit = { mergeTarget?.let { model.merge(sellerId, it) } }
    // The merge takes the form with it, so what was typed is asked about first
    if (askingMerge) LeaveDialog(stay = { askingMerge = false }) {
        askingMerge = false
        merge()
    }

    // The error is beside the button that was tapped, and brought into view when it comes
    val problem = model.problem?.takeIf { it.sellerId == sellerId }
    val errorRequester = remember { BringIntoViewRequester() }
    LaunchedEffect(problem, pickAnother) {
        if (problem != null) errorRequester.bringIntoView()
    }

    // A seller picked to merge into that is gone is no longer picked
    val pickedGone = detail != null && mergeTarget != null &&
        detail.mergeChoices.none { it.seller.id == mergeTarget }
    LaunchedEffect(pickedGone, problem) {
        if (pickedGone || problem?.targetGone == true) {
            mergeTarget = null
            pickAnother = true
        }
    }

    // Where Save goes when the name is empty
    val nameFocus = remember { FocusRequester() }
    // An open keyboard would cover the questions at the bottom
    val focus = LocalFocusManager.current
    val nameView = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    val save: () -> Unit = {
        val name = current?.savedName
        if (current != null && name == null) {
            nameError = true
            nameFocus.requestFocus()
            scope.launch { nameView.bringIntoView() }
        } else if (current != null) {
            nameError = false
            model.save(sellerId, name, current.kind, current.notes.trim().ifEmpty { null }, current.opened)
        }
    }

    LazyColumn(
        Modifier.widthIn(max = 600.dp).fillMaxSize().imePadding(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            BackButton(stringResource(backLabel),
                if (current != null && editable) closeForm else back)
        }
        if (detail == null || entry == null) {
            // With something typed the form is still here, under the name the seller had
            if (current != null && editable) item {
                Text(current.opened.name.orEmpty(), Modifier.semantics { heading() },
                    style = MaterialTheme.typography.headlineLarge)
            } else item {
                Text(stringResource(R.string.promises_sellers_supplies_seller_missing),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            item {
                Text(entry.seller.name, Modifier.semantics { heading() },
                    style = MaterialTheme.typography.headlineLarge)
                val kindAndNotes = listOfNotNull(text.kind(entry.kind),
                    entry.notes?.takeIf { it.isNotBlank() }).joinToString(" · ")
                Text(kindAndNotes, style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            item { SectionLabel(stringResource(R.string.promises_sellers_supplies_seller_how_they_did)) }
            val numbers = text.howTheyDid(detail, today)
            if (numbers.isEmpty()) {
                item {
                    Text(stringResource(R.string.promises_sellers_supplies_seller_nothing_yet),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                for ((label, value) in numbers) item {
                    // Two columns, so a long value wraps under itself, read out as one
                    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(label, Modifier.weight(2f), style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(value, Modifier.weight(3f), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }

            if (detail.plants.isNotEmpty()) {
                item { SectionLabel(stringResource(R.string.promises_sellers_supplies_seller_plants)) }
                items(detail.plants, key = { "plant:${it.id}" }) { thing ->
                    ThingRow(thing, text, { openPlant(thing.id) })
                }
            }
            if (detail.batches.isNotEmpty()) {
                item { SectionLabel(stringResource(R.string.promises_sellers_supplies_seller_propagations)) }
                items(detail.batches, key = { "propagation:${it.id}" }) { thing ->
                    ThingRow(thing, text, { openPropagation(thing.id) })
                }
            }

            item { SectionLabel(stringResource(R.string.promises_sellers_orders_seller_orders)) }
            if (detail.orders.isEmpty()) {
                item {
                    Text(stringResource(R.string.promises_sellers_orders_seller_no_orders),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                for (order in detail.orders) item { OrderRow(order, text, today) { openOrder(order.order.id) } }
            }
            if (detail.editable) {
                item { SecondaryButton(stringResource(R.string.orders_list_new), true, newOrder) }
            }
        }

        // The form and the tidy up are only for the one who may edit
        if (editable && current != null) {
            item { HorizontalDivider(Modifier.padding(vertical = 8.dp)) }
            item { SectionLabel(stringResource(R.string.promises_sellers_supplies_seller_about)) }
            // One item, so the name box is there to go to when Save is tapped far below it
            item(key = "form") {
                // Kept while something is asked, so scrolling back to the question isn't taken for a new one
                val pins = LocalPinnableContainer.current
                val asks = model.question.question != null
                DisposableEffect(pins, asks) {
                    val pinned = if (asks) pins?.pin() else null
                    onDispose { pinned?.release() }
                }
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(Modifier.bringIntoViewRequester(nameView)) {
                        OutlinedTextField(
                            value = current.name,
                            onValueChange = {
                                if (!model.busy) {
                                    change(current.copy(name = it))
                                    nameError = false
                                }
                            },
                            Modifier.fillMaxWidth().focusRequester(nameFocus),
                            label = { Text(stringResource(R.string.promises_sellers_supplies_name)) },
                            singleLine = true,
                            enabled = !model.busy,
                            isError = nameError,
                        )
                        if (nameError) {
                            Message(stringResource(R.string.promises_sellers_supplies_seller_needs_name),
                                error = true)
                        }
                        Hint(stringResource(R.string.promises_sellers_supplies_seller_rename_hint))
                    }
                    Column {
                        ChipLabel(stringResource(R.string.promises_sellers_supplies_what_it_is))
                        val group = stringResource(R.string.promises_sellers_supplies_what_it_is)
                        FlowRow(Modifier.fillMaxWidth().selectableGroup().semantics { contentDescription = group },
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (kind in SellerKind.entries) {
                                PickChip(text.kind(kind), current.kind == kind,
                                    { if (!model.busy) change(current.copy(kind = kind)) }, enabled = !model.busy)
                            }
                        }
                    }
                    OutlinedTextField(
                        value = current.notes,
                        onValueChange = { if (!model.busy) change(current.copy(notes = it)) },
                        Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.promises_sellers_supplies_notes)) },
                        minLines = 2,
                        enabled = !model.busy,
                    )
                    NewerVersion(model.question, sellerWords(text), enabled = !model.busy, onBringBack = save, onLeave = leaveForm)
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Button(
                            onClick = save,
                            Modifier.heightIn(min = 48.dp),
                            enabled = !model.busy,
                        ) {
                            Text(stringResource(R.string.promises_sellers_supplies_save_changes))
                        }
                        if (problem != null && problem.action == SellerAction.Saved) {
                            Message(stringResource(if (problem.gone) R.string.promises_sellers_supplies_seller_gone
                                else R.string.act_save_failed), error = true,
                                modifier = Modifier.bringIntoViewRequester(errorRequester))
                        }
                    }
                }
            }

            if (detail != null && entry != null) {
                item { SectionLabel(stringResource(R.string.promises_sellers_supplies_seller_tidy)) }
                when (mode) {
                    SellerMode.Merging -> item {
                        ShownWhole {
                            ChipLabel(stringResource(R.string.promises_sellers_supplies_seller_merge_into))
                            val group = stringResource(R.string.promises_sellers_supplies_seller_merge_into)
                            FlowRow(Modifier.fillMaxWidth().selectableGroup().semantics { contentDescription = group },
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                for (other in detail.mergeChoices) {
                                    PickChip(other.seller.name, mergeTarget == other.seller.id, {
                                        mergeTarget = other.seller.id
                                        pickAnother = false
                                        model.clearProblem()
                                    }, enabled = !model.busy)
                                }
                            }
                            Hint(stringResource(R.string.promises_sellers_supplies_seller_merge_hint, entry.seller.name))
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(
                                        onClick = { if (changed) askingMerge = true else merge() },
                                        Modifier.heightIn(min = 48.dp),
                                        enabled = !model.busy && mergeTarget != null && !pickedGone,
                                    ) {
                                        Text(stringResource(R.string.promises_sellers_supplies_seller_merge))
                                    }
                                    LinkButton(stringResource(R.string.cancel), { mode = SellerMode.None }, enabled = !model.busy)
                                }
                                if (pickAnother) {
                                    Message(stringResource(R.string.promises_sellers_supplies_seller_pick_another),
                                        error = true, modifier = Modifier.bringIntoViewRequester(errorRequester))
                                } else if (problem != null && problem.action == SellerAction.Merged && !problem.targetGone) {
                                    Message(stringResource(if (problem.gone) R.string.promises_sellers_supplies_seller_gone
                                        else R.string.act_save_failed), error = true,
                                        modifier = Modifier.bringIntoViewRequester(errorRequester))
                                }
                            }
                        }
                    }
                    SellerMode.Deleting -> item {
                        ShownWhole {
                            Text(stringResource(R.string.promises_sellers_supplies_seller_delete_confirm, entry.seller.name))
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                // One question for both: deleting also drops what was typed
                                if (changed) Text(stringResource(R.string.plant_form_leave_text))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    TextButton(
                                        onClick = { model.remove(sellerId, sellerId) },
                                        Modifier.heightIn(min = 48.dp),
                                        enabled = !model.busy,
                                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                                    ) {
                                        Text(stringResource(R.string.plant_page_delete_yes))
                                    }
                                    LinkButton(stringResource(R.string.cancel), { mode = SellerMode.None }, enabled = !model.busy)
                                }
                                if (problem != null && problem.action == SellerAction.Deleted) {
                                    Message(stringResource(if (problem.gone) R.string.promises_sellers_supplies_seller_gone
                                        else R.string.act_save_failed), error = true,
                                        modifier = Modifier.bringIntoViewRequester(errorRequester))
                                }
                            }
                        }
                    }
                    SellerMode.None -> item {
                        val deleteLabel = stringResource(R.string.plant_page_delete_yes)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (detail.mergeChoices.isNotEmpty()) {
                                LinkButton(stringResource(R.string.promises_sellers_supplies_seller_merge_link),
                                    {
                                        focus.clearFocus()
                                        mode = SellerMode.Merging
                                        mergeTarget = null
                                        pickAnother = false
                                        model.clearProblem()
                                    }, enabled = !model.busy)
                            }
                            LinkButton(deleteLabel,
                                { focus.clearFocus(); mode = SellerMode.Deleting }, enabled = !model.busy,
                                modifier = Modifier.semantics {
                                    contentDescription = "$deleteLabel ${entry.seller.name}"
                                })
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OrderRow(order: OrderView, text: SellersText, today: LocalDate, open: () -> Unit) {
    val (state, count) = text.order(order, today)
    Surface(
        onClick = open,
        Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics { role = Role.Button },
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(state, style = MaterialTheme.typography.titleMedium)
            Text(count, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** A plant or propagation from the seller, with its note, opening its own page. */
@Composable
private fun ThingRow(thing: SellerThing, text: SellersText, open: () -> Unit) {
    val note = text.thingNote(thing)
    Surface(
        onClick = open,
        Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics { role = Role.Button },
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(thing.name, style = MaterialTheme.typography.titleMedium)
            if (note != null) {
                Text(note, style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

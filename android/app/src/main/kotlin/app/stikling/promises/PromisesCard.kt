package app.stikling.promises

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.stikling.CollectionView
import app.stikling.OutlineButton
import app.stikling.R
import app.stikling.core.model.PromiseOf
import app.stikling.core.model.PromiseState
import app.stikling.core.promises.PromiseCard
import app.stikling.core.promises.PromiseCardRow
import app.stikling.plants.Meta
import app.stikling.rooms.LinkButton
import kotlinx.datetime.LocalDate

/** The state of a promise, in the words of the language. */
@Composable
internal fun promiseStateText(state: PromiseState?): String = stringResource(when (state) {
    PromiseState.Asked -> R.string.promises_sellers_promises_state_asked
    PromiseState.Reserved -> R.string.promises_sellers_promises_state_reserved
    PromiseState.HandedOver -> R.string.promises_sellers_promises_state_handed_over
    PromiseState.Sold -> R.string.promises_sellers_promises_state_sold
    PromiseState.OwedBack -> R.string.promises_sellers_promises_state_owed_back
    PromiseState.Dropped -> R.string.promises_sellers_promises_state_dropped
    null -> R.string.promises_sellers_promises_state_reserved
})

/** How many, in the words for what it is. A whole plant is one thing, so it says nothing. */
@Composable
internal fun promiseCountText(row: PromiseCardRow): String? {
    val count = row.promise.count ?: return null
    return when (row.promise.of) {
        PromiseOf.Propagation -> pluralStringResource(R.plurals.promises_sellers_promises_count_cuttings, count, count)
        PromiseOf.SeedLot -> pluralStringResource(R.plurals.promises_sellers_promises_count_seeds, count, count)
        PromiseOf.Pollen -> pluralStringResource(R.plurals.promises_sellers_promises_count_portions, count, count)
        else -> null
    }
}

/** A stored price as it reads in the person's language, with the decimal sign it uses. */
internal fun displayPrice(stored: String, danish: Boolean): String =
    if (danish) stored.replace('.', ',') else stored

/** The note about what handing over does to the plant or the batch underneath, in a sentence. */
@Composable
internal fun handOverNote(row: PromiseCardRow): String {
    val count = row.handOverCount
    return when (row.promise.of) {
        PromiseOf.Propagation -> stringResource(R.string.promises_sellers_promises_prop_hand_over,
            pluralStringResource(R.plurals.promises_sellers_promises_count_cuttings, count, count))
        PromiseOf.Plant -> stringResource(R.string.promises_sellers_promises_plant_hand_over, row.promise.to.orEmpty())
        else -> stringResource(R.string.promises_sellers_promises_lot_hand_over)
    }
}

/**
 * The card of what is promised to someone from a plant, a batch of cuttings, a seed lot or pollen.
 * Each promise is a row with who, how many, price, state, note and day, and for the one who may edit
 * the buttons the row allows. The sheets for the form, the hand over and the delete are here too.
 */
@Composable
internal fun PromisesCard(
    card: PromiseCard,
    model: PromisesViewModel,
    view: CollectionView,
    danish: Boolean,
    today: LocalDate,
    modifier: Modifier = Modifier,
) {
    if (!card.visible) return
    // The open sheet: "new", "edit:<id>", "handover:<id>" or "delete:<id>"
    var sheet by rememberSaveable(card.subjectId) { mutableStateOf<String?>(null) }
    // What was typed in the form, kept through a turn of the phone
    var draft by rememberSaveable(card.subjectId, stateSaver = PromiseDraft.Saver) { mutableStateOf<PromiseDraft?>(null) }
    var paid by rememberSaveable(card.subjectId) { mutableStateOf(false) }

    // A write that ended closes the sheet it was sent from
    val done = model.done
    LaunchedEffect(done) {
        if (done == null) return@LaunchedEffect
        model.clearDone()
        sheet = null
        draft = null
    }

    // The plant's menu asked for the form
    LaunchedEffect(model.formRequested) {
        if (!model.formRequested) return@LaunchedEffect
        model.clearFormRequest()
        sheet = "new"
        draft = PromiseDraft.new()
    }

    val problem = model.problem

    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.promises_sellers_promises_heading),
                Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)

            // A hand over that only partly saved says so on the card, as the web does
            val partly = done?.takeIf { it.partlySaved }
            if (partly != null) {
                val row = card.rows.firstOrNull { it.promise.id == partly.promiseId }
                Text(stringResource(R.string.promises_sellers_promises_partly_saved, row?.promise?.to.orEmpty()),
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = MaterialTheme.colorScheme.error)
            }

            if (card.rows.isEmpty()) {
                Text(stringResource(R.string.promises_sellers_promises_empty_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                for ((index, row) in card.rows.withIndex()) {
                    if (index > 0) HorizontalDivider()
                    PromiseRow(row, card, model, view, danish,
                        openForm = { sheet = "edit:${row.promise.id}"; draft = PromiseDraft.of(row, danish) },
                        openHandOver = { sheet = "handover:${row.promise.id}"; paid = false },
                        openDelete = { sheet = "delete:${row.promise.id}" })
                }
            }

            if (card.mayAdd) {
                OutlineButton({
                    sheet = "new"
                    draft = PromiseDraft.new()
                }, Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.promises_sellers_promises_add))
                }
            }
        }
    }

    // The sheets, outside the card so they sit above it
    val which = sheet
    if (which != null) {
        val id = which.substringAfter(':', "")
        val row = card.rows.firstOrNull { it.promise.id == id }
        when {
            which == "new" || which.startsWith("edit:") -> {
                val current = draft
                if (current != null) {
                    PromiseFormSheet(
                        card = card,
                        draft = current,
                        editing = which.startsWith("edit:"),
                        danish = danish,
                        busy = model.busy,
                        problem = problem?.takeIf { it.action == PromiseAction.Saved },
                        change = { draft = it },
                        close = { sheet = null; draft = null; model.clearProblem() },
                        submit = { model.save(view, card, current.toCardDraft(danish), row) },
                    )
                }
            }
            which.startsWith("handover:") && row != null -> {
                PromiseHandOverSheet(
                    row = row,
                    danish = danish,
                    paid = paid,
                    busy = model.busy,
                    problem = problem?.takeIf { it.action == PromiseAction.HandedOver },
                    setPaid = { paid = it },
                    close = { sheet = null; model.clearProblem() },
                    submit = { model.handOver(view, card, row, paid) },
                )
            }
            which.startsWith("delete:") && row != null -> {
                PromiseDeleteDialog(
                    row = row,
                    busy = model.busy,
                    problem = problem?.takeIf { it.action == PromiseAction.Deleted },
                    close = { sheet = null; model.clearProblem() },
                    submit = { model.remove(view, card, row, row.promise.id) },
                )
            }
            else -> LaunchedEffect(which) { sheet = null }
        }
    }
}

/** One promise on the card: who, how many, price, state, note and day, and the buttons it allows. */
@Composable
private fun PromiseRow(
    row: PromiseCardRow,
    card: PromiseCard,
    model: PromisesViewModel,
    view: CollectionView,
    danish: Boolean,
    openForm: () -> Unit,
    openHandOver: () -> Unit,
    openDelete: () -> Unit,
) {
    val promise = row.promise
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        // Who, how many, price and state on one line that wraps
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(promise.to.orEmpty(), style = MaterialTheme.typography.titleMedium)
            promiseCountText(row)?.let { Text("· $it", style = MaterialTheme.typography.bodyMedium) }
            row.price?.let {
                Text("· " + stringResource(R.string.promises_sellers_promises_price_line, displayPrice(it, danish)),
                    style = MaterialTheme.typography.bodyMedium)
            }
            Text(promiseStateText(promise.state), style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        row.note?.takeIf { it.isNotBlank() }?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Meta(promise.madeOn.toString())

        // The buttons, each only when the row allows it
        if (row.canHandOver || row.canDrop || row.canEdit || row.canDelete) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (row.canHandOver) {
                    LinkButton(stringResource(R.string.promises_sellers_promises_hand_over), openHandOver,
                        enabled = !model.busy, modifier = Modifier.heightIn(min = 48.dp))
                }
                if (row.canDrop) {
                    LinkButton(stringResource(R.string.promises_sellers_promises_drop), {
                        model.drop(view, card, row)
                    }, enabled = !model.busy, modifier = Modifier.heightIn(min = 48.dp))
                }
                if (row.canEdit) {
                    LinkButton(stringResource(R.string.rooms_edit), openForm,
                        enabled = !model.busy, modifier = Modifier.heightIn(min = 48.dp))
                }
                if (row.canDelete) {
                    LinkButton(stringResource(R.string.plant_page_delete_yes), openDelete,
                        enabled = !model.busy, modifier = Modifier.heightIn(min = 48.dp))
                }
            }
        }
    }
}

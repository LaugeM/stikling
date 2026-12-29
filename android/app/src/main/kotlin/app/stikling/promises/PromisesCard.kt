package app.stikling.promises

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.stikling.OutlineButton
import app.stikling.R
import app.stikling.core.model.PromiseOf
import app.stikling.core.model.PromiseState
import app.stikling.core.promises.PromiseCardLoader
import app.stikling.core.promises.PromiseCardRow
import app.stikling.core.sync.CollectionRole
import app.stikling.plantform.GuardForm
import app.stikling.plants.DiaryText
import app.stikling.plants.Meta
import app.stikling.plants.ProblemLine
import app.stikling.rooms.LinkButton
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.time.Clock
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/** The state of a promise, in the words of the language. */
@Composable
internal fun promiseStateText(state: PromiseState?): String = stringResource(promiseStateName(state))

internal fun promiseStateName(state: PromiseState?): Int = when (state) {
    PromiseState.Asked -> R.string.promises_sellers_promises_state_asked
    PromiseState.Reserved -> R.string.promises_sellers_promises_state_reserved
    PromiseState.HandedOver -> R.string.promises_sellers_promises_state_handed_over
    PromiseState.Sold -> R.string.promises_sellers_promises_state_sold
    PromiseState.OwedBack -> R.string.promises_sellers_promises_state_owed_back
    PromiseState.Dropped -> R.string.promises_sellers_promises_state_dropped
    // A state a newer version wrote
    null -> R.string.promises_sellers_promises_state_unknown
}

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

/** A price as the card says it, with at most two decimals, as the web does. */
internal fun cardPrice(stored: String, danish: Boolean): String =
    displayPrice(BigDecimal(stored).setScale(2, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString(), danish)

/** The note about what handing over does to the plant or the batch underneath, in a sentence. */
@Composable
internal fun handOverNote(row: PromiseCardRow): String {
    val count = row.handOverCount
    return when (row.promise.of) {
        PromiseOf.Propagation -> stringResource(R.string.promises_sellers_promises_prop_hand_over, count)
        PromiseOf.Plant -> stringResource(R.string.promises_sellers_promises_plant_hand_over, row.promise.to.orEmpty())
        else -> stringResource(R.string.promises_sellers_promises_lot_hand_over)
    }
}

/**
 * The card of what is promised to someone from a plant, a batch of cuttings, a seed lot or pollen.
 * Each promise is a row with who, how many, price, state, note and day, and for the one who may edit
 * the buttons the row allows.
 */
@Composable
internal fun PromisesCard(promises: Promises, modifier: Modifier = Modifier) {
    val model = promises.model ?: return
    val card = promises.card?.takeIf { it.visible } ?: return
    val language = stringResource(R.string.today_language)
    val danish = language == "da"
    val resources = LocalResources.current
    val words = remember(resources, language) { DiaryText(resources, language) }
    val today = Clock.System.now().toLocalDateTime(model.zone).date

    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.promises_sellers_promises_heading),
                Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)

            // A hand over that only partly saved says so on the card, as the web does
            model.partly?.let {
                ProblemLine(stringResource(R.string.promises_sellers_promises_partly_saved, it))
            }
            // A drop has no sheet to say why it was refused
            model.problem?.takeIf { it.action == PromiseAction.Dropped }?.let {
                ProblemLine(promiseProblemText(it))
            }

            if (card.rows.isEmpty()) {
                Text(stringResource(R.string.promises_sellers_promises_empty_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                for ((index, row) in card.rows.withIndex()) {
                    if (index > 0) HorizontalDivider()
                    PromiseRow(row, words.date(row.promise.madeOn, today), danish, model.busy,
                        handOver = { promises.open("handover", row) },
                        drop = { model.drop(card, row) },
                        edit = { promises.open("edit", row, PromiseDraft.of(row, danish)) },
                        delete = { promises.open("delete", row) })
                }
            }

            if (card.mayAdd) {
                OutlineButton({ promises.open("new", form = PromiseDraft.new()) },
                    Modifier.heightIn(min = 48.dp), enabled = !model.busy) {
                    Text(stringResource(R.string.promises_sellers_promises_add))
                }
            }
        }
    }
}

/**
 * The form, the hand over and the delete, and what reads the card. A page draws this outside its
 * list, so it is there also when the card is hidden or scrolled away.
 */
@Composable
internal fun PromisesSheets(promises: Promises) {
    LoadPromises(promises)
    val model = promises.model ?: return
    // A turn of the phone doesn't leave the page
    val activity = LocalActivity.current
    DisposableEffect(model) { onDispose { if (activity?.isChangingConfigurations != true) model.leftPage() } }
    // The menu asked for the form, and there is nothing to open it on
    if (model.formRequested && model.unread && promises.card == null) {
        AlertDialog(
            onDismissRequest = model::clearFormRequest,
            confirmButton = { TextButton(model::clearFormRequest) { Text(stringResource(android.R.string.ok)) } },
            text = { Text(stringResource(R.string.promises_sellers_promises_load_failed)) },
            containerColor = MaterialTheme.colorScheme.surface,
        )
    }
    val card = promises.card ?: return
    val danish = stringResource(R.string.today_language) == "da"

    // A write that ended closes the sheet it was sent from
    val done = model.done
    LaunchedEffect(done) {
        if (done == null) return@LaunchedEffect
        val from = when (done) {
            PromiseAction.Saved -> listOf("new", "edit")
            PromiseAction.HandedOver -> listOf("handover")
            PromiseAction.Deleted -> listOf("delete")
            PromiseAction.Dropped -> emptyList()
        }
        if (promises.sheet.value in from) promises.close()
        model.clearDone()
    }

    // The plant's menu asked for the form
    LaunchedEffect(model.formRequested) {
        if (!model.formRequested) return@LaunchedEffect
        model.clearFormRequest()
        if (card.mayAdd) promises.open("new", form = PromiseDraft.new())
    }

    val sheet = promises.sheet.value ?: return
    if (!card.mayAdd) return

    // The row is the one the sheet was opened on, not what was read since. A write on top of a change
    // is then refused, where the newest row would write over it without a word.
    val opened = promises.opened.value
    val then = remember(opened, card.subjectId) {
        opened?.let {
            PromiseCardLoader.read(listOf(Json.parseToJsonElement(it).jsonObject), model.zone,
                CollectionRole.Editor, card.of, card.subjectId, card.asksCount)
        }
    }
    val row = then?.rows?.singleOrNull()
    val problem = model.problem

    if (sheet == "new" || sheet == "edit" && row != null) {
        val draft = promises.draft.value ?: return
        // Asks before a tap from outside the app drops what is typed
        GuardForm("promise-${promises.of}-${promises.subjectId}", promises.view.space.id, makes = null,
            unsaved = model.done != PromiseAction.Saved && (draft.changed || model.busy), photos = false,
            leave = promises::close, saving = model.busy)
        PromiseFormSheet(
            card = card,
            draft = draft,
            danish = danish,
            busy = model.busy,
            problem = problem?.takeIf { it.action == PromiseAction.Saved },
            question = model.question,
            change = { promises.draft.value = it },
            close = promises::close,
            submit = { model.save(then ?: card, draft.toCardDraft(danish), row, draft.newId) },
        )
    } else if (sheet == "handover" && then != null && row != null) {
        GuardForm("handover-${promises.of}-${promises.subjectId}", promises.view.space.id, makes = null,
            unsaved = promises.paid.value && model.done != PromiseAction.HandedOver, photos = false,
            leave = promises::close, saving = model.busy)
        PromiseHandOverSheet(
            row = row,
            danish = danish,
            paid = promises.paid.value,
            busy = model.busy,
            problem = problem?.takeIf { it.action == PromiseAction.HandedOver },
            setPaid = { promises.paid.value = it },
            close = promises::close,
            submit = { model.handOver(then, row, promises.paid.value) },
        )
    } else if (sheet == "delete" && then != null && row != null) {
        GuardForm("delete-promise-${promises.of}-${promises.subjectId}", promises.view.space.id, makes = null,
            unsaved = false, photos = false, leave = promises::close, saving = model.busy)
        PromiseDeleteDialog(
            busy = model.busy,
            problem = problem?.takeIf { it.action == PromiseAction.Deleted },
            close = promises::close,
            submit = { model.remove(then, row, row.promise.id) },
        )
    }
}

/** One promise on the card: who, how many, price, state, note and day, and the buttons it allows. */
@Composable
private fun PromiseRow(
    row: PromiseCardRow,
    day: String,
    danish: Boolean,
    busy: Boolean,
    handOver: () -> Unit,
    drop: () -> Unit,
    edit: () -> Unit,
    delete: () -> Unit,
) {
    val promise = row.promise
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        // Who, how many, price and state on one line that wraps
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(promise.to.orEmpty(), style = MaterialTheme.typography.titleMedium)
            promiseCountText(row)?.let { Text("· $it", style = MaterialTheme.typography.bodyMedium) }
            row.price?.let {
                Text("· " + stringResource(R.string.promises_sellers_promises_price_line, cardPrice(it, danish)),
                    style = MaterialTheme.typography.bodyMedium)
            }
            Text(promiseStateText(promise.state), style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        row.note?.takeIf { it.isNotBlank() }?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Meta(day)

        // The buttons, each only when the row allows it
        if (row.canHandOver || row.canDrop || row.canEdit || row.canDelete) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (row.canHandOver) {
                    LinkButton(stringResource(R.string.promises_sellers_promises_hand_over), handOver, enabled = !busy)
                }
                if (row.canDrop) {
                    LinkButton(stringResource(R.string.promises_sellers_promises_drop), drop, enabled = !busy)
                }
                if (row.canEdit) {
                    LinkButton(stringResource(R.string.rooms_edit), edit, enabled = !busy)
                }
                if (row.canDelete) {
                    LinkButton(stringResource(R.string.plant_page_delete_yes), delete, enabled = !busy)
                }
            }
        }
    }
}

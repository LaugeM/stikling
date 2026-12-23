package app.stikling.orders

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.orders.OrderPageData
import app.stikling.core.orders.OrderPageRules
import app.stikling.core.orders.Parcel
import app.stikling.core.orders.ParcelChoice
import app.stikling.core.plantform.PlantFormUnits
import app.stikling.plantform.ArrivalProblems
import app.stikling.plantform.ArrivalRating
import app.stikling.plantform.GuardForm
import app.stikling.plantform.NameBoxes
import app.stikling.plantform.PlantFormText
import app.stikling.plantform.TextBox
import app.stikling.plantform.Tick
import app.stikling.plants.DayField
import app.stikling.plants.ProblemLine
import app.stikling.plants.SaveProblem
import app.stikling.plants.Sheet
import app.stikling.rooms.LinkButton
import app.stikling.rooms.PickChip
import app.stikling.rooms.PlaceEntry
import app.stikling.rooms.RoomPicker
import kotlin.uuid.Uuid
import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** What is picked in the sheet, kept as text while the phone is turned or the app is stopped. */
@Serializable
internal data class UnpackInput(
    /** New each time the sheet opens, so a save is known to be from this one. */
    val id: String, val choices: List<ParcelChoice>, val day: String? = null, val room: PlaceEntry = PlaceEntry(),
    val more: Set<String> = emptySet(), val tidy: Set<String> = emptySet(),
    /** Unpack was tapped, so a restored sheet can tell its own save from another device's change. */
    val saveStarted: Boolean = false,
) {
    val changed get() = day != null || room != PlaceEntry() || choices.any { it != ParcelChoice(it.itemId, it.name, it.isBotanical) }
    fun choice(id: String, change: (ParcelChoice) -> ParcelChoice) = copy(choices = choices.map { if (it.itemId == id) change(it) else it })

    companion object {
        fun of(order: Parcel) = UnpackInput(Uuid.random().toString(), OrderPageRules.startingChoices(order))
    }
}

internal val unpackSaver = Saver<UnpackInput?, String>({ it?.let { input -> Json.encodeToString(input) } }, { Json.decodeFromString(it) })

/** Tick what came and how it was, and the items become plants and cuttings: `UnpackSheet`. [close] gets how many were left alone. */
@Composable
internal fun UnpackSheet(
    model: OrdersViewModel, data: OrderPageData, order: Parcel, input: UnpackInput, words: OrderText,
    change: ((UnpackInput) -> UnpackInput) -> Unit, close: (skipped: Int) -> Unit,
) {
    val job = model.job?.takeIf { it.from == input.id }
    val busy = job?.state == OrderWorkState.Busy
    val waiting = order.lines.filter { it.waiting }.map { it.id }.toSet()
    // While it is saved the rows stay, though the items stop waiting before the sheet hears that it went well
    val shown = if (busy) input.choices else input.choices.filter { it.itemId in waiting }
    val asked = input.choices.filter { it.ticked || it.missing }
    // The second case is a save from this sheet that finished while the app was stopped
    val over = !busy && job?.state != OrderWorkState.Failed && job?.state != OrderWorkState.Gone &&
        (shown.isEmpty() || input.saveStarted && asked.isNotEmpty() && asked.none { it.itemId in waiting })
    LaunchedEffect(job?.state, over) {
        if (job?.state == OrderWorkState.Done) close(job.skipped) else if (over) close(0)
    }

    val resources = LocalResources.current
    val danish = stringResource(R.string.today_language) == "da"
    val text = remember(resources, danish) { PlantFormText(resources, danish, PlantFormUnits()) }
    val ticked = shown.count { it.ticked }
    val ready = OrderPageRules.canSave(shown)
    val day = input.day?.let(LocalDate::parse) ?: model.today
    // What is picked while a save runs wouldn't be part of it
    fun set(next: (UnpackInput) -> UnpackInput) { if (model.job.let { it?.from != input.id || it.state != OrderWorkState.Busy }) change(next) }
    fun set(id: String, next: (ParcelChoice) -> ParcelChoice) = set { it.choice(id, next) }

    // The sheet asks about a tap beside it. This is for what comes from outside the app, like the widget.
    GuardForm(input.id, model.space.id, makes = null, unsaved = !over && job?.state != OrderWorkState.Done && (input.changed || busy), photos = false,
        leave = { close(0) }, saving = busy)
    Sheet(
        stringResource(R.string.orders_unpack_title, order.sellerName.orEmpty()),
        if (ticked == 0 && ready) stringResource(R.string.act_save) else pluralStringResource(R.plurals.orders_unpack_button, ticked, ticked),
        ready && data.canEdit, busy, SaveProblem.Failed.takeIf { job?.state == OrderWorkState.Failed }, { close(0) },
        {
            change { it.copy(saveStarted = true) }
            model.unpack(input.id, order.id, input.choices, day, input.room.place)
        }, input.changed, holds = true,
    ) {
        if (job?.state == OrderWorkState.Gone) ProblemLine(stringResource(R.string.orders_gone))
        DayField(stringResource(R.string.orders_unpack_arrived_on), words.days.picked(day, model.today), day, model.today, model.today) { picked ->
            set { it.copy(day = picked.toString().takeIf { picked != model.today }) }
        }
        for (choice in shown) key(choice.itemId) {
            HorizontalDivider()
            val id = choice.itemId
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val name = choice.name ?: stringResource(R.string.orders_order_item_unnamed)
                Tick(name, choice.ticked, italic = choice.isBotanical) { set(id) { it.toggle() } }
                if (choice.ticked) {
                    val becomes = stringResource(R.string.orders_unpack_becomes, name)
                    FlowRow(Modifier.selectableGroup().semantics { contentDescription = becomes }, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PickChip(stringResource(R.string.photos_kind_plant), !choice.cutting, { set(id) { it.copy(cutting = false) } })
                        PickChip(stringResource(R.string.today_type_cutting), choice.cutting, { set(id) { it.copy(cutting = true) } })
                    }
                    ArrivalRating(text, choice.rating) { rating -> set(id) { it.copy(rating = rating) } }
                    val more = id in input.more
                    Unfold(R.string.orders_unpack_more, more) { set { it.copy(more = if (more) it.more - id else it.more + id) } }
                    if (more) {
                        ArrivalProblems(text, choice.problems) { problem ->
                            set(id) { it.copy(problems = if (problem in it.problems) it.problems - problem else it.problems + problem) }
                        }
                        TextBox(choice.note, { typed -> set(id) { it.copy(note = typed) } }, stringResource(R.string.plant_form_arrival_note),
                            example = stringResource(R.string.plant_form_arrival_note_example), help = stringResource(R.string.plant_form_arrival_note_hint))
                    }
                    if (!choice.isBotanical) {
                        val tidy = id in input.tidy
                        Unfold(R.string.orders_unpack_tidy, tidy) { set { it.copy(tidy = if (tidy) it.tidy - id else it.tidy + id) } }
                        if (tidy) NameBoxes(choice.genus, choice.species, choice.cultivar, suggester = model.names, errorAt = { null },
                            change = { changes ->
                                set(id) { before ->
                                    changes.entries.fold(before) { it, (key, typed) ->
                                        when (key) {
                                            "genus" -> it.copy(genus = typed)
                                            "species" -> it.copy(species = typed)
                                            else -> it.copy(cultivar = typed)
                                        }
                                    }
                                }
                            })
                    }
                } else FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.orders_unpack_stays), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    PickChip(stringResource(R.string.orders_did_not_come), choice.missing, { set(id) { it.copy(missing = !it.missing) } })
                }
            }
        }
        HorizontalDivider()
        if (ticked > 0) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            RoomPicker(input.room, data.rooms, R.string.orders_unpack_put_in) { room -> set { it.copy(room = room) } }
        }
    }
}

/** A line that shows and hides what is under it. */
@Composable
private fun Unfold(label: Int, open: Boolean, toggle: () -> Unit) = LinkButton(stringResource(label), toggle, Modifier.semantics {
    if (open) collapse { toggle(); true } else expand { toggle(); true }
})

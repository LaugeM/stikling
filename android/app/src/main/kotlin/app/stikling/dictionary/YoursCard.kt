package app.stikling.dictionary

import android.content.res.Resources
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import app.stikling.ActiveRecords
import app.stikling.Announced
import app.stikling.FormSheet
import app.stikling.LeaveDialog
import app.stikling.OutlineButton
import app.stikling.R
import app.stikling.batchform.BatchFormText
import app.stikling.core.dictionary.MediumResult
import app.stikling.core.dictionary.NameNotes
import app.stikling.core.dictionary.NoteName
import app.stikling.core.dictionary.OpenedNote
import app.stikling.core.dictionary.Yours
import app.stikling.core.edits.EditUnit
import app.stikling.core.plantform.PlantFormUnits
import app.stikling.edits.EditWords
import app.stikling.edits.NewerVersion
import app.stikling.plantform.GuardForm
import app.stikling.plants.DiaryText
import app.stikling.problems.Body
import app.stikling.problems.Buttons
import app.stikling.problems.ErrorLine
import app.stikling.problems.Heading
import app.stikling.problems.Label
import app.stikling.problems.Muted
import app.stikling.problems.OpenRow
import app.stikling.problems.Panel
import app.stikling.problems.PrimaryButton
import app.stikling.problems.QuietButton
import app.stikling.problems.SecondaryButton
import kotlin.uuid.Uuid
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** The note as it is written on. It is saved with the page, along with the note it began from, so nothing typed is lost. */
@Serializable
internal data class NoteDraft(val form: String, val opened: OpenedNote, val text: String) {
    val changed get() = opened.changedBy(text)

    /** What is put in is shortened when it doesn't fit, wherever in the note that is. The words around it stay. */
    fun typed(next: String): NoteDraft {
        if (next.length <= NameNotes.LONGEST || next.length < text.length) return copy(text = next)
        // An emoji is two of what is counted, and half of one can't be stored
        var before = next.commonPrefixWith(text)
        if (before.lastOrNull()?.isHighSurrogate() == true) before = before.dropLast(1)
        var after = next.drop(before.length).commonSuffixWith(text.drop(before.length))
        if (after.firstOrNull()?.isLowSurrogate() == true) after = after.drop(1)
        val room = (NameNotes.LONGEST - before.length - after.length).coerceAtLeast(0)
        val put = next.substring(before.length, next.length - after.length).take(room)
        return copy(text = before + (if (put.lastOrNull()?.isHighSurrogate() == true) put.dropLast(1) else put) + after)
    }

    companion object {
        fun of(opened: OpenedNote) = NoteDraft(Uuid.random().toString(), opened, opened.text)
        val saver = Saver<NoteDraft?, String>(
            save = { it?.let { draft -> Json.encodeToString(draft) } }, restore = { Json.decodeFromString(it) },
        )
    }
}

/** The form for the note. It is in a sheet, so it is not scrolled away from in a long list. */
@Composable
internal fun NoteSheet(draft: NoteDraft, name: String, active: ActiveRecords, model: DictionaryViewModel, change: (NoteDraft?) -> Unit) {
    var asking by rememberSaveable(draft.form) { mutableStateOf(false) }
    val close = { change(null) }
    LaunchedEffect(draft.form) { model.question.opened(draft.form) }
    val saved = model.savedForm == draft.form
    LaunchedEffect(saved) { if (saved) close() }
    val busy = model.busy
    GuardForm("name-note|${draft.form}", active.space.id, makes = null, unsaved = !saved && (draft.changed || busy), photos = false,
        leave = close, saving = busy)
    val save = { model.save(active, draft.form, draft.opened, draft.text) }
    FormSheet(close, changed = draft.changed && !saved, saving = busy) {
        Column(
            Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).testTag("note-form").padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Heading(stringResource(R.string.name_note_label))
            var field by remember(draft.form) { mutableStateOf(TextFieldValue(draft.text)) }
            OutlinedTextField(
                if (field.text == draft.text) field else field.copy(text = draft.text),
                { typed ->
                    if (!model.busy) {
                        val next = draft.typed(typed.text)
                        // The cursor stays in front of the same words when not everything fitted
                        field = if (next.text == typed.text) typed
                            else TextFieldValue(next.text, TextRange((next.text.length - (typed.text.length - typed.selection.end)).coerceAtLeast(0)))
                        if (next.text != draft.text) change(next)
                    }
                },
                Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.name_note_aria, name)) },
                placeholder = { Text(stringResource(R.string.name_note_placeholder)) },
                supportingText = { Text(stringResource(R.string.name_note_hint)) }, minLines = 3, enabled = !busy,
            )
            NewerVersion(model.question, noteWords(LocalResources.current), enabled = !busy, onBringBack = save, onLeave = close)
            if (!active.canEdit) ErrorLine(stringResource(R.string.dictionary_note_not_yours))
            else if (model.failedForm == draft.form) ErrorLine(stringResource(R.string.name_note_error))
            Buttons {
                PrimaryButton(stringResource(R.string.away_save), active.canEdit && !busy, save)
                SecondaryButton(stringResource(R.string.cancel), !busy, { if (draft.changed) asking = true else close() })
            }
        }
    }
    if (asking && !busy) LeaveDialog(stay = { asking = false }, leave = close)
}

/** The question about a newer version calls the note what its form calls it. */
private fun noteWords(resources: Resources) = object : EditWords {
    override fun heading(unit: EditUnit) = resources.getString(R.string.name_note_label)
    override fun value(unit: EditUnit, values: JsonObject) = (values["text"] as? JsonPrimitive)?.contentOrNull
    // Any note can be saved, so there is never a reason to give
    override fun reason(reason: Any) = reason.toString()
}

/** Where the rows of the card lead. */
internal class YoursLinks(
    val plant: (String) -> Unit, val propagation: (String) -> Unit, val wish: (String) -> Unit, val results: () -> Unit,
    val editNote: (() -> Unit)?, val retry: () -> Unit,
)

/**
 * The person's own part of a name: the note on it, what they have and had of it, and how its cuttings went. It is there
 * also when they have nothing, since a note can be written on any name.
 */
internal fun LazyListScope.yours(
    /** Null while the note isn't read. */
    note: OpenedNote?, noteFailed: Boolean, yours: Yours?, failed: Boolean, links: YoursLinks,
    view: app.stikling.CollectionView, cards: DictionaryCards?,
) {
    item(key = "yours") {
        Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Heading(stringResource(R.string.name_note_yours_heading))
            Panel {
                Label(stringResource(R.string.name_note_label))
                val text = note?.text.orEmpty()
                if (noteFailed) Failed(links.retry)
                else if (text.isNotEmpty()) {
                    Body(text)
                    links.editNote?.let { QuietButton(stringResource(R.string.problems_app_edit), note != null, it) }
                } else links.editNote?.let { OutlineButton(stringResource(R.string.name_note_add), it, enabled = note != null) }
                if (failed) Failed(links.retry)
                else if (yours?.hasAnything == false) Muted(stringResource(R.string.name_note_empty))
            }
        }
    }
    if (yours == null) return
    if (yours.plants.isNotEmpty() || yours.propagations.isNotEmpty() || yours.wishes.isNotEmpty()) {
        item(key = "have") { SmallHeading(R.string.dictionary_you_have_heading) }
        items(yours.plants, key = { "plant " + it.id }) { item ->
            val card = cards?.plants?.get(item.id)
            if (card != null) PlantNameCard(view, card, { links.plant(item.id) })
            else OpenRow(item.name, { links.plant(item.id) }, R.drawable.ic_plants, alertTile = false) {}
        }
        items(yours.propagations, key = { "propagation " + it.id }) { item ->
            val card = cards?.batches?.batch(item.id)
            if (card != null) BatchNameCard(view, card) { links.propagation(item.id) }
            else OpenRow(item.name, { links.propagation(item.id) }, R.drawable.ic_propagate, alertTile = false) {}
        }
        items(yours.wishes, key = { "wish " + it.id }) {
            OpenRow(it.name, { links.wish(it.id) }, R.drawable.ic_star, alertTile = false) { Muted(stringResource(R.string.dictionary_on_wishlist)) }
        }
    }
    if (yours.had.isNotEmpty() || yours.past.isNotEmpty()) {
        item(key = "had") { SmallHeading(R.string.name_note_had_heading) }
        items(yours.had, key = { "plant " + it.id }) { item ->
            val card = cards?.plants?.get(item.id)
            if (card != null) PlantNameCard(view, card, { links.plant(item.id) })
            else OpenRow(item.name, { links.plant(item.id) }, R.drawable.ic_plants, alertTile = false) {}
        }
        items(yours.past, key = { "propagation " + it.id }) { item ->
            val card = cards?.batches?.batch(item.id)
            if (card != null) BatchNameCard(view, card) { links.propagation(item.id) }
            else OpenRow(item.name, { links.propagation(item.id) }, R.drawable.ic_propagate, alertTile = false) {}
        }
    }
    if (yours.getAgain.any) item(key = "again") {
        val parts = listOf(R.string.name_note_get_again_yes to yours.getAgain.yes, R.string.name_note_get_again_maybe to yours.getAgain.maybe,
            R.string.name_note_get_again_no to yours.getAgain.no)
        val text = dictionaryText()
        Body(stringResource(R.string.name_note_get_again_line,
            parts.filter { it.second > 0 }.map { (word, count) -> stringResource(word, text.number(count)) }.joinToString(", ")))
    }
    if (yours.results.isNotEmpty()) item(key = "results") {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SmallHeading(R.string.name_note_results_heading)
            Panel { for (result in yours.results) ResultLines(result) }
            QuietButton(stringResource(R.string.name_note_results_link), true, links.results)
        }
    }
}

@Composable
private fun Failed(retry: () -> Unit) = Column {
    Announced { Text(stringResource(R.string.dictionary_read_failed), color = MaterialTheme.colorScheme.error) }
    QuietButton(stringResource(R.string.plants_retry), true, retry)
}

@Composable
private fun SmallHeading(text: Int) = Heading(stringResource(text), Modifier.padding(top = 8.dp))

/** How it went in one medium, in the words the page with all results uses. */
@Composable
private fun ResultLines(result: MediumResult) {
    val resources = LocalResources.current
    val danish = stringResource(R.string.today_language) == "da"
    val words = remember(resources, danish) { BatchFormText(resources, danish, PlantFormUnits(danish = danish), DiaryText(resources, if (danish) "da" else "en")) }
    val row = result.row
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp).semantics(mergeDescendants = true) { }, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Label(result.medium?.let { words.medium(it.name) } ?: stringResource(R.string.plant_stats_stats_not_recorded))
        Muted(pluralStringResource(R.plurals.plant_stats_list_batches, row.batches, row.batches))
        val growing = stringResource(if (row.decided == 0) R.string.plant_stats_stats_nothing_yet else R.string.plant_stats_stats_still_going, row.growing)
        val went = when {
            row.decided == 0 -> growing
            row.showBar -> stringResource(R.string.plant_stats_stats_made_it_percent, "${row.percent}${if (danish) " %" else "%"}", row.succeeded, row.decided)
            else -> stringResource(R.string.plant_stats_stats_made_it_small, row.succeeded, row.decided)
        } + if (row.decided > 0 && row.growing > 0) " · $growing" else ""
        Body(went.replace("<strong>", "").replace("</strong>", ""))
        row.roundedDays?.let { days ->
            Body(pluralStringResource(if (row.days.size == 1) R.plurals.plant_stats_stats_rooted else R.plurals.plant_stats_stats_rooted_avg, days, days))
        }
    }
}

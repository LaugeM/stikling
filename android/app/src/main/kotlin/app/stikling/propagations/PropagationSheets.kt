package app.stikling.propagations

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.stikling.CollectionView
import app.stikling.mentions.MentionField
import app.stikling.FormSheet
import androidx.compose.foundation.text.selection.SelectionContainer
import app.stikling.LeaveDialog
import app.stikling.OutlineButton
import app.stikling.R
import app.stikling.guides.CuttingGuideLink
import app.stikling.comingback.BringItBack
import app.stikling.comingback.DraftReminder
import app.stikling.comingback.staysNote
import app.stikling.core.model.PropagationCareKind
import app.stikling.core.model.PropagationStage
import app.stikling.core.model.PropagationType
import app.stikling.core.propagations.*
import app.stikling.core.timeline.BringBackChoice
import app.stikling.edits.NewerVersion
import app.stikling.measures.DraftMeasurements
import app.stikling.measures.MeasureFields
import app.stikling.measures.measureLine
import app.stikling.measures.rememberMeasureBoxes
import app.stikling.plantform.GuardForm
import app.stikling.plants.ControlShape
import app.stikling.plants.CorrectNoteSheet
import app.stikling.plants.DeleteDialog
import app.stikling.plants.DiaryText
import app.stikling.plants.NoteWords
import app.stikling.plants.SaveProblem
import app.stikling.plants.deleteQuestion
import app.stikling.settings.LocalUnits
import java.time.ZoneOffset
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.datetime.LocalDate
import kotlinx.datetime.toJavaLocalDate
import kotlinx.datetime.toKotlinLocalDate

/** The open sheet of a propagation. It sits outside the list, so a change from elsewhere doesn't close it. */
@Composable
internal fun PropagationSheets(model: PropagationActionsViewModel, view: CollectionView, text: PropagationText, formId: String) {
    val open = model.sheet?.takeIf { it.owner.space == view.space } ?: return
    LaunchedEffect(open, view.revision) { model.reload() }
    key(open) {
        // The widget and tabs drop the same choices as Back, including stage, pot-up and care.
        // The view model also restores dirty stage, care, pot-up and ending drafts after a process stop.
        GuardForm(formId, view.space.id, makes = null, unsaved = open.isChanged, photos = false, leave = model::close,
            saving = model.busy, submission = open.submission, keptByModelOnly = open.kind == SheetKind.Delete)
        val entry = open.entry
        val cleared = open.cleared
        when {
            open.kind == SheetKind.Correct && entry != null && !open.loadFailed -> CorrectEntry(model, open, entry, text)
            open.kind == SheetKind.Delete && entry != null && cleared != null && open.error != ActionError.Gone ->
                DeleteEntry(model, open, entry, cleared)
            // The question waits until it is known what it has to warn of
            open.kind == SheetKind.Delete && open.error == null && !open.loadFailed -> Unit
            else -> Forms(model, open, text)
        }
    }
}

/** The sheet with the forms of the propagation itself, and what is said about an entry that can't be opened. */
@Composable
private fun Forms(model: PropagationActionsViewModel, open: SheetState, text: PropagationText) {
    FormSheet(model::close, changed = open.isChanged, saving = model.busy) {
        // Each form in the sheet starts at its top, and the choices are where they were on the way back from one
        val atChoices = open.end == null && open.potUp == null
        val choices = rememberChoicesScroll(atChoices)
        val form = key(open.end != null, open.potUp != null) { rememberScrollState() }
        Column(
            Modifier.fillMaxWidth().then(choices.touches).verticalScroll(if (atChoices) choices.state else form)
                .padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val data = open.data
            if ((open.readOnly || open.error == ActionError.Gone) && open.pending != null) {
                Title(stringResource(if (open.kind == SheetKind.Care) R.string.prop_care else R.string.act_how_far))
                Problem(model, open)
                val resources = LocalResources.current
                SelectionContainer { Column { open.pending?.lines(resources)?.forEach { Text(it) } } }
                return@Column
            }
            when (open.kind) {
                SheetKind.Note -> if (open.readOnly || open.error == ActionError.Gone) {
                    Title(stringResource(R.string.act_note_title))
                    Problem(model, open)
                    SelectionContainer {
                        Column {
                            Text(open.note.text)
                            open.note.day?.let { Text(it.toString()) }
                            DraftMeasurements(open.note.measure)
                        }
                    }
                } else NoteSheet(model, open, text)
                SheetKind.Correct -> {
                    Title(stringResource(R.string.plant_page_correct))
                    Problem(model, open)
                    if (open.readOnly || open.error == ActionError.Gone || open.error == ActionError.EntryGone) {
                        SelectionContainer {
                            Column {
                                open.correct.text?.let { Text(it) }
                                open.correct.day?.let { Text(it.toString()) }
                                open.correct.bringBack?.let { DraftReminder(it) }
                                DraftMeasurements(open.correct.measure)
                            }
                        }
                    }
                }
                SheetKind.Delete -> {
                    Title(stringResource(R.string.plant_page_delete))
                    Problem(model, open)
                }
                SheetKind.Care -> {
                    Title(stringResource(R.string.prop_care))
                    Problem(model, open)
                    if (data != null) CareSheet(model, open, data, text)
                }
                SheetKind.Stage -> {
                    val end = open.end
                    val endData = open.endData
                    if (end != null && endData != null) {
                        EndSheet(model, open, end, endData, text)
                    } else {
                        val input = open.potUp
                        Title(stringResource(when {
                            input == null -> R.string.act_how_far
                            data != null && PotUpSheetRules.inPlantMedium(data.batch.medium) -> R.string.act_plant_now
                            else -> R.string.act_pot_up
                        }))
                        Problem(model, open)
                        if (data != null) {
                            if (input == null) StageSheet(model, open, data, endData, text)
                            else PotUpSheet(model, input, data, text)
                        }
                    }
                }
            }
        }
    }
}

/**
 * Where the choices are scrolled to, which is kept while they aren't [shown] and a form is in their place. A sheet with
 * a short form ends below the status bar and only makes room for it again as it grows. Until then the choices can't
 * scroll as far, so they are moved back to their place while the sheet settles. That ends for good once they are there,
 * or when the person touches or scrolls them.
 */
@Composable
internal fun rememberChoicesScroll(shown: Boolean): ChoicesScroll {
    val scroll = rememberScrollState()
    val choices = remember(scroll) { ChoicesScroll(scroll) }
    var left by remember { mutableIntStateOf(0) }
    LaunchedEffect(shown) {
        if (!shown) {
            left = scroll.value
            return@LaunchedEffect
        }
        choices.touched = false
        var place = left
        withTimeoutOrNull(2.seconds) {
            snapshotFlow { Triple(scroll.value, scroll.maxValue, choices.touched) }.first { (value, most, touched) ->
                // By themselves they only move when there is no room for their place
                if (touched || value != minOf(place, most)) return@first true
                if (value < left && value < most) scroll.scrollTo(left)
                place = scroll.value
                value < left && place == left
            }
        }
    }
    return choices
}

/** The [state] of the scrolling, and [touches] for what scrolls, which notices a finger before anything in it does. */
internal class ChoicesScroll(val state: ScrollState) {
    var touched by mutableStateOf(false)
    val touches = Modifier.pointerInput(this) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            touched = true
        }
    }
}

@Composable
internal fun Title(text: String) {
    Text(text, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
}

@Composable
internal fun Problem(model: PropagationActionsViewModel, open: SheetState) {
    if (open.data == null && open.error == null) {
        if (open.loadFailed) {
            Warning(stringResource(R.string.prop_error))
            TextButton(onClick = model::reload, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.prop_retry))
            }
        } else if (open.kind != SheetKind.Note) {
            Text(stringResource(R.string.prop_list_loading))
        }
    }
    open.error?.let {
        val date = open.foundDate
        val count = open.foundCount
        if (it == ActionError.Changed && date != null) {
            val found = date.found.day?.let { day -> PropagationText(LocalResources.current).date(day) }
                ?: stringResource(R.string.cutting_date_none)
            Warning(stringResource(if (date.removing) R.string.cutting_remove_changed else R.string.cutting_date_changed, found))
            return@let
        }
        if (it == ActionError.Changed && count != null) {
            Warning(stringResource(R.string.cutting_count_changed, count))
            return@let
        }
        Warning(stringResource(when (it) {
            ActionError.Changed -> R.string.batch_end_changed
            ActionError.Save -> R.string.act_save_failed
            ActionError.Refused -> R.string.plant_page_problem_refused
            ActionError.NeedName -> R.string.act_potup_needs_name
            ActionError.Gone -> R.string.prop_det_not_found
            ActionError.EntryGone -> R.string.plant_page_problem_gone
        }))
    }
}

/** The plant page's sheet for correcting an entry of the history. */
@Composable
private fun CorrectEntry(model: PropagationActionsViewModel, open: SheetState, entry: BatchEntry, text: PropagationText) {
    val input = open.correct
    val words = diaryWords()
    val shownText = input.text ?: entry.text.orEmpty()
    val shownDay = input.day ?: entry.day ?: return
    // Measurements are records of their own, which only an editor can send
    val measures = if (!open.owner.canEdit) null else rememberMeasureBoxes(
        open.data?.ownMeasureKinds.orEmpty(), entry.measures, input.measure) { input.change(entry, measure = it) }
    val line = if (entry.isMeasured) measureLine(entry.measures) ?: text.body(entry) else null
    CorrectNoteSheet(entry.isMeasured, entry.hasPhotos, line, shownText, shownDay, model.today(), words,
        model.busy || open.data == null,
        open.error.asSaveProblem(),
        { typed, day -> input.change(entry, text = typed.takeIf { it != entry.text.orEmpty() }, day = day.takeIf { it != entry.day }) },
        input.isChanged, model::close, measures, open.owner.space,
        bringBack = (input.bringBack ?: BringBackChoice.of(entry.comesBackOn)).takeIf {
            staysNote(entry.kind, shownText, input.text != null || input.day != null, open.owner.canEdit)
        },
        stored = entry.comesBackOn,
        changeBringBack = { now -> input.change(entry, bringBack = now.takeIf { it != BringBackChoice.of(entry.comesBackOn) }) },
        newer = {
            NewerVersion(open.question, NoteWords(LocalResources.current, words, model.today(), input.measure,
                open.data?.ownMeasureKinds.orEmpty(), entry.measures), !model.busy, model::correctEntry, model::close,
                goneNote = stringResource(R.string.newer_gone_photos).takeIf { entry.hasPhotos })
        },
        asks = open.question.question != null, picked = input.picked ?: entry.mentions,
        pick = { words, picked -> input.change(entry, text = words, picked = picked) },
        submit = model::correctEntry)
}

@Composable
private fun diaryWords(): DiaryText {
    val resources = LocalResources.current
    val language = stringResource(R.string.today_language)
    val inches = LocalUnits.current.inches
    return remember(resources, language, inches) { DiaryText(resources, language, inches) }
}

/** The plant page's question before an entry is deleted, with the dates that go along with it. */
@Composable
private fun DeleteEntry(model: PropagationActionsViewModel, open: SheetState, entry: BatchEntry, cleared: List<PropagationMilestone>) {
    val question = stringResource(deleteQuestion(entry.kind, entry.hasPhotos, open.owner.canEdit))
    val root = PropagationMilestone.FirstRoot in cleared
    val leaf = PropagationMilestone.FirstLeaf in cleared
    val goes = when {
        root && leaf -> R.string.act_entry_clears_both
        root -> R.string.act_entry_clears_root
        leaf -> R.string.act_entry_clears_leaf
        else -> null
    }?.let { stringResource(it) }
    DeleteDialog(listOfNotNull(question, goes).joinToString(" "), model.busy, open.error.asSaveProblem(), model::close,
        model::deleteEntry)
}

private fun ActionError?.asSaveProblem() = when (this) {
    null -> null
    ActionError.Gone -> SaveProblem.BatchGone
    ActionError.EntryGone -> SaveProblem.Gone
    ActionError.Changed -> SaveProblem.BatchChanged
    ActionError.Refused -> SaveProblem.Refused
    ActionError.Save, ActionError.NeedName -> SaveProblem.Failed
}

@Composable
private fun Warning(message: String) {
    Text(message, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
}

@Composable
private fun NoteSheet(model: PropagationActionsViewModel, open: SheetState, text: PropagationText) {
    val input = open.note
    Title(stringResource(R.string.act_note_title))
    Problem(model, open)
    MentionField(input.text, input.picked, R.string.prop_tl_kind_note, R.string.act_note_hint, !model.busy) { words, picked ->
        input.text = words
        input.picked = picked
    }
    if (input.earlier) {
        val today = model.today()
        DateField(stringResource(R.string.act_note_happened_on), input.day ?: today, null, today, text, enabled = !model.busy) {
            if (!model.busy) input.day = it
        }
        LinkButton(stringResource(R.string.act_note_use_today), enabled = !model.busy) {
            input.earlier = false
            input.day = null
        }
    } else {
        LinkButton(stringResource(R.string.act_note_earlier), enabled = !model.busy) { input.earlier = true }
    }
    // Measurements are records of their own, which only an editor can send
    val measures = if (!open.owner.canEdit) null else rememberMeasureBoxes(
        open.data?.ownMeasureKinds.orEmpty(), emptyList(), input.measure) { if (!model.busy) input.measure = it }
    measures?.let { MeasureFields(it, open.owner.space, !model.busy) }
    val measured = measures?.draft?.hasInput == true
    val noteDay = input.day.takeIf { input.earlier } ?: model.today()
    if (input.text.isNotBlank()) {
        BringItBack(input.bringBack, noteDay, null, model.today(), diaryWords(), !model.busy) { if (!model.busy) input.bringBack = it }
    }
    // Only a note with words can come back, so the choice doesn't hold up an entry of measurements
    val dayPicked = input.text.isBlank() || input.bringBack.isValid(noteDay, model.today())
    var askingCancel by rememberSaveable { mutableStateOf(false) }
    if (askingCancel && open.isChanged && !model.busy) LeaveDialog(stay = { askingCancel = false }, leave = model::close)
    Actions {
        TextButton(onClick = { if (open.isChanged) askingCancel = true else model.close() },
            enabled = !model.busy, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.cancel))
        }
        Button(
            shape = ControlShape,
            onClick = { if (measures?.check() != false) model.addNote() },
            // Your own kinds are needed before their boxes can be checked
            enabled = !model.busy && (input.text.isNotBlank() || measured) && dayPicked && open.session != null &&
                (!measured || open.data != null),
            modifier = Modifier.heightIn(min = 48.dp),
        ) { Text(stringResource(if (measured && input.text.isBlank()) R.string.measure_add_entry else R.string.act_note_add)) }
    }
}

@Composable
private fun StageSheet(
    model: PropagationActionsViewModel, open: SheetState, data: PropagationSheetData,
    endData: BatchEndSheetData?, text: PropagationText,
) {
    val input = open.stage
    // What to go on with once it is known that the day that was picked may go. The forms leave it, for the way back.
    var next by remember { mutableStateOf<(() -> Unit)?>(null) }
    val ask: (() -> Unit) -> Unit = { go -> if (input.isChanged) next = go else go() }
    next?.let { go ->
        LeaveDialog(stay = { next = null }) {
            next = null
            input.editing = null
            go()
        }
    }
    val batch = data.batch
    val seed = batch.type == PropagationType.Seed
    Text(stringResource(R.string.act_stage), style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (stage in listOf(PropagationStage.Started, PropagationStage.Rooting, PropagationStage.Rooted)) {
            Chip(batch.stage == stage, text.stage(stage, seed), enabled = !model.busy) {
                if (batch.stage != stage) ask { model.setStage(stage) }
            }
        }
    }
    CuttingGuideLink(batch, endData?.displayName(stringResource(R.string.today_language)) ?: stringResource(R.string.act_how_far))
    LinkButton(stringResource(R.string.act_stage_what)) { input.help = !input.help }
    if (input.help) {
        Text(stringResource(if (seed) R.string.act_stage_help_seed else R.string.act_stage_help),
            style = MaterialTheme.typography.bodyMedium)
    }
    Fact(stringResource(R.string.prop_det_started), stringResource(R.string.act_date_day,
        text.date(batch.startedOn), PropagationSheetLoader.daysSinceStart(batch, model.today())))
    if (seed) {
        DateRow(model, open, data, text, PropagationDate.FirstGerminated, R.string.prop_det_first_seedling_up,
            data.firstGerminatedOn, R.string.act_add_date, ask)
    } else {
        DateRow(model, open, data, text, PropagationDate.FirstRoot, R.string.prop_first_root,
            data.firstRootOn, R.string.act_add_date, ask)
    }
    DateRow(model, open, data, text, PropagationDate.FirstLeaf, R.string.prop_first_leaf,
        data.firstLeafOn, R.string.act_saw_leaf, ask)
    data.rootedOn?.let { Fact(stringResource(R.string.act_rooted_on), text.date(it)) }
    Button(
        shape = ControlShape,
        onClick = model::startPotUp, enabled = !model.busy,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
    ) {
        Text(stringResource(
            if (PotUpSheetRules.inPlantMedium(batch.medium)) R.string.act_plant_now else R.string.act_pot_up,
        ))
    }
    if (endData != null) {
        for (action in endData.unitActions) {
            OutlineButton(
                onClick = { model.startEnd(action) }, enabled = !model.busy,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(when (action) {
                    BatchUnitAction.GiveAway -> if (endData.batch.remainingCount == 1)
                        R.string.batch_end_propagations_det_gave_it
                    else R.string.batch_end_propagations_det_gave_some
                    BatchUnitAction.Split -> R.string.batch_end_propagations_det_move_some
                    BatchUnitAction.Failed -> R.string.batch_end_propagations_det_mark_failed
                }))
            }
        }
    } else if (open.endFailed) {
        Warning(stringResource(R.string.prop_error))
        TextButton(onClick = model::reload, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.prop_retry))
        }
    }
}

@Composable
private fun Fact(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
        Text(value)
    }
}

@Composable
private fun DateRow(
    model: PropagationActionsViewModel, open: SheetState, data: PropagationSheetData, text: PropagationText,
    field: PropagationDate, label: Int, day: LocalDate?, add: Int, ask: (() -> Unit) -> Unit,
) {
    val input = open.stage
    val name = stringResource(label)
    val today = model.today()
    Column {
        Text(name, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
        fun begin() = ask { input.edit(field, day ?: today, day) }
        when {
            input.editing == field -> {
                val draft = input.draft ?: today
                val from = data.batch.startedOn
                DateField(stringResource(R.string.act_date), draft, from, today, text) { input.pick(it) }
                Actions {
                    Button(
                        shape = ControlShape,
                        onClick = { model.saveDate(field) }, enabled = !model.busy && draft in from..today,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text(stringResource(R.string.act_save)) }
                    if (day != null) {
                        TextButton(
                            onClick = { model.removeDate(field) }, enabled = !model.busy,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text(stringResource(R.string.act_remove)) }
                    }
                    TextButton(onClick = { input.editing = null }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.cancel))
                    }
                }
            }
            day != null -> {
                val value = stringResource(
                    R.string.act_date_day, text.date(day), PropagationSheetLoader.daysSinceStart(data.batch, day),
                )
                TextButton(
                    onClick = ::begin, enabled = !model.busy,
                    modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "$name: $value" },
                ) { Text(value, Modifier.clearAndSetSemantics {}) }
            }
            else -> FlowRow(itemVerticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.act_not_yet), color = MaterialTheme.colorScheme.onSurfaceVariant)
                LinkButton(stringResource(add), !model.busy, ::begin)
            }
        }
    }
}

@Composable
private fun CareSheet(
    model: PropagationActionsViewModel, open: SheetState, data: PropagationSheetData, text: PropagationText,
) {
    val input = open.care
    val today = model.today()
    val day = input.day ?: today
    val kinds = PropagationCareWrites.kindsFor(data.batch.medium)
    if (data.feeds.isNotEmpty() && kinds.any(PropagationCareWrites::takesFeed)) {
        Text(stringResource(R.string.act_care_feed), style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (feed in data.feeds) {
                Chip(input.feedId == feed.id, feed.name) {
                    input.feedId = feed.id.takeUnless { input.feedId == it }
                }
            }
        }
    }
    for (kind in kinds) {
        if (kind == PropagationCareKind.MoistureReading) {
            Text(stringResource(R.string.act_care_moisture), style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (reading in 0..10) {
                    AssistChip(
                        onClick = { model.logCare(kind, reading) }, enabled = !model.busy,
                        modifier = Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp),
                        label = { Text(reading.toString()) },
                    )
                }
            }
        } else {
            val water = kind == PropagationCareKind.ChangedWater
            val label = if (day == today) {
                stringResource(if (water) R.string.act_care_changed_today else R.string.act_care_watered_today)
            } else {
                stringResource(if (water) R.string.act_care_changed_on else R.string.act_care_watered_on,
                    text.date(day))
            }
            Button(
                shape = ControlShape,
                onClick = { model.logCare(kind) }, enabled = !model.busy,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) { Text(label) }
        }
    }
    if (input.anotherDay) {
        val from = data.batch.startedOn
        DateField(stringResource(R.string.act_care_when), day, from, today, text) { input.day = it }
    } else {
        LinkButton(stringResource(R.string.act_care_another_day)) { input.anotherDay = true }
    }
    if (data.care.isNotEmpty()) {
        Text(stringResource(R.string.prop_history), Modifier.padding(top = 8.dp).semantics { heading() },
            style = MaterialTheme.typography.titleLarge)
        for (row in data.care) {
            val what = text.care(row.kind, row.feed, row.moisture)
            val remove = stringResource(R.string.act_care_remove, "$what, ${text.date(row.day)}")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(what)
                    Text(text.date(row.day), style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (row.products.isNotEmpty()) {
                        Text(row.products.joinToString(" + "), style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (row.mayRemove) {
                    TextButton(
                        onClick = { model.removeCare(row.id) }, enabled = !model.busy,
                        modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = remove },
                    ) { Text(stringResource(R.string.act_remove)) }
                }
            }
            HorizontalDivider()
        }
    }
}

/** A chip that shows a tick when it is picked, so colour isn't the only sign. */
@Composable
internal fun Chip(selected: Boolean, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    FilterChip(
        selected, onClick, label = { Text(label) }, enabled = enabled, modifier = Modifier.heightIn(min = 48.dp),
        leadingIcon = if (selected) {
            { Icon(painterResource(R.drawable.ic_check), null, Modifier.size(FilterChipDefaults.IconSize)) }
        } else {
            null
        },
    )
}

@Composable
internal fun LinkButton(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    TextButton(onClick, Modifier.heightIn(min = 48.dp), enabled, contentPadding = PaddingValues(horizontal = 4.dp)) {
        Text(label)
    }
}

@Composable
internal fun Actions(content: @Composable FlowRowScope.() -> Unit) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), content = content)
}

/** A form's own way back to the choices. It asks before something [changed] is dropped, as Android's Back does. */
@Composable
internal fun FormBack(changed: Boolean, enabled: Boolean, back: () -> Unit) {
    var asking by rememberSaveable { mutableStateOf(false) }
    TextButton({ if (changed) asking = true else back() }, Modifier.heightIn(min = 48.dp), enabled) {
        Text(stringResource(R.string.back))
    }
    if (asking) LeaveDialog(stay = { asking = false }) {
        asking = false
        back()
    }
}

/** A day within what the record allows, picked from a calendar. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DateField(
    label: String, day: LocalDate, from: LocalDate?, to: LocalDate, text: PropagationText,
    enabled: Boolean = true, onPick: (LocalDate) -> Unit,
) {
    var picking by rememberSaveable { mutableStateOf(false) }
    val shown = text.date(day)
    Column {
        Text(label, style = MaterialTheme.typography.labelLarge)
        OutlineButton(
            onClick = { picking = true }, enabled = enabled,
            modifier = Modifier.semantics { contentDescription = "$label: $shown" },
        ) { Text(shown, Modifier.clearAndSetSemantics {}) }
    }
    if (!picking) return
    // A batch with no start day takes any day in this century
    val first = maxOf(from ?: LocalDate(2000, 1, 1), LocalDate(2000, 1, 1))
    val range = first..maxOf(to, first)
    fun millis(value: LocalDate) = value.toJavaLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    fun dayOf(millis: Long) = java.time.LocalDate.ofEpochDay(millis.floorDiv(86_400_000L)).toKotlinLocalDate()
    val state = rememberDatePickerState(
        initialSelectedDateMillis = millis(day.coerceIn(range)),
        yearRange = range.start.year..range.endInclusive.year,
        selectableDates = object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long) = dayOf(utcTimeMillis) in range
            override fun isSelectableYear(year: Int) = year in range.start.year..range.endInclusive.year
        },
    )
    DatePickerDialog(
        onDismissRequest = { picking = false },
        confirmButton = {
            TextButton(onClick = {
                state.selectedDateMillis?.let { onPick(dayOf(it)) }
                picking = false
            }) { Text(stringResource(R.string.act_ok)) }
        },
        dismissButton = { TextButton(onClick = { picking = false }) { Text(stringResource(R.string.cancel)) } },
    ) { DatePicker(state, Modifier.verticalScroll(rememberScrollState())) }
}

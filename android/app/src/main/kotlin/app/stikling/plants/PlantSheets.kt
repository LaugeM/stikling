package app.stikling.plants

import app.stikling.mentions.MentionField
import kotlinx.serialization.json.JsonObject

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import app.stikling.FormSheet
import app.stikling.R
import app.stikling.comingback.BringItBack
import app.stikling.core.care.TimelineKind
import app.stikling.core.timeline.BringBackChoice
import app.stikling.core.care.CareKind
import app.stikling.core.care.WateringForm
import app.stikling.core.model.OwnCareKind
import app.stikling.core.plants.*
import app.stikling.core.storage.RecordSpace
import app.stikling.measures.MeasureBoxes
import app.stikling.measures.MeasureFields
import app.stikling.core.today.HarvestUnit
import app.stikling.lowScreen
import kotlin.time.Instant
import kotlinx.datetime.*

/** The corners of buttons and fields. */
internal val ControlShape = RoundedCornerShape(10.dp)

/**
 * A sheet with a title, its fields, what went wrong, and one button that saves. The button stays in place while the
 * fields scroll. On a phone on its side the keyboard leaves no room for that, so there it scrolls along.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun Sheet(
    title: String, save: String, ready: Boolean, busy: Boolean, problem: SaveProblem?, close: () -> Unit, submit: () -> Unit,
    /** Something was changed that is lost when the sheet closes, so it asks first. */
    changed: Boolean = false,
    /** What was picked is gone once it closes, so it stays open while it is saved. */
    holds: Boolean = false,
    /** As on [FormSheet], for a sheet with a button of its own that asks. */
    question: MutableState<Boolean> = rememberSaveable { mutableStateOf(false) },
    photos: Boolean = false,
    requestBack: (() -> Unit)? = null,
    fields: @Composable ColumnScope.() -> Unit,
) {
    val low = lowScreen()
    // Another one that is being saved can be closed. It is saved anyway, or is still there to go on with when that fails.
    FormSheet(close, changed && !busy, saving = holds && busy, question = question, photos = photos, requestBack = requestBack,
        dragHandle = { if (low && WindowInsets.isImeVisible) Spacer(Modifier.height(8.dp)) else BottomSheetDefaults.DragHandle() }) {
        val scroll = rememberScrollState()
        Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(scroll)
            .padding(start = 20.dp, end = 20.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            // The title takes the focus when the sheet opens. Otherwise the first text field would, and bring up the keyboard.
            Text(title, Modifier.focusable().semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            fields()
            if (low) SaveRow(save, ready && !busy, problem, submit)
        }
        if (!low) {
            if (scroll.canScrollForward) HorizontalDivider()
            SaveRow(save, ready && !busy, problem, submit, Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 16.dp))
        }
    }
}

@Composable
private fun SaveRow(save: String, enabled: Boolean, problem: SaveProblem?, submit: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        problem?.let { ProblemLine(stringResource(it.inForm)) }
        Button(submit, Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = enabled, shape = ControlShape) { Text(save) }
    }
}

internal val SaveProblem.inForm get() = when (this) {
    SaveProblem.Failed -> R.string.plant_page_problem_failed
    SaveProblem.Refused -> R.string.plant_page_problem_refused
    SaveProblem.Gone -> R.string.plant_page_problem_gone
    SaveProblem.Changed -> R.string.plant_actions_changed
    SaveProblem.PlantGone -> R.string.one_plant_note_gone
    SaveProblem.BatchChanged -> R.string.batch_end_changed
    SaveProblem.BatchGone -> R.string.prop_det_not_found
    SaveProblem.NameChanged -> R.string.name_check_name_changed
}

@Composable
internal fun ProblemLine(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
}

@Composable
internal fun NoteSheet(
    text: String, day: LocalDate?, today: LocalDate, words: DiaryText, busy: Boolean, problem: SaveProblem?,
    change: (String, LocalDate?) -> Unit, close: () -> Unit,
    /** The measurement boxes, or null for someone who can't measure. */
    measures: MeasureBoxes? = null, space: RecordSpace? = null,
    bringBack: BringBackChoice, changeBringBack: (BringBackChoice) -> Unit,
    picked: List<JsonObject> = emptyList(), pick: (String, List<JsonObject>) -> Unit = { value, _ -> change(value, day) },
    submit: () -> Unit,
) {
    val measured = measures?.draft?.hasInput == true
    val alone = measured && text.isBlank()
    // Only a note with words can come back, so the choice doesn't hold up an entry of measurements
    val ready = if (text.isNotBlank()) bringBack.isValid(day ?: today, today) else measured
    Sheet(stringResource(R.string.plant_page_note_title),
        stringResource(if (alone) R.string.measure_add_entry else R.string.plant_page_note_save), ready,
        busy, problem, close, { if (measures?.check() != false) submit() }) {
        // The keyboard only comes up by itself for a note that is being started
        MentionField(text, picked, R.string.plant_page_note_text, R.string.plant_page_note_hint, !busy,
            focused = measures == null || measures.tries == 0, change = pick)
        DayField(R.string.plant_page_when, day ?: today, today, words) { change(text, it.takeIf { it != today }) }
        measures?.let { MeasureFields(it, space, !busy) }
        if (text.isNotBlank()) BringItBack(bringBack, day ?: today, null, today, words, !busy, changeBringBack)
    }
}

@Composable
internal fun CorrectNoteSheet(
    isMeasured: Boolean, hasPhotos: Boolean,
    /** What an entry of measurements says, for someone who can't change them. */
    line: String?,
    text: String, day: LocalDate, today: LocalDate, words: DiaryText, busy: Boolean, problem: SaveProblem?,
    change: (String, LocalDate) -> Unit, changed: Boolean, close: () -> Unit,
    measures: MeasureBoxes? = null, space: RecordSpace? = null,
    /** Null for an entry that isn't a note when it is saved. [stored] is the day it already comes back. */
    bringBack: BringBackChoice? = null, stored: LocalDate? = null, changeBringBack: (BringBackChoice) -> Unit = {},
    /** The question about a newer version, which goes right above the button. */
    newer: @Composable () -> Unit = {},
    /** That question is there, and its answer can put back what the entry needs. */
    asks: Boolean = false, picked: List<JsonObject> = emptyList(),
    pick: (String, List<JsonObject>) -> Unit = { value, _ -> change(value, day) }, submit: () -> Unit,
) {
    // An entry of measurements keeps at least one
    val ready = when {
        asks && text.isBlank() -> true
        isMeasured -> measures?.any ?: true
        text.isNotBlank() || hasPhotos -> bringBack?.isValid(day, today, stored) != false
        else -> measures?.any == true
    }
    Sheet(stringResource(R.string.plant_page_correct), stringResource(R.string.plant_page_save),
        ready, busy, problem, close, { if (measures?.check() != false) submit() }, changed) {
        // The line of an entry of measurements is written from them
        if (!isMeasured) MentionField(text, picked, R.string.plant_page_corrected_note, null, !busy,
            focused = measures == null || measures.tries == 0, change = pick)
        else if (measures == null) line?.let { Text(it) }
        measures?.let { MeasureFields(it, space, !busy) }
        DayField(R.string.plant_page_happened_on, day, today, words) { change(text, it) }
        bringBack?.let { BringItBack(it, day, stored, today, words, !busy, changeBringBack) }
        newer()
    }
}

@Composable
internal fun CareSheet(
    form: CareForm, page: PlantPage, today: LocalDate, words: DiaryText, busy: Boolean, problem: SaveProblem?,
    change: (CareForm) -> Unit, close: () -> Unit, addOwn: AddCareKind? = null, submit: () -> Unit,
) {
    BatchCareSheet(form, page.form, page.choices, today, words, busy, problem, change, close, submit, addOwn = addOwn)
}

@Composable
internal fun BatchCareSheet(
    form: CareForm, watering: WateringForm, options: CareChoices, today: LocalDate, words: DiaryText,
    busy: Boolean, problem: SaveProblem?, change: (CareForm) -> Unit, close: () -> Unit, submit: () -> Unit,
    hold: Boolean = false, changed: Boolean = false, addOwn: AddCareKind? = null,
) {
    // Bridge the short interval between the local write and the new list from that revision.
    var justAdded by remember(options) { mutableStateOf<OwnCareKind?>(null) }
    // As on the web, keep the unfinished fields only while this care sheet is open.
    var unfinished by rememberSaveable(stateSaver = jsonSaver<NewCareKind>()) { mutableStateOf(NewCareKind()) }
    form.addingKind?.let { draft ->
        NewCareKindSheet(draft, addOwn, busy, change = { change(form.copy(addingKind = it)) },
            cancel = {
                unfinished = draft
                change(form.copy(addingKind = null))
            }) { kind ->
            unfinished = NewCareKind()
            justAdded = kind
            change(form.pick(kind))
        }
        return
    }
    Sheet(stringResource(R.string.plant_page_care_title), stringResource(R.string.plant_page_log_it), form.ready, busy, problem, close, submit, holds = hold, changed = changed) {
        Choices(R.string.plant_page_what) {
            // The way this plant gets its water comes first
            val usual = app.stikling.core.today.WateringForms.doneKind(watering)
            for (kind in listOf(usual) + (CareKind.entries - usual)) {
                Choice(form.choice == kind.name, words.care(kind, watering)) { change(form.pick(kind)) }
            }
            if (watering == WateringForm.Reservoir) {
                Choice(form.isReservoir, stringResource(R.string.plant_page_level)) { change(form.pickReservoir()) }
            }
        }
        CareSheetOwnChoices(options.ownKinds, justAdded, form, change, canAdd = addOwn != null, busy = busy) {
            change(form.copy(addingKind = unfinished))
        }
        DayField(R.string.plant_page_when, form.day ?: today, today, words) { change(form.copy(day = it.takeIf { it != today })) }
        if (form.takesProducts) {
            val choices = options
            if (choices.feeds.isNotEmpty()) Choices(R.string.plant_page_feed_title) {
                for (feed in choices.feeds) Choice(form.feedId == feed.id, feed.name) { change(form.toggleFeed(feed)) }
                Choice(form.other, stringResource(R.string.plant_page_feed_other)) { change(form.toggleOther()) }
            }
            if (form.showsProducts(choices.feeds)) Products(form, choices.products, words, change)
        }
        CareFields(form, options, today, words, change)
    }
}

/** What was done and its products stay as they are. */
@Composable
internal fun CorrectCareSheet(
    entry: DiaryCare, form: CareForm, page: PlantPage, today: LocalDate, words: DiaryText, busy: Boolean, problem: SaveProblem?,
    change: (CareForm) -> Unit, close: () -> Unit, newer: @Composable () -> Unit = {}, submit: () -> Unit,
) {
    Sheet(stringResource(R.string.plant_page_correct), stringResource(R.string.plant_page_save), form.ready, busy, problem, close, submit,
        form != CareForm.of(entry, form.danish)) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(listOfNotNull(words.title(entry, page.form), entry.feed).joinToString(" · "), style = MaterialTheme.typography.titleMedium)
            if (entry.doses.isNotEmpty()) Meta(entry.doses.joinToString("\n", transform = words::dose))
            Meta(stringResource(R.string.plant_page_change_hint))
        }
        DayField(R.string.plant_page_when, form.day ?: today, today, words) { change(form.copy(day = it)) }
        CareFields(form, page.choices, today, words, change)
        newer()
    }
}

@Composable
private fun ColumnScope.CareFields(form: CareForm, options: CareChoices, today: LocalDate, words: DiaryText, change: (CareForm) -> Unit) {
    if (form.isReservoir) Choices(R.string.plant_page_how_full) {
        for (level in listOf(0, 25, 50, 100)) {
            // A level from the web can be any number, so the nearest word is the picked one
            Choice(form.level?.let(words::level) == words.level(level), words.level(level)) { change(form.copy(level = level)) }
        }
    }
    if (form.isMoisture) Choices(R.string.plant_page_moisture) {
        for (value in 0..10) Choice(form.moisture == value, value.toString()) { change(form.copy(moisture = value)) }
    }
    if (form.isHarvest) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val grams = stringResource(R.string.plant_page_grams)
            val pieces = stringResource(R.string.plant_page_pieces)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                NumberField(form.harvest, { change(form.copy(harvest = it)) }, form.harvestWrong, Modifier.weight(1f),
                    form.harvestUnit?.let { stringResource(R.string.plant_page_harvest_amount, if (it == HarvestUnit.Grams) grams else pieces) }
                        ?: stringResource(R.string.plant_page_harvest_amount_only))
                Units(R.string.plant_page_harvest_unit) {
                    Choice(form.harvestUnit == HarvestUnit.Grams, grams) { change(form.unit(HarvestUnit.Grams)) }
                    Choice(form.harvestUnit == HarvestUnit.Pieces, pieces) { change(form.unit(HarvestUnit.Pieces)) }
                }
            }
            // The harvest is still saved. The line only repeats what was typed from the label.
            options.waitUntil(form.day ?: today)?.let { Meta(stringResource(R.string.plant_page_wait_until, words.date(it, today))) }
        }
    }
    if (form.takesProducts) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            NumberField(form.water, { change(form.copy(water = it)) }, form.waterWrong, Modifier.weight(1f),
                stringResource(R.string.plant_page_water, if (form.millilitres) "ml" else "L"))
            Units(R.string.plant_page_water_unit) {
                Choice(!form.millilitres, "L") { change(form.copy(millilitres = false)) }
                Choice(form.millilitres, "ml") { change(form.copy(millilitres = true)) }
            }
        }
        if (form.readings) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            NumberField(form.ec, { change(form.copy(ec = it)) }, form.ecWrong, Modifier.weight(1f), stringResource(R.string.plant_page_ec_label), 20)
            NumberField(form.ph, { change(form.copy(ph = it)) }, form.phWrong, Modifier.weight(1f), stringResource(R.string.plant_page_ph_label), 14)
        } else TextButton({ change(form.copy(readings = true)) }, contentPadding = PaddingValues(0.dp)) {
            Text(stringResource(R.string.plant_page_add_ec_ph))
        }
    }
    val hint = when (form.kind) {
        CareKind.Fertilised -> R.string.plant_page_hint_fertilised
        CareKind.Repotted -> R.string.plant_page_hint_repotted
        CareKind.Harvested -> R.string.plant_page_hint_harvested
        else -> R.string.plant_page_optional
    }
    WordsField(form.notes, { change(form.copy(notes = it)) }, R.string.plant_page_notes, hint, lines = 1)
}

@Composable
private fun Products(form: CareForm, products: List<CareChoice>, words: DiaryText, change: (CareForm) -> Unit) {
    if (products.isEmpty() && form.doses.isEmpty()) {
        Meta(stringResource(R.string.plant_page_no_products))
        return
    }
    Choices(R.string.plant_page_went_in) {
        for (product in products) Choice(form.has(product), product.name) { change(form.toggleProduct(product)) }
    }
    form.doses.forEachIndexed { i, dose ->
        val shown = CareDose.of(form.typedDoses[i])
        val measured = form.litres?.let { litres -> words.measured(shown, litres)?.let { it to litres } }
        NumberField(form.amounts[i], { change(form.amount(i, it)) }, form.amountWrong(i), Modifier.fillMaxWidth(),
            "${CareDose.of(dose).name} (${words.doseUnit(shown)})",
            help = measured?.let { (amount, litres) -> stringResource(R.string.plant_page_measure_out, amount, words.water(litres)) })
    }
}

@Composable
internal fun Choices(label: Int, content: @Composable FlowRowScope.() -> Unit) {
    Column {
        FieldLabel(label)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }
}

/** Two units beside the number they belong to. */
@Composable
private fun Units(label: Int, content: @Composable RowScope.() -> Unit) {
    val name = stringResource(label)
    Row(Modifier.semantics { contentDescription = name }, horizontalArrangement = Arrangement.spacedBy(6.dp), content = content)
}

@Composable
private fun FieldLabel(label: Int) {
    Text(stringResource(label), Modifier.padding(bottom = 6.dp).semantics { heading() }, style = MaterialTheme.typography.labelLarge)
}

@Composable
internal fun Choice(picked: Boolean, label: String, pick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    FilterChip(picked, pick, { Text(label, style = MaterialTheme.typography.labelLarge) }, Modifier.heightIn(min = 48.dp),
        leadingIcon = if (picked) { { Icon(painterResource(R.drawable.ic_check), null, Modifier.size(iconSize(18))) } } else null,
        shape = CircleShape,
        colors = FilterChipDefaults.filterChipColors(labelColor = colors.onSurface, selectedContainerColor = colors.primaryContainer,
            selectedLabelColor = colors.onPrimaryContainer, selectedLeadingIconColor = colors.onPrimaryContainer),
        border = BorderStroke(1.dp, if (picked) colors.primary else colors.outlineVariant))
}

private val CircleShape = RoundedCornerShape(50)

@Composable
private fun WordsField(text: String, change: (String) -> Unit, label: Int, hint: Int?, lines: Int = 3, focused: Boolean = false) {
    val focus = remember { FocusRequester() }
    if (focused) LaunchedEffect(Unit) { focus.requestFocus() }
    // The cursor starts after the text, so a letter typed first doesn't end up in front of it
    var field by remember { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
    if (field.text != text) field = TextFieldValue(text, TextRange(text.length))
    OutlinedTextField(
        field,
        {
            field = it
            if (it.text != text) change(it.text)
        },
        Modifier.fillMaxWidth().focusRequester(focus),
        label = { Text(stringResource(label)) },
        placeholder = hint?.let { { Text(stringResource(it)) } }, minLines = lines, shape = ControlShape,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences))
}

@Composable
private fun NumberField(
    text: String, change: (String) -> Unit, wrong: Boolean, modifier: Modifier, label: String, most: Int? = null, help: String? = null,
) {
    val below = when {
        !wrong -> help
        most == null -> stringResource(R.string.plant_page_not_a_number)
        else -> stringResource(R.string.plant_page_number_range, most.toString())
    }
    OutlinedTextField(text, change, modifier, label = { Text(label) }, placeholder = { Text(stringResource(R.string.plant_page_optional)) },
        isError = wrong, supportingText = below?.let { { Text(it) } }, singleLine = true, shape = ControlShape,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
}

/** The day something happened, today or earlier. */
@Composable
private fun DayField(label: Int, day: LocalDate, today: LocalDate, words: DiaryText, pick: (LocalDate) -> Unit) =
    DayField(stringResource(label), words.picked(day, today), day, today, today, pick = pick)

/** A button that shows a day and opens a calendar. With no [latest] a day to come can be picked too. Days before [earliest] can't. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DayField(name: String, shown: String, day: LocalDate, today: LocalDate, latest: LocalDate?, earliest: LocalDate? = null, pick: (LocalDate) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    val change = stringResource(R.string.plant_page_change_date)
    OutlinedButton({ open = true }, Modifier.fillMaxWidth().heightIn(min = 52.dp).semantics { onClick(change, null) }, shape = ControlShape,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)) {
        Icon(painterResource(R.drawable.ic_calendar), null, Modifier.size(iconSize(20)), tint = MaterialTheme.colorScheme.primary)
        // With large text the day goes under the name instead of being squeezed beside it
        FlowRow(Modifier.weight(1f).padding(start = 12.dp), horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically) {
            Text(name, Modifier.padding(end = 12.dp), style = MaterialTheme.typography.bodyLarge)
            Text(shown, style = MaterialTheme.typography.labelLarge)
        }
    }
    if (!open) return
    // The picker counts in whole days of UTC, whatever zone the phone is in
    fun LocalDate.millis() = atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds()
    val lastYear = latest?.year ?: maxOf(day.year, today.year + 60)
    val state = rememberDatePickerState(day.millis(), yearRange = minOf(day.year, today.year - 60)..lastYear,
        selectableDates = object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long) = (latest == null || utcTimeMillis <= latest.millis()) &&
                (earliest == null || utcTimeMillis >= earliest.millis())
            override fun isSelectableYear(year: Int) = year <= lastYear
        })
    val colours = DatePickerDefaults.colors(containerColor = MaterialTheme.colorScheme.surface)
    DatePickerDialog({ open = false }, colors = colours, confirmButton = {
        TextButton({
            state.selectedDateMillis?.let { pick(Instant.fromEpochMilliseconds(it).toLocalDateTime(TimeZone.UTC).date) }
            open = false
        }) { Text(stringResource(R.string.plant_page_pick_date)) }
    }, dismissButton = { TextButton({ open = false }) { Text(stringResource(R.string.plant_page_cancel)) } }) {
        DatePicker(state, Modifier.verticalScroll(rememberScrollState()), colors = colours)
    }
}

/**
 * What is asked before a history entry is deleted. Recently removed keeps notes and photos, and no
 * other entries. Only editors can open it, so a helper is promised nothing.
 */
internal fun deleteQuestion(kind: TimelineKind?, hasPhotos: Boolean, canEdit: Boolean) = when {
    !canEdit && hasPhotos -> R.string.plant_page_delete_confirm_helper_photos
    !canEdit -> R.string.plant_page_delete_confirm_helper
    kind == TimelineKind.Note && hasPhotos -> R.string.plant_page_delete_confirm_note_photos
    kind == TimelineKind.Note -> R.string.plant_page_delete_confirm_note
    hasPhotos -> R.string.plant_page_delete_confirm_photos
    else -> R.string.plant_page_delete_confirm
}

@Composable
internal fun DeleteDialog(message: String, busy: Boolean, problem: SaveProblem?, close: () -> Unit, delete: () -> Unit) {
    AlertDialog(close, confirmButton = {
        TextButton(delete, enabled = !busy, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
            Text(stringResource(R.string.plant_page_delete_yes))
        }
    }, dismissButton = { TextButton(close, enabled = !busy) { Text(stringResource(R.string.plant_page_keep)) } },
        title = { Text(stringResource(R.string.plant_page_delete), style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(message)
                problem?.let { ProblemLine(stringResource(if (it == SaveProblem.Failed) R.string.plant_page_problem_failed_tap else it.inForm)) }
            }
        }, containerColor = MaterialTheme.colorScheme.surface)
}

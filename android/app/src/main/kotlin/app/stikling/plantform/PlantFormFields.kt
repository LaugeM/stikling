package app.stikling.plantform

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.stikling.R
import app.stikling.core.care.SubjectType
import app.stikling.identify.IdentifyButton
import app.stikling.core.care.WateringForm
import app.stikling.core.names.NameField
import app.stikling.core.names.NameSuggester
import app.stikling.core.names.NameSuggestion
import app.stikling.core.names.PlantNames
import app.stikling.core.plantform.FormPlant
import app.stikling.core.plantform.PlantFormChecks
import app.stikling.core.plantform.PlantFormChoices
import app.stikling.core.plantform.PlantFormDraft
import app.stikling.core.plantform.PlantFormProblem
import app.stikling.core.plantform.PlantFormRecords
import app.stikling.core.plantform.cameInside
import app.stikling.plants.ControlShape
import app.stikling.plants.DayField
import app.stikling.plants.DiaryText
import app.stikling.rooms.Hint
import app.stikling.rooms.LinkButton
import app.stikling.rooms.PickChip
import app.stikling.today.SubjectNames
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate

/** The form as it is drawn: what is typed, what there is to pick from, and how to change it. */
internal class FormUi(
    val draft: PlantFormDraft, private val state: PlantFormState, val records: PlantFormRecords, val choices: PlantFormChoices,
    val text: PlantFormText, val names: SubjectNames, val days: DiaryText,
    /** Changes the newest draft, so two quick changes both count. */
    val openFeeds: (() -> Unit)? = null,
    val update: ((PlantFormDraft) -> PlantFormDraft) -> Unit,
) {
    val today = state.today
    val suggester = state.names
    val language = if (text.danish) "da" else "en"
    val topWatered get() = draft.wateringForm(records::selfWatering) == WateringForm.TopWatered
    val reservoir get() = draft.wateringForm(records::selfWatering) == WateringForm.Reservoir
    val isYoung = draft.isNew && draft.opened["parentPlantId"].let { it != null && it != kotlinx.serialization.json.JsonNull }

    fun potName(id: String): String? = (choices.potsFor(false, id) + choices.potsFor(true, id)).firstOrNull { it.id == id }?.let(text::pot)

    /** What is wrong with a box: a number that can't be read, or what the last try to save said while it is unchanged. */
    fun error(field: String): String? {
        if (draft.isWrong(field, text.units)) return text.problem(PlantFormProblem.NotANumber)
        val was = state.refused ?: return null
        val error = state.errors.firstOrNull { it.field == field } ?: return null
        val same = (listOf(field) + related[field].orEmpty()).all { was.values[it] == draft.values[it] && was.typed[it] == draft.typed[it] } &&
            was.newRoom == draft.newRoom && was.newSpot == draft.newSpot
        return if (same) text.problem(error.problem, error.number) else null
    }

    private companion object {
        val related = mapOf(
            "genus" to listOf("nickname", "nameQualifier"), "nameQualifier" to listOf("genus", "species"),
            "outerPotId" to listOf("innerPotId"), "dryWeightGrams" to listOf("wateredWeightGrams"),
            // A propagation's
            "initialCount" to listOf("pottedUpCount", "failedCount", "givenAwayCount"), "rootedOn" to listOf("startedOn"),
            "firstRootOn" to listOf("startedOn"), "firstLeafOn" to listOf("startedOn"), "firstGerminatedOn" to listOf("startedOn"), "seedsGerminated" to listOf("initialCount"),
        )
    }
}

/** A box for a number, which keeps what is typed also when it can't be read. */
@Composable
internal fun NumberBox(ui: FormUi, key: String, label: String, modifier: Modifier = Modifier, example: String? = null, help: String? = null, whole: Boolean = false,
    showsError: Boolean = true) {
    TextBox(ui.text.box(ui.draft, key), { typed -> ui.update { it.number(key, typed, ui.text.units) } }, label, modifier, example, help,
        ui.error(key), keyboard = if (whole) KeyboardType.Number else KeyboardType.Decimal, showsError = showsError)
}

@Composable
internal fun PlainBox(
    ui: FormUi, key: String, label: Int, example: Int? = null, help: Int? = null, lines: Int = 1, correct: Boolean = true,
    capitals: KeyboardCapitalization = KeyboardCapitalization.Sentences,
) {
    TextBox(ui.draft.text(key), { typed -> ui.update { it.write(key, typed) } }, stringResource(label),
        example = example?.let { stringResource(it) }, help = help?.let { stringResource(it) }, error = ui.error(key), lines = lines,
        correct = correct, capitals = capitals)
}

/** A menu for a choice the record has under [key]. */
@Composable
internal fun ChoiceBox(ui: FormUi, key: String, label: Int, names: List<String>, none: Int = R.string.plant_form_not_set, help: Int? = null) {
    Dropdown(stringResource(label), ui.draft.choice(key), listOf(null to stringResource(none)) + names.map { it to ui.text.choice(key, it) },
        error = ui.error(key), help = help?.let { stringResource(it) }) { picked -> ui.update { it.pick(key, picked) } }
}

@Composable
internal fun NameGroup(ui: FormUi, numberOnTop: Boolean, openSure: Boolean) {
    val draft = ui.draft
    Group(R.string.plant_form_name) {
        BotanicalBoxes(ui, identify = SubjectType.Plant)
        Sureness(ui, openSure)
        PlainBox(ui, "nickname", R.string.plant_form_nickname, R.string.plant_form_nickname_example, R.string.plant_form_name_hint)
        if (numberOnTop) NumberOnPot(ui)
        if (draft.isNew && !ui.isYoung && draft.copyOf == null) Others(ui)
    }
}

/** How sure the name is and where the plant is from, behind a line of their own until they are asked for. */
@Composable
internal fun Sureness(ui: FormUi, open: Boolean) {
    var sure by rememberSaveable { mutableStateOf(open) }
    val error = ui.error("nameQualifier")
    if (sure || error != null) {
        ChoiceBox(ui, "nameQualifier", R.string.plant_form_how_sure, PlantFormDraft.sureness, none = R.string.plant_form_sure)
        PlainBox(ui, "nameNote", R.string.plant_form_locality, R.string.plant_form_locality_example, correct = false)
        Hint(stringResource(R.string.plant_form_names_credit))
    } else LinkButton(stringResource(R.string.plant_form_not_sure), { sure = true })
}

/** Genus, species and cultivar, each with names to tap while it is typed in. */
@Composable
internal fun BotanicalBoxes(
    ui: FormUi, genusExample: Int = R.string.plant_form_genus_example, speciesExample: Int = R.string.plant_form_species_example,
    cultivarExample: Int? = R.string.plant_form_cultivar_example,
    identify: SubjectType? = null,
) {
    val draft = ui.draft
    NameBoxes(
        identify = { clearSearch ->
            if (identify != null) IdentifyButton(draft.id, identify, LocalFormPhotos.current) { suggestion ->
                clearSearch()
                ui.update(suggestion::fill)
            }
        },
        genus = draft.text("genus"),
        species = draft.text("species"),
        cultivar = draft.text("cultivar"),
        showSpecies = PlantNames.showSpecies(draft.choice("nameQualifier")),
        suggester = ui.suggester,
        errorAt = { key -> ui.error(key) },
        change = { changes -> ui.update { current -> changes.entries.fold(current) { d, (k, v) -> d.write(k, v) } } },
        genusExample = genusExample, speciesExample = speciesExample, cultivarExample = cultivarExample,
    )
}

/**
 * Genus, species and cultivar, each with names to tap while it is typed in. It knows no [FormUi]: the texts, how sure
 * the name is, the suggester, and what to do with an error or a change are given in. [change] gets a map of field name
 * to new text, from a box that was typed in or a suggestion that was tapped. The species box is left out when
 * [showSpecies] is false, as when sp. or a lost name is chosen, and [everyday] is the line with the everyday name
 * shown under the cultivar box.
 */
@Composable
internal fun NameBoxes(
    genus: String,
    species: String,
    cultivar: String,
    showSpecies: Boolean = true,
    everyday: String? = null,
    suggester: NameSuggester?,
    errorAt: (String) -> String?,
    change: (Map<String, String>) -> Unit,
    modifier: Modifier = Modifier,
    genusLabel: Int = R.string.plant_form_genus,
    genusExample: Int = R.string.plant_form_genus_example,
    speciesLabel: Int = R.string.plant_form_species,
    speciesExample: Int = R.string.plant_form_species_example,
    cultivarLabel: Int = R.string.plant_form_cultivar,
    cultivarExample: Int? = R.string.plant_form_cultivar_example,
    suggestedLabel: Int = R.string.plant_form_suggested,
    nowLabel: Int = R.string.plant_form_now,
    identify: @Composable (() -> Unit) -> Unit = {},
) {
    var typing by rememberSaveable { mutableStateOf<NameField?>(null) }
    val focus = remember { NameField.entries.associateWith { FocusRequester() } }
    // Read the saved field once, before the new text fields start reporting focus.
    var restoreFocus by remember { mutableStateOf(typing) }
    // A window that has just come up may put the cursor in its first field, so wait until it has.
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(windowFocused) {
        if (!windowFocused) return@LaunchedEffect
        val field = restoreFocus ?: return@LaunchedEffect
        restoreFocus = null
        if (field == NameField.Species && !showSpecies) typing = null else focus.getValue(field).requestFocus()
    }
    // Each box starts with no chips while its own words are looked up.
    val found by key(typing, genus, species, cultivar, suggester) {
        produceState(emptyList<NameSuggestion>()) {
            val field = typing
            val names = suggester
            value = if (field == null || names == null) emptyList()
                else withContext(Dispatchers.Default) { synchronized(names) { names.suggest(field, genus, species, cultivar) } }
        }
    }
    fun pick(field: NameField, name: NameSuggestion) {
        change(buildMap {
            put("genus", name.genus)
            if (field != NameField.Genus) name.species?.let { put("species", it) }
            if (field == NameField.Cultivar) put("cultivar", name.cultivar.orEmpty())
        })
        when (field) {
            NameField.Genus -> if (showSpecies) NameField.Species else NameField.Cultivar
            NameField.Species -> NameField.Cultivar
            NameField.Cultivar -> null
        }?.let { focus.getValue(it).requestFocus() }
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        var search by rememberSaveable { mutableIntStateOf(0) }
        key(search) {
            NameSearchBox(suggester, onPick = { name ->
                change(mapOf(
                    "genus" to name.genus,
                    "species" to name.species.orEmpty(),
                    "cultivar" to name.cultivar.orEmpty(),
                ))
            })
        }
        identify { search++ }
        for ((field, key, words) in buildList {
            add(Triple(NameField.Genus, "genus", genusLabel to genusExample))
            if (showSpecies) add(Triple(NameField.Species, "species", speciesLabel to speciesExample))
            add(Triple(NameField.Cultivar, "cultivar", cultivarLabel to cultivarExample))
        }) {
            val view = remember { BringIntoViewRequester() }
            val shown = if (typing == field) found else emptyList()
            LaunchedEffect(shown.isEmpty()) { if (shown.isNotEmpty()) view.bringIntoView() }
            Column(Modifier.bringIntoViewRequester(view)) {
                val boxError = errorAt(key)
                OutlinedTextField(
                    when (field) {
                        NameField.Genus -> genus
                        NameField.Species -> species
                        NameField.Cultivar -> cultivar
                    },
                    { typed -> change(mapOf(key to typed)) },
                    Modifier.fillMaxWidth().focusRequester(focus.getValue(field)).onFocusChanged {
                        // A turned screen loses the cursor as it closes and is saved after that, and the new one starts
                        // without it. Neither means that the person left the box.
                        if (it.isFocused) typing = field
                        else if (typing == field && restoreFocus == null && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) typing = null
                    }.semantics { if (boxError != null) error(boxError) },
                    label = { Text(stringResource(words.first)) }, placeholder = words.second?.let { { Text(stringResource(it)) } },
                    isError = boxError != null, singleLine = true, shape = ControlShape,
                    keyboardOptions = KeyboardOptions(if (field == NameField.Species) KeyboardCapitalization.None else KeyboardCapitalization.Sentences,
                        autoCorrectEnabled = false, imeAction = ImeAction.Next),
                )
                Below(boxError, null)
                if (shown.isNotEmpty()) {
                    val label = stringResource(suggestedLabel)
                    FlowRow(Modifier.padding(top = 4.dp).semantics { contentDescription = label }, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (name in shown) NameChip(field, name, genus, species, nowLabel) { pick(field, name) }
                    }
                }
                if (field == NameField.Cultivar && everyday != null) {
                    Text(everyday, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

/** Only what the box needs: a species on its own when the genus is there already, and an old name with the new one. */
@Composable
private fun NameChip(field: NameField, name: NameSuggestion, genus: String, species: String, nowLabel: Int, pick: () -> Unit) {
    val sameGenus = PlantNames.genus(genus).equals(name.genus, ignoreCase = true)
    val old = name.formerly
    val now = listOfNotNull(name.genus, name.species.takeIf { field == NameField.Species }).joinToString(" ")
    val shown = when (field) {
        NameField.Genus -> old ?: name.genus
        NameField.Species -> old?.let { if (PlantNames.genus(genus).equals(it.substringBefore(' '), ignoreCase = true)) it.substringAfter(' ') else it }
            ?: if (sameGenus) name.species.orEmpty() else now
        NameField.Cultivar -> "'${name.cultivar}'"
    }
    val note = when {
        old != null -> stringResource(nowLabel, now)
        field != NameField.Cultivar -> null
        !sameGenus -> listOfNotNull(name.genus, name.species).joinToString(" ")
        species.isBlank() -> name.species
        else -> null
    }
    SuggestedName(shown, note, italic = field != NameField.Cultivar, pick)
}

/** A name to tap, with what it doesn't say itself after it. */
@Composable
internal fun SuggestedName(name: String, note: String?, italic: Boolean, pick: () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Surface(pick, Modifier.padding(vertical = 4.dp), shape = androidx.compose.foundation.shape.RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.surface, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
        Text(buildAnnotatedString {
            if (italic) withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(name) } else append(name)
            if (note != null) withStyle(SpanStyle(color = muted)) { append(" $note") }
        }, Modifier.padding(horizontal = 14.dp, vertical = 9.dp), style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
internal fun NumberOnPot(
    ui: FormUi, example: Int = R.string.plant_form_number_example, hint: Int = R.string.plant_form_number_hint,
    /** Offers the next number that is free, which is no use where the number follows a parent's. */
    offersNext: Boolean = true,
) {
    val typed = ui.draft.text("collectionNumber")
    val clashes = remember(typed, ui.choices) { PlantFormChecks.clashes(typed, ui.draft.id, ui.choices.plants, ui.choices.batches, ui.language) }
    val number = PlantFormChecks.number(typed)
    TextBox(
        typed, { text -> ui.update { it.write("collectionNumber", text) } }, stringResource(R.string.plant_form_number),
        example = stringResource(example),
        help = when {
            number == null -> stringResource(hint)
            clashes.isEmpty() -> null
            else -> stringResource(if (clashes.size == 1) R.string.plant_form_clash_one else R.string.plant_form_clash_some, allOf(clashes.map { it.name }), number)
        },
        error = if (PlantFormChecks.numberFits(typed)) null else ui.text.problem(PlantFormProblem.NumberNotValid),
        correct = false, capitals = KeyboardCapitalization.None,
    )
    if (number == null && offersNext) {
        val next = remember(ui.choices) { PlantFormChecks.nextNumber(ui.choices.plants) }
        LinkButton(stringResource(R.string.plant_form_number_use, next.toString()), { ui.update { it.write("collectionNumber", next.toString()) } })
    }
}

@Composable
private fun allOf(names: List<String>): String = if (names.size < 2) names.joinToString()
    else stringResource(R.string.plant_form_and, names.dropLast(1).joinToString(", "), names.last())

/** What the collection's other plants with the same name have to say about it. */
@Composable
private fun Others(ui: FormUi) {
    val plant = ui.draft.plant
    val plants = ui.choices.plants
    val died = remember(plant, plants) { PlantFormChecks.diedBefore(plant, plants, ui.language) }
    val notAgain = remember(plant, plants) { PlantFormChecks.wouldNotGetAgain(plant, plants, ui.language) }
    val same = remember(plant, plants) { PlantFormChecks.sameName(plant, plants, ui.language) }
    fun name(one: FormPlant) = ui.names.plant(one.plant).text
    if (died.isNotEmpty()) Hint(stringResource(if (died.size == 1) R.string.plant_form_died_one else R.string.plant_form_died_some,
        died.joinToString("; ") { listOfNotNull(name(it), it.cause).joinToString(", ") }))
    if (notAgain.size == 1) notAgain.single().let { one ->
        val why = one.getAgainWhy
        Hint(if (why == null) stringResource(R.string.plant_form_not_again_no_why, name(one)) else stringResource(R.string.plant_form_not_again, name(one), why))
    }
    if (notAgain.size > 1) Hint(stringResource(R.string.plant_form_not_again_some,
        notAgain.joinToString("; ") { listOfNotNull(name(it), it.getAgainWhy).joinToString(": ") }))
    if (same.isNotEmpty()) Hint(stringResource(R.string.plant_form_already_have, allOf(same.map(::name))) + " " +
        stringResource(R.string.plant_form_adding_again))
}

@Composable
internal fun PlaceGroup(ui: FormUi) = Group(R.string.plant_form_lives) {
    PlacePicker(ui)
    val draft = ui.draft
    if (draft.cameInside(ui.records.places)) {
        ChipLabel(stringResource(R.string.plant_form_back_outside))
        Hint(stringResource(R.string.plant_form_back_outside_note))
        val length = ui.choices.settings.quarantineDays
        Tick(pluralStringResource(R.plurals.plant_form_back_quarantine, length, length.toString()), draft.backQuarantine) { on ->
            ui.update { it.copy(backQuarantine = on) }
        }
        Tick(stringResource(R.string.plant_form_back_checked), draft.backChecked) { on -> ui.update { it.copy(backChecked = on) } }
    }
}

/** A room and a spot in it, or a new one. */
@Composable
internal fun PlacePicker(ui: FormUi) {
    val draft = ui.draft
    val rooms = ui.choices.rooms
    // A place that was merged into another one is that one now
    val placeId = draft.placeId?.let { ui.records.places.find(it)?.id ?: it }
    val room = rooms.firstOrNull { room -> room.id == placeId || room.spots.any { it.id == placeId } }
    Chips {
        PickChip(stringResource(R.string.act_potup_no_room), placeId == null && draft.newRoom == null, { ui.update { it.pickPlace(null) } })
        for (one in rooms) PickChip(one.name, one == room, { ui.update { it.pickPlace(one.id) } })
        // A room that isn't in use any more is still the plant's until another one is picked
        if (placeId != null && room == null) ui.records.places.nameOf(placeId)?.let { PickChip(it, true, {}) }
        PickChip(stringResource(R.string.act_potup_new_room), draft.newRoom != null, { ui.update { it.typeRoom("") } })
    }
    val error = ui.error("placeId")
    if (error != null) Below(error, null)
    draft.newRoom?.let { typed ->
        TextBox(typed, { text -> ui.update { it.typeRoom(text) } }, stringResource(R.string.act_potup_new_room_label),
            example = stringResource(R.string.act_potup_room_example))
    }
    if (room != null) {
        ChipLabel(stringResource(R.string.act_potup_spot_in, room.name))
        Chips {
            PickChip(stringResource(R.string.act_potup_anywhere, room.name), placeId == room.id && draft.newSpot == null,
                { ui.update { it.pickPlace(room.id) } })
            for (spot in room.spots) PickChip(spot.name, placeId == spot.id, { ui.update { it.pickPlace(spot.id) } })
            PickChip(stringResource(R.string.act_potup_new_spot), draft.newSpot != null, { ui.update { it.typeSpot(room.id, "") } })
        }
        draft.newSpot?.let { typed ->
            TextBox(typed, { text -> ui.update { it.typeSpot(room.id, text) } }, stringResource(R.string.act_potup_new_spot_label, room.name),
                example = stringResource(R.string.act_potup_spot_example))
        }
    }
}

@Composable
internal fun OriginGroup(ui: FormUi, parentActions: @Composable () -> Unit = {}) {
    val draft = ui.draft
    Group(R.string.plant_form_from) {
        val settings = ui.choices.settings
        Dropdown(stringResource(R.string.plant_form_how_got), draft.origin, PlantFormDraft.origins.map { it to ui.text.origin(it) }) { picked ->
            if (picked != null) ui.update { it.pickOrigin(picked, ui.today, settings.quarantineNew, settings.quarantineDays) }
        }
        // A value already chosen stays if the origin changes, it just isn't shown
        if (draft.asksHowRaised) ChoiceBox(ui, "raisedAs", R.string.plant_form_how_raised, PlantFormDraft.raised, R.string.plant_form_not_said,
            R.string.plant_form_raised_help)
        AcquiredOn(ui)
        if (draft.asksParent) {
            ParentPicker(ui)
            parentActions()
        }
        if (!draft.isNew) {
            Tick(stringResource(R.string.plant_form_elsewhere), draft.flag("livesElsewhere")) { on -> ui.update { it.set("livesElsewhere", on) } }
            if (draft.flag("livesElsewhere")) PlainBox(ui, "livesWith", R.string.plant_form_whose, R.string.plant_form_whose_example,
                R.string.plant_form_elsewhere_note)
        }
        SellerBox(ui)
        if (draft.isBought) NumberBox(ui, "pricePaid", stringResource(R.string.plant_form_price))
    }
}

/** The day it was got, as far as it is known: `LooseDateInput`. */
@Composable
private fun AcquiredOn(ui: FormUi) {
    val stored = ui.draft.choice("acquiredOn")
    var chosen by rememberSaveable { mutableIntStateOf(DAY) }
    val length = stored?.length?.takeIf { it == YEAR || it == MONTH || it == DAY } ?: chosen
    // The first day of what is known
    val start = stored?.let { (it + "-01-01").take(DAY) }?.let { try { LocalDate.parse(it) } catch (_: IllegalArgumentException) { null } }
    fun set(day: LocalDate?, to: Int = length) = ui.update { it.pick("acquiredOn", day?.toString()?.take(to)) }
    val label = stringResource(R.string.plant_form_when)
    ChipLabel(label)
    Chips {
        for ((size, name) in listOf(DAY to R.string.plant_form_when_day, MONTH to R.string.plant_form_when_month, YEAR to R.string.plant_form_when_year)) {
            PickChip(stringResource(name), length == size, {
                chosen = size
                set(start, size)
            })
        }
    }
    val none = stringResource(R.string.plant_form_not_set)
    when (length) {
        DAY -> DayField(label, start?.let { ui.days.picked(it, ui.today) } ?: none, start ?: ui.today, ui.today, ui.today) { set(it) }
        else -> FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp), maxItemsInEachRow = 2) {
            val year = start?.year ?: ui.today.year
            if (length == MONTH) Dropdown(stringResource(R.string.plant_form_when_month), start?.month?.ordinal?.let { (it + 1).toString() },
                // No month to come can be picked
                listOf(null to none) + (1..if (year == ui.today.year) ui.today.month.ordinal + 1 else 12).map { it.toString() to ui.text.monthName(it) },
                Modifier.weight(1f).widthIn(min = 140.dp)) { picked -> set(picked?.let { LocalDate(year, it.toInt(), 1) }) }
            YearBox(ui, start?.year, Modifier.weight(1f).widthIn(min = 120.dp)) { picked ->
                set(picked?.let {
                    val month = if (length == MONTH) start?.month?.ordinal?.plus(1) ?: 1 else 1
                    LocalDate(it, if (it == ui.today.year) month.coerceAtMost(ui.today.month.ordinal + 1) else month, 1)
                })
            }
        }
    }
    val error = ui.error("acquiredOn")
    Below(error, null)
    if (ui.draft.dayFromPhotos != null && stored == ui.draft.dayFromPhotos) {
        Hint(stringResource(R.string.plant_form_when_from_photos))
        LinkButton(stringResource(R.string.plant_form_when_use_today), { ui.update { it.keepToday(ui.today) } })
    }
    CopiedPlantDate(ui)
    if (!ui.draft.isNew && stored != null) LinkButton(stringResource(R.string.plant_form_clear), { set(null) })
}

private const val YEAR = 4
private const val MONTH = 7
private const val DAY = 10

@Composable
private fun YearBox(ui: FormUi, year: Int?, modifier: Modifier, pick: (Int?) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    val none = stringResource(R.string.plant_form_not_set)
    val label = stringResource(R.string.plant_form_year)
    PickField(label, year?.toString() ?: none, modifier) { open = true }
    if (open) PickSheet(label, none, (ui.today.year downTo 1900).map { it.toString() to it.toString() }, year?.toString(), { open = false }) {
        pick(it?.toInt())
        open = false
    }
}

/** The plant it came from. [other] is one that is saved along with the form: its id, its name and whose it is. */
@Composable
internal fun ParentPicker(
    ui: FormUi, title: String = stringResource(R.string.plant_form_parent), none: String = stringResource(R.string.plant_form_parent_none),
    other: Triple<String, String, String?>? = null,
    pick: (String?) -> Unit = { id -> ui.update { it.pick("parentPlantId", id) } },
) {
    var open by rememberSaveable { mutableStateOf(false) }
    val picked = ui.draft.choice("parentPlantId")
    fun label(name: String, elsewhere: Boolean, owner: String?) = when {
        !elsewhere -> name
        owner != null -> ui.text.text(R.string.plant_form_parent_lives_with, name, owner)
        else -> ui.text.text(R.string.plant_form_parent_not_yours, name)
    }
    fun label(one: FormPlant) = label(ui.names.plant(one.plant).text, one.plant.livesElsewhere, one.livesWith)
    // Once it is saved it is among the plants
    val added = other?.takeIf { (id) -> ui.choices.plants.none { it.plant.id == id } }?.let { (id, name, owner) -> id to label(name, true, owner) }
    val now = ui.choices.plants.firstOrNull { it.plant.id.equals(picked, ignoreCase = true) }?.let { it.plant.id to label(it) }
        ?: added?.takeIf { it.first == picked }
    PickField(title, if (picked == null) none else now?.second ?: stringResource(R.string.plants_missing), error = ui.error("parentPlantId")) { open = true }
    if (open) {
        val possible = remember(ui.choices, added) {
            PlantFormChecks.possibleParents(ui.draft.id, ui.choices.plants, ui.language).map { it.plant.id to label(it) } + listOfNotNull(added)
        }
        PickSheet(title, none, possible, now?.first, { open = false }) { id ->
            pick(id)
            open = false
        }
    }
    if (picked != null) Tick(stringResource(R.string.plant_form_parent_guess), ui.draft.flag("parentIsGuess")) { on -> ui.update { it.set("parentIsGuess", on) } }
}

@Composable
internal fun SellerBox(ui: FormUi, example: Int = R.string.plant_form_seller_example) =
    SellerBox(ui.draft.seller.orEmpty(), ui.choices.sellers, ui.draft.openedSeller.orEmpty(), example) { text ->
        ui.update { it.copy(seller = text.ifEmpty { null }) }
    }

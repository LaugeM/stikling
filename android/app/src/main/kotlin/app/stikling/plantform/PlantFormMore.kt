package app.stikling.plantform

import androidx.compose.foundation.layout.*
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.guides.CareGuide
import app.stikling.guides.CareGuideLink
import app.stikling.core.fields.FieldKind
import app.stikling.core.model.GrowingMedium
import app.stikling.core.plantcare.SpeciesCareBook
import app.stikling.core.plantcare.fills
import app.stikling.core.plantform.FormField
import app.stikling.core.plantform.PlantFormDraft
import app.stikling.core.propagations.PotUpSheetRules
import app.stikling.core.today.GoodMonthKind
import app.stikling.plantcare.FormCareOffer
import app.stikling.plantcare.rememberSpeciesCare
import app.stikling.plants.DayField
import app.stikling.rooms.Hint
import app.stikling.rooms.LinkButton
import app.stikling.rooms.PickChip
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone

/** The parts of [draft] that open by themselves when a plant is edited, because there is something in them. */
internal fun foldsInUse(draft: PlantFormDraft, form: FormUi): Set<Fold> = if (draft.isNew) emptySet() else buildSet {
    fun has(vararg keys: String) = keys.any { draft.choice(it) != null }
    fun holds(vararg keys: String) = keys.any { form.text.box(draft, it).isNotEmpty() }
    if (has("light")) add(Fold.Light)
    if (has("likesLight", "likesWater", "likesHumidity", "growingSeason", "restHow") || holds("lowestTemperature") || draft.flag("eatsIt") ||
        GoodMonthKind.entries.any { draft.goodMonths(it).isNotEmpty() }) add(Fold.Likes)
    if (has("soilMixId", "innerPotId", "outerPotId")) add(Fold.Pot)
    if (!draft.flag("wateringReminder") || has("waterBy", "wateringFeedId", "waterType") || holds("waterAt", "dryWeightGrams", "wateredWeightGrams"))
        add(Fold.Watering)
    if (draft.text("sitterNote").isNotBlank()) add(Fold.Sitter)
    if (has("spare")) add(Fold.Swap)
    if (draft.names("tags").isNotEmpty()) add(Fold.Tags)
    if (draft.names("needsAHand").isNotEmpty()) add(Fold.Hand)
    if (draft.names("traits").isNotEmpty()) add(Fold.Traits)
    if (form.choices.fields.any { draft.ownField(it.id).isNotEmpty() }) add(Fold.Fields)
    if (draft.hasArrival) add(Fold.Arrival)
}

/** Everything under More details, each part folded away on its own. */
@Composable
internal fun MoreDetails(ui: FormUi, numberOnTop: Boolean, open: Set<Fold>, toggle: (Fold) -> Unit,
    lightOffer: (@Composable ColumnScope.() -> Unit)? = null) {
    val shown = Fold.entries.filter {
        when (it) {
            Fold.About, Fold.Quarantine -> ui.draft.isNew
            Fold.Number -> !numberOnTop
            Fold.Arrival -> ui.draft.asksArrival || ui.draft.hasArrival
            else -> true
        }
    }
    // Read the same offer even while Likes is folded away, so the person knows to open it.
    val careBook = rememberSpeciesCare()
    val hasCareOffer = careBook.find(ui.draft)?.fills(ui.draft)?.isNotEmpty() == true
    MoreDetails(shown, { it.title }, { ui.text.summary(it, ui.draft, ui, hasCareOffer) }, open, toggle) {
        Inside(it, ui, careBook, lightOffer)
    }
}

/** The [shown] parts in one card, each folded away until it is tapped. */
@Composable
internal fun <F : Enum<F>> MoreDetails(
    shown: List<F>, title: (F) -> Int, summary: (F) -> String, open: Set<F>, toggle: (F) -> Unit, inside: @Composable ColumnScope.(F) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.plant_form_more), Modifier.padding(horizontal = 4.dp).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
        FoldCard {
            shown.forEachIndexed { i, fold ->
                if (i > 0) HorizontalDivider()
                key(fold) { FoldRow(stringResource(title(fold)), summary(fold), fold in open, { toggle(fold) }) { inside(fold) } }
            }
        }
    }
}

@Composable
private fun ColumnScope.Inside(fold: Fold, ui: FormUi, careBook: SpeciesCareBook, lightOffer: (@Composable ColumnScope.() -> Unit)? = null) {
    val draft = ui.draft
    when (fold) {
        Fold.Light -> {
            ChoiceBox(ui, "light", R.string.plant_form_light_stands, PlantFormDraft.lights)
            if (lightOffer != null) lightOffer(this)
        }
        Fold.Likes -> Likes(ui, careBook)
        Fold.Pot -> PotAndSoil(ui)
        Fold.Watering -> Watering(ui)
        Fold.About -> AboutBox(ui)
        Fold.Sitter -> SitterBox(ui)
        Fold.Swap -> ChoiceBox(ui, "spare", R.string.plant_form_swap_offered, PlantFormDraft.spares, R.string.plant_form_swap_none, R.string.plant_form_swap_help)
        // The two the web suggests to begin with are the same in both languages
        Fold.Tags -> Words(ui, "tags", ui.choices.tags + listOf("Variegated", "Rare"), null)
        Fold.Hand -> Words(ui, "needsAHand", ui.choices.hands + listOf(R.string.plant_form_hand_high, R.string.plant_form_hand_hanging,
            R.string.plant_form_hand_heavy).map { stringResource(it) }, R.string.plant_form_hand_hint)
        Fold.Traits -> Words(ui, "traits", ui.choices.traits, R.string.plant_form_traits_hint)
        Fold.Quarantine -> Quarantine(ui)
        Fold.Fields -> {
            for (field in ui.choices.fields) key(field.id) { OwnFieldBox(ui, field) }
            LocalOwnFieldOffer.current?.invoke()
            Hint(stringResource(R.string.plant_form_fields_help))
        }
        Fold.Number -> NumberOnPot(ui)
        Fold.Arrival -> Arrival(ui)
    }
}

/** How it was when it arrived: `ArrivalFields`. */
@Composable
internal fun Arrival(ui: FormUi) {
    val draft = ui.draft
    ArrivalRating(ui.text, draft.choice("arrivedIn")) { name -> ui.update { it.pick("arrivedIn", name) } }
    ArrivalProblems(ui.text, draft.names("arrivalProblems")) { name -> ui.update { it.toggle("arrivalProblems", name) } }
    PlainBox(ui, "arrivalNote", R.string.plant_form_arrival_note, R.string.plant_form_arrival_note_example, R.string.plant_form_arrival_note_hint)
}

/** A second tap on the picked one takes it off again. */
@Composable
internal fun ArrivalRating(text: PlantFormText, picked: String?, pick: (String?) -> Unit) {
    ChipLabel(stringResource(R.string.plant_form_arrival_how))
    Chips {
        for (name in PlantFormDraft.arrivals) PickChip(text.choice("arrivedIn", name), picked == name, { pick(name.takeUnless { picked == name }) })
    }
}

@Composable
internal fun ArrivalProblems(text: PlantFormText, picked: Collection<String>, toggle: (String) -> Unit) {
    ChipLabel(stringResource(R.string.plant_form_arrival_wrong))
    Chips { for (name in PlantFormDraft.arrivalProblems) PickChip(text.choice("arrivalProblems", name), name in picked, { toggle(name) }) }
}

@Composable
internal fun SitterBox(ui: FormUi) = PlainBox(ui, "sitterNote", R.string.plant_form_sitter_note, help = R.string.plant_form_sitter_help, lines = 3)

@Composable
internal fun AboutBox(ui: FormUi, label: Int = R.string.plant_form_about, help: Int = R.string.plant_form_about_help) =
    PlainBox(ui, "notes", label, help = help, lines = 3)

@Composable
internal fun Words(ui: FormUi, key: String, suggestions: List<String>, hint: Int?, keepTyping: Boolean = false) {
    WordPicker(ui.draft.names(key), suggestions, PlantFormDraft::sameWord, keepTyping = keepTyping) { words -> ui.update { it.list(key, words) } }
    if (hint != null) Hint(stringResource(hint))
}

@Composable
private fun Likes(ui: FormUi, careBook: SpeciesCareBook) {
    FormCareOffer(ui, careBook)
    ChoiceBox(ui, "likesLight", R.string.plant_form_likes_light, PlantFormDraft.lights)
    ChoiceBox(ui, "likesWater", R.string.plant_form_water, PlantFormDraft.waterNeeds)
    WithInfo(R.string.plant_form_humidity_topic, R.string.plant_form_humidity_help) {
        ChoiceBox(ui, "likesHumidity", R.string.plant_form_humidity, PlantFormDraft.humidities)
    }
    ChoiceBox(ui, "growingSeason", R.string.plant_form_season, PlantFormDraft.seasons)
    if (ui.draft.choice("growingSeason").let { it == "Summer" || it == "Winter" }) ChoiceBox(ui, "restHow", R.string.plant_form_rests, PlantFormDraft.rests)
    // A minus sign isn't on every phone's number keyboard, so this one gets the ordinary one
    TextBox(ui.text.box(ui.draft, "lowestTemperature"), { typed -> ui.update { it.number("lowestTemperature", typed, ui.text.units) } },
        "${stringResource(R.string.plant_form_lowest)} (${ui.text.degrees})", help = stringResource(R.string.plant_form_lowest_help),
        error = ui.error("lowestTemperature"), correct = false)
    ChipLabel(stringResource(R.string.plant_form_good_months))
    Hint(stringResource(R.string.plant_form_good_months_help))
    for (kind in GoodMonthKind.entries) key(kind) {
        var open by rememberSaveable { mutableStateOf(false) }
        val picked = ui.draft.goodMonths(kind)
        val name = ui.text.months(kind)
        LinkButton(stringResource(R.string.plant_form_good_months_value, name, ui.text.months(picked)), { open = !open })
        if (open) Chips {
            for (month in 1..12) {
                val label = stringResource(R.string.plant_form_good_months_button, ui.text.monthName(month), name)
                Box(Modifier.semantics(mergeDescendants = true) { contentDescription = label }) {
                    PickChip(ui.text.monthShort(month), month in picked, { ui.update { it.toggleMonth(kind, month) } })
                }
            }
        }
    }
    SwitchRow(stringResource(R.string.plant_form_eats), ui.draft.flag("eatsIt"), stringResource(R.string.plant_form_eats_help)) { on ->
        ui.update { it.set("eatsIt", on) }
    }
}

@Composable
private fun PotAndSoil(ui: FormUi) {
    val draft = ui.draft
    Dropdown(stringResource(R.string.plant_form_grows_in), draft.medium.name, GrowingMedium.entries.map { it.name to ui.text.medium(it) },
        help = ui.text.mediumHelp(draft.medium)) { picked -> if (picked != null) ui.update { it.pickMedium(picked) } }
    val from = stringResource(if (draft.isNew) R.string.plant_form_add else R.string.plant_form_edit)
    if (draft.medium == GrowingMedium.Leca || draft.medium == GrowingMedium.Pon) {
        CareGuideLink(CareGuide.SemiHydro, from, draft.medium)
    }
    if (draft.offersTransition) Tick(stringResource(R.string.plant_form_track), draft.trackTransition, stringResource(R.string.plant_form_track_note)) { on ->
        ui.update { it.copy(trackTransition = on) }
    }
    Mix(ui)
    PotBox(ui, outer = false)
    PotSize(ui)
    PotBox(ui, outer = true)
    if (draft.choice("outerPotId") != null) {
        WithInfo(R.string.plant_form_outer_water_topic, R.string.plant_form_outer_water_info) {
            Tick(stringResource(R.string.plant_form_outer_water), draft.flag("waterInOuterPot")) { on -> ui.update { it.set("waterInOuterPot", on) } }
        }
        draft.outerWatering?.let { how ->
            ChipLabel(stringResource(R.string.plant_form_outer_how))
            Chips {
                PickChip(stringResource(R.string.plant_form_outer_stands), how == "Submerged", { ui.update { it.pick("outerPotWatering", "Submerged") } })
                PickChip(stringResource(R.string.plant_form_outer_wick), how == "Wick", { ui.update { it.pick("outerPotWatering", "Wick") } })
            }
            if (how == "Wick") CareGuideLink(CareGuide.Wick, from, draft.medium)
        }
    }
    NumberBox(ui, "count", stringResource(R.string.plant_form_count), example = "1", help = stringResource(R.string.plant_form_count_hint), whole = true)
}

/** The soil mix and the batch of it. */
@Composable
internal fun Mix(ui: FormUi) {
    val draft = ui.draft
    val choices = ui.choices
    val picked = draft.choice("soilMixId")
    val mixes = choices.mixes.filter { !it.retired || it.id == picked }
    if (mixes.isEmpty()) return Hint(stringResource(R.string.act_potup_no_mixes))
    val zone = TimeZone.currentSystemDefault()
    Dropdown(stringResource(R.string.act_potup_mix), picked, listOf(null to stringResource(R.string.act_potup_no_mix)) + mixes.map { it.id to it.name },
        help = mixes.firstOrNull { it.id == picked }?.recipe?.ifBlank { null }) { id ->
        ui.update { it.pick("soilMixId", id).pick("soilBatchId", id?.let { mix -> PotUpSheetRules.newestBatch(mix, choices.soilBatches, choices.mixings, zone) }) }
    }
    if (picked == null) return
    val current = draft.choice("soilBatchId")
    val batches = remember(choices, picked, current) { PotUpSheetRules.soilBatches(picked, current, choices.soilBatches, choices.mixings, zone) }
    if (batches.isEmpty()) return
    Dropdown(stringResource(R.string.act_potup_batch), current, listOf(null to stringResource(R.string.act_potup_no_batch)) + batches.map {
        it.id to stringResource(if (it.usedUp) R.string.act_potup_batch_used else R.string.act_potup_batch_chip, ui.text.batchDay(it.mixedOn), ui.text.litres(it.litres))
    }) { id -> ui.update { it.pick("soilBatchId", id) } }
}

@Composable
private fun PotBox(ui: FormUi, outer: Boolean) {
    val key = if (outer) "outerPotId" else "innerPotId"
    val current = ui.draft.choice(key)
    val pots = ui.choices.potsFor(outer, current)
    var open by rememberSaveable { mutableStateOf(false) }
    val label = stringResource(if (outer) R.string.plant_form_outer else R.string.plant_form_pot)
    val none = stringResource(if (outer) R.string.plant_form_outer_none else R.string.plant_form_pot_none)
    PickField(label, if (current == null) none else ui.potName(current) ?: "", error = ui.error(key),
        help = if (ui.choices.pots.isEmpty()) stringResource(R.string.plant_form_pots_none) else null) { open = true }
    if (open) PickSheet(label, none, ui.text.pots(pots), current, { open = false }) { id ->
        ui.update { if (outer) it.pickOuterPot(id) else it.pickInnerPot(id, id != null && ui.records.selfWatering(id)) }
        open = false
    }
}

/** `PotSizeChange`: how much wider the new pot is than the one it had. */
@Composable
private fun PotSize(ui: FormUi) {
    if (ui.draft.isNew) return
    val was = (ui.draft.opened["innerPotId"] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content
    val now = ui.draft.choice("innerPotId")
    if (was == null || now == null || was == now) return
    fun top(id: String) = ui.choices.potsFor(false, id).firstOrNull { it.id == id }?.topCm
    val from = top(was) ?: return
    val to = top(now) ?: return
    val size = stringResource(R.string.plant_form_pot_size, ui.text.length(from), ui.text.length(to))
    Hint(if (ui.records.muchWider(now, was)) "$size ${stringResource(R.string.plant_form_pot_size_warn)}" else size)
}

@Composable
private fun Watering(ui: FormUi) {
    val draft = ui.draft
    SwitchRow(stringResource(R.string.plant_form_remind), draft.flag("wateringReminder"),
        stringResource(if (ui.choices.settings.wateringReminder) R.string.plant_form_remind_note else R.string.plant_form_remind_note_off)) { on ->
        ui.update { it.set("wateringReminder", on) }
    }
    // A value stays when the plant gets its water another way, so it is back if that changes again
    if (ui.reservoir) NumberBox(ui, "reservoirFillCm", stringResource(R.string.plant_form_fill, ui.text.lengthUnit))
    if (ui.topWatered) {
        WithInfo(R.string.plant_form_water_at_topic, R.string.plant_form_water_at_help, ui.error("waterAt"), onEdge = true) {
            NumberBox(ui, "waterAt", stringResource(R.string.plant_form_water_at), example = "3", whole = true, showsError = false)
        }
        ChipLabel(stringResource(R.string.plant_form_water_by))
        for (method in listOf(null) + PlantFormDraft.waterMethods) RadioRow(
            method?.let { ui.text.choice("waterBy", it) } ?: stringResource(R.string.plant_form_not_said), draft.choice("waterBy") == method,
            stringResource(when (method) {
                "Bottom" -> R.string.plant_form_method_hint_bottom
                "Top" -> R.string.plant_form_method_hint_top
                "Soak" -> R.string.plant_form_method_hint_soak
                else -> R.string.plant_form_method_hint_none
            }),
        ) { ui.update { it.pick("waterBy", method) } }
    }
    WithInfo(R.string.plant_form_water_type_topic, R.string.plant_form_water_type_help) {
        ChoiceBox(ui, "waterType", R.string.plant_form_water_type, PlantFormDraft.waterTypes, R.string.plant_form_not_said)
    }
    NumberBox(ui, "dryWeightGrams", stringResource(R.string.plant_form_weight_dry, ui.text.weightUnit))
    NumberBox(ui, "wateredWeightGrams", stringResource(R.string.plant_form_weight_wet, ui.text.weightUnit), help = stringResource(R.string.plant_form_weight_help))

    val feed = draft.choice("wateringFeedId")
    // A feed that was deleted stays on the plant until another choice is made, and shows as Off like on the web
    val feeds = ui.choices.feeds
    if (feeds.isEmpty()) {
        ChipLabel(stringResource(R.string.plant_form_feed))
        Hint(stringResource(R.string.plant_form_feed_none))
        if (!draft.isNew) ui.openFeeds?.let { LinkButton(stringResource(R.string.feeds_feeds_title), it) }
        return
    }
    val shown = feed.takeIf { feeds.any { it.id == feed } }
    Dropdown(stringResource(R.string.plant_form_feed), shown, listOf(null to stringResource(R.string.plant_form_feed_off)) + feeds.map { it.id to it.name },
        help = stringResource(R.string.plant_form_feed_help)) { id -> ui.update { it.pickFeed(id) } }
    if (shown != null) Dropdown(stringResource(R.string.plant_form_feed_often), (draft.whole("wateringFeedEvery") ?: 1).toString(),
        listOf("1" to R.string.plant_form_feed_every, "2" to R.string.plant_form_feed_second, "3" to R.string.plant_form_feed_third)
            .map { (times, name) -> times to stringResource(name) }) { times -> if (times != null) ui.update { it.feedEvery(times.toInt()) } }
}

@Composable
private fun Quarantine(ui: FormUi) {
    val draft = ui.draft
    val days = ui.choices.settings.quarantineDays
    Tick(stringResource(R.string.plant_form_quarantine_in), draft.inQuarantine) { on -> ui.update { it.quarantine(on, ui.today, days) } }
    if (draft.inQuarantine) {
        val since = draft.day("quarantinedSince") ?: ui.today
        DayField(stringResource(R.string.plant_form_quarantine_since), ui.days.picked(since, ui.today), since, ui.today, ui.today) { day ->
            ui.update { it.date("quarantinedSince", day) }
        }
        NumberBox(ui, "quarantineDays", stringResource(R.string.plant_form_quarantine_length), help = stringResource(R.string.plant_form_quarantine_note), whole = true)
    }
    Hint(stringResource(R.string.plant_form_quarantine_help))
}

/** The box for one of the person's own fields: `OwnFieldInput`. */
@Composable
private fun OwnFieldBox(ui: FormUi, field: FormField) {
    val danish = ui.text.danish
    val value = ui.draft.ownFieldBox(field, danish)
    val error = field.problem(value, danish)?.let { ui.text.problem(it) }
    fun set(text: String) = ui.update { it.typeOwnField(field, text, danish) }
    when {
        field.several && field.kind == FieldKind.Choice -> {
            ChipLabel(field.name)
            // A pick that was removed as a choice stays until it is taken off
            val gone = field.picks(value).filterNot { pick -> field.choices.any { field.isPicked(it, pick, danish) } }
            Chips {
                for (choice in field.choices + gone) PickChip(choice, field.isPicked(value, choice, danish), { set(field.toggle(value, choice, danish)) })
            }
            Below(error, null)
        }
        field.kind == FieldKind.Choice -> {
            val gone = if (value.isEmpty() || value in field.choices) emptyList() else listOf(value to field.picks(value).joinToString(", "))
            Dropdown(field.name, value, listOf("" to stringResource(R.string.plant_form_not_set)) + field.choices.map { it to it } + gone, error = error) {
                set(it.orEmpty())
            }
        }
        field.kind == FieldKind.Date -> {
            val day = try { LocalDate.parse(value) } catch (_: IllegalArgumentException) { null }
            DayField(field.name, day?.let { ui.days.date(it, ui.today) } ?: value.ifEmpty { stringResource(R.string.plant_form_no_day) }, day ?: ui.today,
                ui.today, latest = null) { set(it.toString()) }
            Below(error, null)
            if (value.isNotEmpty()) LinkButton(stringResource(R.string.plant_form_clear), { set("") })
        }
        else -> TextBox(value, ::set, field.name, error = error, correct = field.kind == FieldKind.Text && !field.isLink, keyboard = when {
            field.kind == FieldKind.Number -> KeyboardType.Decimal
            field.isLink -> KeyboardType.Uri
            else -> KeyboardType.Text
        })
    }
}

package app.stikling.plants

import app.stikling.displayFormats
import app.stikling.core.model.displayNameOrder
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.stikling.OutlineButton
import app.stikling.R
import app.stikling.core.guides.CareGuide
import app.stikling.guides.CareGuideLink
import app.stikling.guides.TrackedPlant
import app.stikling.core.model.GrowingMedium
import app.stikling.core.plantform.*
import app.stikling.plantform.*
import app.stikling.rooms.Hint
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import kotlinx.datetime.toJavaLocalDate

/** What a plant can be moved to and be followed: LECA first, as on the web. */
internal val semiHydro = listOf(GrowingMedium.Leca.name, GrowingMedium.Pon.name)

private const val MOST_DAYS = 365
private const val USUAL_DAYS = 14
private const val MOST_WEEKS = 52
private const val MOST_LETTERS = 200
private const val MONTHS_OFFERED = 11

/** The sheet of one action, by the name it was opened with. */
@Composable
internal fun PlantActionSheet(which: String, doing: PlantDoing) {
    val standing = doing.standing
    // The plant left or changed so that the sheet has nothing to do any more
    val fits = standing != null && when (which) {
        "act:delete" -> true
        "act:takeout" -> standing.pottedWith != null && !standing.isGone
        "act:died", "act:gave", "act:split" -> standing.inCollection && standing.count > 1
        "act:step" -> standing.inCollection && standing.move != null && doing.draft.step != null
        else -> standing.inCollection
    }
    if (standing == null || !fits) {
        LaunchedEffect(which) { doing.leave() }
        return
    }
    doing.CatchUp()
    when (which) {
        "act:move" -> MoveSheet(doing)
        "act:tags" -> WordsSheet(doing, R.string.plant_form_tags, "tags", { it.choices.tags + listOf("Variegated", "Rare") }, null)
        "act:hands" -> WordsSheet(doing, R.string.plant_form_hand, "needsAHand", { it.choices.hands + listOf(R.string.plant_form_hand_high,
            R.string.plant_form_hand_hanging, R.string.plant_form_hand_heavy).map { word -> stringResource(word) } }, R.string.plant_form_hand_hint)
        "act:quarantine" -> QuarantineSheet(doing, standing)
        "act:semihydro" -> SemiHydroSheet(doing, standing)
        "act:step" -> StepSheet(doing, standing)
        "act:dormant" -> RestSheet(doing, R.string.plant_actions_dormant_note) { since, was -> PlantAction.Rest(since, was) }
        "act:verdict" -> VerdictSheet(doing, R.string.plant_actions_verdict_leads) { was, now -> PlantAction.Verdict(was, now) }
        "act:flag" -> FlagSheet(doing, listOf(R.string.plant_actions_flag_repot, R.string.plant_actions_flag_look, R.string.plant_actions_flag_divide),
            stringResource(R.string.plant_actions_flag_example), doing.offers?.nextRoundDay, doing.offers != null,
            { was, now, since -> PlantAction.Flag(was, now, since) }) { choose -> WithOffers(doing) { choose() } }
        "act:together" -> TogetherSheet(doing, standing)
        "act:takeout" -> TakeOutSheet(doing, standing)
        "act:died", "act:gave", "act:split" -> SomeSheet(doing, standing, which)
        "act:delete" -> DeleteQuestion(doing, PlantAction.Delete, R.string.plant_actions_delete_title, stringResource(R.string.plant_actions_delete_ask, doing.name),
            if (standing.pottedHere.isEmpty()) null else stringResource(R.string.plant_actions_delete_potted, standing.pottedHere.joinToString(", ") { doing.names.plant(it).text }))
        else -> LaunchedEffect(which) { doing.leave() }
    }
}

@Composable
internal fun <A> ActionSheet(doing: PageDoing<A>, title: Int, save: Int, ready: Boolean, action: () -> A, fields: @Composable ColumnScope.() -> Unit) =
    Sheet(stringResource(title), stringResource(save), ready, doing.busy, doing.problem, doing.close, { doing.send(action()) }, doing.draft.isChanged, fields = fields)

/** Reads what there is to pick from, once for the sheet that needs it. */
@Composable
internal fun LoadOffers(doing: PlantDoing) = LaunchedEffect(Unit) { if (doing.offers == null) doing.actions.offers() }

/** The fields that need what there is to pick from, or how that goes. */
@Composable
private fun ColumnScope.WithOffers(doing: PlantDoing, fields: @Composable ColumnScope.(PlantOffers) -> Unit) {
    LoadOffers(doing)
    val offers = doing.offers
    when {
        offers != null -> fields(offers)
        doing.state.offers == OffersState.Failed -> {
            ProblemLine(stringResource(R.string.plant_actions_not_read))
            OutlineButton(stringResource(R.string.plants_retry), doing.actions::offers)
        }
        else -> CircularProgressIndicator()
    }
}

/** What another device wrote while the sheet was open, so it isn't replaced unseen. [differs] is whether the sheet has something else to save. */
@Composable
internal fun Replaces(draft: ActionDraft, stored: String?, differs: Boolean = true) {
    if (!draft.replaces || stored == null && !draft.removed) return
    FromElsewhere(stored, when {
        stored == null -> stringResource(R.string.plant_actions_removed_elsewhere)
        differs -> stringResource(R.string.plant_actions_replaces, stored)
        else -> stringResource(R.string.plant_actions_now_says, stored)
    })
}

/** Something to know after a refused save. It is scrolled to when it is new, which [stored] tells. */
@Composable
internal fun FromElsewhere(stored: Any?, said: String) {
    val requester = remember { BringIntoViewRequester() }
    LaunchedEffect(stored) { requester.bringIntoView() }
    Text(said, Modifier.bringIntoViewRequester(requester).semantics { liveRegion = LiveRegionMode.Polite })
}

/** A day that has been, today to begin with. */
@Composable
private fun PastDay(doing: PageDoing<*>, label: Int, earliest: LocalDate? = null) = DayField(stringResource(label), doing.text.picked(doing.day, doing.today),
    doing.day, doing.today, doing.today, earliest) { day -> doing.change { it.copy(day = day.takeIf { day != doing.today }) } }

@Composable
internal fun NumberBox(doing: PageDoing<*>, label: String, shown: String, most: Int, help: String? = null, least: Int = 1) {
    val wrong = shown.isNotEmpty() && number(shown, most, least) == null
    TextBox(shown, { typed -> doing.change { it.copy(number = typed) } }, label, help = help.takeUnless { wrong }, keyboard = KeyboardType.Number,
        error = if (wrong) stringResource(if (least == 0) R.string.batch_end_number_from_zero else R.string.plant_actions_number_between, most.toString()) else null)
}

/** A whole number from [least] to [most], or null. */
internal fun number(typed: String, most: Int, least: Int = 1) = typed.trim().toIntOrNull()?.takeIf { it in least..most }

@Composable
internal fun <A> RestSheet(doing: PageDoing<A>, note: Int, action: (LocalDate, LocalDate?) -> A) =
    ActionSheet(doing, R.string.plants_dormant, R.string.plant_actions_dormant_mark, doing.day != doing.draft.wasResting, { action(doing.day, doing.draft.wasResting) }) {
        Replaces(doing.draft, doing.restingSince?.let { stringResource(R.string.plants_dormant) + " · " + dormantLine(it, doing.today, doing.text) }, doing.day != doing.draft.wasResting)
        PastDay(doing, R.string.plant_actions_dormant_since)
        Hint(stringResource(note))
    }

@Composable
private fun MoveSheet(doing: PlantDoing) {
    val form = doing.form()
    // A room or a spot that is being made needs its name first
    val named = form != null && form.newRoom?.isBlank() != true && form.newSpot?.isBlank() != true
    ActionSheet(doing, R.string.plant_actions_move_to, R.string.plant_actions_move, named && form.changed, { PlantAction.Form(checkNotNull(form)) }) {
        WithOffers(doing) { offers -> if (form != null) PlaceGroup(doing.formUi(form, offers)) }
    }
}

@Composable
private fun WordsSheet(doing: PlantDoing, title: Int, key: String, suggestions: @Composable (PlantOffers) -> List<String>, hint: Int?) {
    val form = doing.form()
    ActionSheet(doing, title, R.string.plant_form_save, form?.changed == true, { PlantAction.Form(checkNotNull(form)) }) {
        WithOffers(doing) { offers ->
            if (form != null) WordPicker(form.names(key), suggestions(offers), { a, b -> a.trim().equals(b.trim(), ignoreCase = true) }) { words ->
                doing.change { it.copy(form = it.form?.list(key, words)) }
            }
            if (hint != null) Hint(stringResource(hint))
        }
    }
}

/** The plant's form, from the moment it is read. It isn't read over again, so what a sync brings later isn't taken for the person's. */
@Composable
private fun PlantDoing.form(): PlantFormDraft? {
    val offers = offers
    LaunchedEffect(offers != null) { if (offers != null) change { if (it.form == null) it.copy(form = offers.draft) else it } }
    return draft.form
}

@Composable
private fun PlantDoing.formUi(form: PlantFormDraft, offers: PlantOffers): FormUi {
    val resources = LocalResources.current
    val units = offers.choices.settings.units
    val words = remember(resources, danish, units) { PlantFormText(resources, danish, units) }
    return FormUi(form, PlantFormState(today), offers.records, offers.choices, words, names, text) { update ->
        change { it.copy(form = it.form?.let(update)) }
    }
}

@Composable
private fun QuarantineSheet(doing: PlantDoing, standing: PlantStanding) {
    // Another device put it in quarantine. A new day keeps the length it chose, and with the same day the length can be changed.
    val was = doing.draft.wasQuarantined
    val chosen = standing.quarantineDays ?: USUAL_DAYS
    val keeps = was != null && doing.day != was
    val typed = doing.draft.number ?: (if (was != null) chosen else standing.quarantineDays ?: doing.offers?.choices?.settings?.quarantineDays)?.toString()
    val days = if (keeps) chosen else typed?.let { number(it, MOST_DAYS) }
    val differs = days != null && (was == null || keeps || days != chosen)
    ActionSheet(doing, R.string.plants_quarantine, R.string.plant_actions_quarantine_put, differs, { PlantAction.Quarantine(doing.day, checkNotNull(days), was, doing.draft.wasDays) }) {
        Replaces(doing.draft, quarantineLine(standing, doing.today, doing.text)?.let { stringResource(R.string.plants_quarantine) + " · " + it }, differs)
        CareGuideLink(CareGuide.CheckingForPests, doing.name)
        WithOffers(doing) {
            PastDay(doing, R.string.plant_actions_quarantine_since_label)
            if (!keeps) NumberBox(doing, stringResource(R.string.plant_actions_quarantine_days), typed.orEmpty(), MOST_DAYS, stringResource(R.string.plant_actions_quarantine_note))
        }
    }
}

@Composable
private fun SemiHydroSheet(doing: PlantDoing, standing: PlantStanding) {
    val move = standing.move
    // Its own save shows the move too, just before the sheet closes
    val isOwn = doing.busy || (doing.state.saved as? JustSaved.Action)?.action is PlantAction.StartMove
    if (move != null && standing.isMoving && !isOwn) {
        // Starting over would clear the steps that were ticked, so there is only the way to the page that shows them
        Sheet(stringResource(R.string.plant_actions_start_move), stringResource(R.string.act_close), true, false, null, doing.close, doing.close) {
            Text(stringResource(R.string.plant_actions_move_elsewhere, move.to?.let(doing.text::medium) ?: stringResource(R.string.plant_actions_semihydro),
                doing.text.date(move.since, doing.today)), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
        return
    }
    val typed = doing.draft.number ?: "6"
    val weeks = number(typed, MOST_WEEKS)
    val to = doing.draft.pick ?: semiHydro.first()
    ActionSheet(doing, R.string.plant_actions_start_move, R.string.plant_actions_start, weeks != null, { PlantAction.StartMove(doing.day, to, checkNotNull(weeks)) }) {
        PastDay(doing, R.string.plant_actions_quarantine_since_label)
        Choices(R.string.plant_actions_into) {
            for (medium in semiHydro) Choice(to == medium, doing.text.medium(GrowingMedium.valueOf(medium))) { doing.change { it.copy(pick = medium) } }
        }
        NumberBox(doing, stringResource(R.string.plant_actions_weeks), typed, MOST_WEEKS, stringResource(R.string.plant_actions_weeks_note))
        // The sheet under the guide is where the move is started
        CareGuideLink(CareGuide.SemiHydro, doing.name, doing.page.row.medium, TrackedPlant(doing.name, start = {}))
    }
}

@Composable
private fun StepSheet(doing: PlantDoing, standing: PlantStanding) {
    val draft = doing.draft
    val step = draft.step ?: return
    val move = draft.move ?: return
    ActionSheet(doing, step.label, R.string.plant_form_save, doing.day != draft.was, { PlantAction.SetStep(move, step, draft.was, doing.day) }) {
        Replaces(draft, standing.move?.steps?.get(step)?.let { doing.text.date(it, doing.today) }, doing.day != draft.was)
        // It can't have happened before the move began
        PastDay(doing, R.string.plant_actions_flag_day_label, standing.move?.since)
        OutlineButton(stringResource(R.string.plant_actions_untick), { doing.send(PlantAction.SetStep(move, step, draft.was, null)) }, enabled = !doing.busy)
    }
}

/** Whether to keep it. [leads] says where passing on it leads. */
@Composable
internal fun <A> VerdictSheet(doing: PageDoing<A>, leads: Int?, action: (PlantVerdict, PlantVerdict) -> A) {
    val draft = doing.draft
    val now = draft.verdict
    fun change(change: (PlantVerdict) -> PlantVerdict) = doing.change { it.copy(verdict = change(it.verdict)) }
    ActionSheet(doing, R.string.plant_actions_verdict, R.string.plant_form_save, now.verdict != null, { action(draft.wasVerdict, now) }) {
        Replaces(draft, verdictLine(doing.verdict))
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            // The sheet's own heading says what these are
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((value, label) in listOf("Keep" to R.string.plant_actions_verdict_keep, "Pass" to R.string.plant_actions_verdict_pass,
                    "Undecided" to R.string.plant_actions_undecided)) Choice(now.verdict == value, stringResource(label)) { change { it.copy(verdict = value) } }
            }
            Hint(stringResource(R.string.plant_actions_verdict_note))
            if (leads != null && now.verdict == "Pass" && draft.wasVerdict.verdict != "Pass") Hint(stringResource(leads))
        }
        // A reason and a rating belong to an answer
        if (now.verdict != null) {
            TextBox(now.reason.orEmpty(), { typed -> change { it.copy(reason = typed.take(MOST_LETTERS).ifEmpty { null }) } },
                stringResource(R.string.plant_form_optional, stringResource(R.string.plant_actions_verdict_reason)),
                example = stringResource(R.string.plant_actions_verdict_example), lines = 2)
            Choices(R.string.plant_actions_verdict_rating) {
                for (star in 1..5) Choice(now.rating == star, star.toString()) { change { it.copy(rating = star.takeIf { star != now.rating }) } }
            }
        }
        if (draft.wasVerdict.verdict != null) OutlineButton(stringResource(R.string.plant_actions_verdict_clear),
            { doing.send(action(draft.wasVerdict, PlantVerdict())) }, enabled = !doing.busy)
    }
}

/** What it needs, and when that starts to show on Today. */
@Composable
internal fun <A> FlagSheet(
    doing: PageDoing<A>, suggestions: List<Int>, example: String, round: LocalDate?,
    /** Whether [round] is read. Until it is, there is nothing to pick from. */
    roundRead: Boolean, action: (PlantFlag?, PlantFlag, LocalDate?) -> A,
    /** Shows what there is to pick from once it is read. */
    whenRead: @Composable ColumnScope.(@Composable ColumnScope.() -> Unit) -> Unit = { it() },
) {
    val draft = doing.draft
    val today = doing.today
    val firstMonth = LocalDate(today.year, today.month, 1).plus(1, DateTimeUnit.MONTH)
    val months = (0 until MONTHS_OFFERED).map { firstMonth.plus(it, DateTimeUnit.MONTH).toString().take(7) }
    val from = draft.from ?: round?.toString() ?: months.first()
    val isDay = draft.pickDay || from.length == 10 && from != round?.toString()
    val tomorrow = today.plus(1, DateTimeUnit.DAY)
    val day = if (from.length == 10) LocalDate.parse(from) else tomorrow
    // A day that has come while the sheet was open can't be waited for
    val fits = !draft.later || roundRead && (from.length != 10 || day > today)
    ActionSheet(doing, if (doing.flag == null) R.string.plant_actions_flag else R.string.plant_actions_flag_change,
        if (draft.wasFlag == null) R.string.plant_actions_flag else R.string.plant_form_save, draft.text.isNotBlank() && fits,
        { action(draft.wasFlag, PlantFlag(draft.text, from.takeIf { draft.later }), draft.flagSince) }) {
        Replaces(draft, doing.flag?.let { flag ->
            val waits = doing.flagWaits?.let { stringResource(R.string.plant_actions_flag_from, flagStart(it, today, doing.text)) }
            listOfNotNull(flag.reason, waits).joinToString(", ")
        })
        TextBox(draft.text, { typed -> doing.change { it.copy(text = typed) } }, stringResource(R.string.plant_actions_flag_what),
            example = example, done = {})
        Choices(R.string.plant_actions_flag_suggestions) {
            for (word in suggestions.map { stringResource(it) })
                Choice(draft.text.trim() == word, word) { doing.change { it.copy(text = word) } }
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Choices(R.string.plant_actions_flag_when) {
                Choice(!draft.later, stringResource(R.string.plant_actions_flag_now)) { doing.change { it.copy(later = false) } }
                Choice(draft.later, stringResource(R.string.plant_actions_flag_later)) { doing.change { it.copy(later = true) } }
            }
            Hint(stringResource(if (draft.later) R.string.plant_actions_flag_waits else R.string.plant_actions_flag_stays))
        }
        if (draft.later) whenRead {
            val locale = LocalResources.current.configuration.locales[0]
            val offered = buildList<Pair<String?, String>> {
                round?.let { add(it.toString() to stringResource(R.string.plant_actions_flag_round,
                    displayFormats.date(stringResource(R.string.plant_actions_format_round), locale).format(it.toJavaLocalDate()))) }
                // A month that was picked earlier stays when the list no longer reaches it
                for (month in months + listOf(from).filter { it.length == 7 && it !in months }) add(month to flagStart(month, today, doing.text))
                add(DAY to stringResource(R.string.plant_actions_flag_day))
            }
            Dropdown(stringResource(R.string.plant_actions_flag_from_label), if (isDay) DAY else from, offered) { picked ->
                doing.change { if (picked == DAY) it.copy(from = (day.takeIf { day > today } ?: tomorrow).toString(), pickDay = true) else it.copy(from = picked, pickDay = false) }
            }
            if (isDay) DayField(stringResource(R.string.plant_actions_flag_day_label), doing.text.date(day, today), day, today, null, tomorrow) { picked ->
                doing.change { it.copy(from = picked.toString(), pickDay = true) }
            }
        }
    }
}

private const val DAY = "day"

@Composable
private fun TogetherSheet(doing: PlantDoing, standing: PlantStanding) {
    val row = doing.page.row
    val offers = doing.offers
    val language = if (doing.danish) "da" else "en"
    // The ones of the same kind come first, as on the web
    val plants = remember(offers, language) {
        offers?.choices?.plants.orEmpty().map { it.plant }.filter { it.inCollection && it.id != row.plant.id }
            .map { Triple(it.genus.equals(row.plant.genus, ignoreCase = true) && !it.genus.isNullOrBlank(), it.id, doing.names.plant(it).text) }
            .sortedWith(compareByDescending<Triple<Boolean, String, String>> { it.first }.thenBy(displayNameOrder(language)) { it.third })
            .map { it.second to it.third }
    }
    val into = plants.firstOrNull { it.first == doing.draft.pick }
    var picking by rememberSaveable { mutableStateOf(false) }
    ActionSheet(doing, R.string.plant_actions_together, R.string.plant_actions_together, into != null, { PlantAction.PotTogether(checkNotNull(into).first, doing.day) }) {
        WithOffers(doing) {
            if (plants.isEmpty()) Text(stringResource(R.string.plant_actions_together_nobody))
            else {
                PickField(stringResource(R.string.plant_actions_together_into), into?.second ?: stringResource(R.string.plant_actions_together_pick),
                    help = stringResource(R.string.plant_actions_together_note)) { picking = true }
                PastDay(doing, R.string.plant_actions_date)
            }
        }
    }
    if (picking) PickSheet(stringResource(R.string.plant_actions_together_into), null, plants, into?.first, { picking = false }) { picked ->
        doing.change { it.copy(pick = picked) }
        picking = false
    }
}

@Composable
private fun TakeOutSheet(doing: PlantDoing, standing: PlantStanding) {
    val resources = LocalResources.current
    val offers = doing.offers
    val pots = remember(offers, resources) {
        offers?.let {
            PlantFormText(resources, doing.danish, it.choices.settings.units).pots(it.choices.potsFor(false, null))
        }.orEmpty()
    }
    val pot = pots.firstOrNull { it.first == doing.draft.pick }
    val none = stringResource(R.string.act_potup_no_pot)
    var picking by rememberSaveable { mutableStateOf(false) }
    ActionSheet(doing, R.string.plant_actions_take_out, R.string.plant_actions_take_out_do, offers != null, { PlantAction.TakeOut(standing.pottedWith, doing.day, pot?.first) }) {
        WithOffers(doing) {
            PickField(stringResource(R.string.act_potup_pot), pot?.second ?: none) { picking = true }
            PastDay(doing, R.string.plant_actions_date, standing.pottedSince)
        }
    }
    if (picking) PickSheet(stringResource(R.string.act_potup_pot), none, pots, pot?.first, { picking = false }) { picked ->
        doing.change { it.copy(pick = picked) }
        picking = false
    }
}

@Composable
private fun SomeSheet(doing: PlantDoing, standing: PlantStanding, which: String) {
    val typed = doing.draft.number ?: "1"
    // At least one is left. Otherwise the plant itself is gone, and that is said somewhere else.
    val most = standing.count - 1
    val count = number(typed, most)
    val of = doing.draft.wasCount ?: standing.count
    val given = which == "act:gave"
    val split = which == "act:split"
    val needsName = split && standing.splitNeedsNickname
    val ready = count != null && (!needsName || doing.draft.text.isNotBlank())
    ActionSheet(doing, when {
        given -> R.string.plant_actions_some_given
        split -> R.string.plant_actions_some_split
        else -> R.string.plant_actions_some_died
    }, R.string.plant_form_save, ready, {
        when {
            given -> PlantAction.GaveSome(checkNotNull(count), of, doing.draft.text, doing.day)
            split -> PlantAction.SplitOff(checkNotNull(count), of, doing.draft.text, doing.day)
            else -> PlantAction.SomeDied(checkNotNull(count), of, doing.day)
        }
    }) {
        if (split) Hint(stringResource(R.string.plant_actions_split_note))
        NumberBox(doing, stringResource(R.string.plant_actions_how_many, standing.count.toString()), typed, most)
        PastDay(doing, R.string.plant_actions_date)
        if (given) TextBox(doing.draft.text, { typedName -> doing.change { it.copy(text = typedName) } },
            stringResource(R.string.plant_form_optional, stringResource(R.string.plant_actions_who)), done = {})
        if (split) {
            TextBox(doing.draft.text, { typedName -> doing.change { it.copy(text = typedName) } },
                if (needsName) stringResource(R.string.plant_form_nickname)
                else stringResource(R.string.plant_form_optional, stringResource(R.string.plant_form_nickname)), done = {})
            // Several are numbered so they can be told apart, as on the web
            if (count != null && count > 1) Hint(stringResource(R.string.plant_actions_split_numbered,
                doing.draft.text.trim().ifEmpty { stringResource(R.string.plant_actions_example_name) }))
        }
    }
}

@Composable
internal fun <A> DeleteQuestion(doing: PageDoing<A>, action: A, title: Int, ask: String, more: String? = null) {
    AlertDialog(doing.close, confirmButton = {
        TextButton({ doing.send(action) }, enabled = !doing.busy, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
            Text(stringResource(R.string.plant_actions_delete_yes))
        }
    }, dismissButton = { TextButton(doing.close, enabled = !doing.busy) { Text(stringResource(R.string.plant_actions_cancel)) } },
        title = { Text(stringResource(title), style = MaterialTheme.typography.titleLarge) },
        text = {
            // With large text on a low screen there is only room for some of it
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(ask)
                if (more != null) Text(more)
                doing.problem?.let { ProblemLine(stringResource(it.inMenu)) }
            }
        }, containerColor = MaterialTheme.colorScheme.surface)
}

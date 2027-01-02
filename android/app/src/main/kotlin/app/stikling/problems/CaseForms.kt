package app.stikling.problems

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.edits.EditUnit
import app.stikling.core.model.Pest
import app.stikling.core.model.Place
import app.stikling.core.model.displayNameOrder
import app.stikling.core.model.PestCaseStatus
import app.stikling.core.model.PestScope
import app.stikling.core.model.PestTreatmentKind
import app.stikling.core.model.Plant
import app.stikling.core.problems.CaseRead
import app.stikling.core.problems.ProblemBook
import app.stikling.core.today.CaseForm
import app.stikling.core.today.CaseFormError
import app.stikling.core.today.CaseWrites
import app.stikling.core.today.usualIntervalDays
import app.stikling.edits.EditWords
import app.stikling.edits.NewerVersion
import app.stikling.mentions.MentionField
import app.stikling.plantform.SwitchRow
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.daysUntil
import kotlinx.datetime.plus
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.uuid.Uuid

private const val MAX_DAYS_BEFORE_EATING = 365

/** The pest and plant a form is about, under its heading. */
@Composable
private fun FormTitle(title: String, nav: ProblemNav, case: CaseRead) {
    Title(title)
    Muted(nav.words.joined(nav.words.pest(case.view.case.pest), nav.words.scope(case.view)))
}

/** The button that saves a form, and the one that leaves it. */
@Composable
private fun FormButtons(nav: ProblemNav, label: String, enabled: Boolean = true, onSave: () -> Unit) {
    PrimaryButton(label, nav.enabled && enabled, onSave, Modifier.fillMaxWidth())
    QuietButton(nav.words.text(R.string.cancel), nav.enabled, nav.back)
}

/** TreatmentSheet.razor: a treatment or a check, started from the case's plan step or from the last time. */
@Composable
internal fun TreatPage(nav: ProblemNav, book: ProblemBook, case: CaseRead, onStep: Boolean) {
    val words = nav.words
    val view = case.view
    val check = view.isCheck && !onStep
    // Keep both the form/photo id and the particular step that was tapped through a recreation.
    val openedId = if (onStep) Pages.stepId(nav.page) else null
    val openedRound = if (onStep) Pages.stepRound(nav.page) else null
    val step = case.steps.firstOrNull { it.id == openedId }
    val sameStep = step != null && view.case.planRunning && view.step?.id.equals(step.id, ignoreCase = true) &&
        view.round == openedRound
    // What the form starts with: the step's recipe or words, else the last treatment carried forward
    val last = case.treatments.firstOrNull {
        it.treatment.kind == PestTreatmentKind.Treated && !it.treatment.skipped && !it.isRelease
    }
    val startRecipe = if (check) null else book.recipes.firstOrNull { it.id == (step?.recipeId ?: last?.recipeId?.lowercase().takeIf { step == null }) }
    val startWhat = when {
        check || startRecipe != null -> ""
        step != null -> step.what?.trim().orEmpty()
        last?.recipeId != null -> ""
        else -> last?.what.orEmpty()
    }
    val startDays = startRecipe?.daysBeforeEating
        ?: last?.treatment?.daysBeforeEating.takeIf { !check && step == null && last?.recipeId == null }

    var offPlan by rememberSaveable { mutableStateOf(false) }
    // A deliberate extra treatment is independent of the progress on the plan.
    val maySave = !onStep || sameStep || (offPlan && view.case.isOpen)
    var release by rememberSaveable { mutableStateOf(false) }
    var recipeId by rememberSaveable { mutableStateOf(startRecipe?.id) }
    var what by rememberSaveable { mutableStateOf(startWhat) }
    var day by rememberSaveable { mutableStateOf(book.today.toString()) }
    // Empty follows the date and the case's interval, until a date is picked by hand
    var next by rememberSaveable { mutableStateOf("") }
    var eating by rememberSaveable { mutableStateOf(startDays?.toString().orEmpty()) }
    var note by rememberSaveable { mutableStateOf("") }
    // The mentions the picker kept, as JSON so they survive a recreation
    var pickedNotesJson by rememberSaveable { mutableStateOf("[]") }
    var error by rememberSaveable { mutableStateOf<Int?>(null) }
    // Ticking off the plants one by one only makes sense for a treatment on more than one plant, where the checklist
    // of its plants can be opened
    val canTick = !check && nav.hasTreatmentPages && view.plants.size > 1
    var tickOff by rememberSaveable { mutableStateOf(false) }

    val target = nav.photos?.target(nav.page)
    val hasPhotos = target != null && nav.photos.waitFor(target)
    WatchForm(nav, offPlan, release, recipeId, what, day, next, eating, note, pickedNotesJson, tickOff, photos = hasPhotos)

    val occurred = LocalDate.parse(day)
    val onPlan = step != null && !offPlan
    val recipe = book.recipes.firstOrNull { it.id == recipeId }.takeUnless { check || release }
    val nextDue = next.ifEmpty { null }?.let(LocalDate::parse)
        ?: occurred.plus(DatePeriod(days = view.case.intervalDays))

    FormTitle(words.text(if (check) R.string.problems_case_log_check else R.string.problems_case_log_treatment), nav, case)
    if (step != null) {
        Muted(
            words.text(
                R.string.problems_treat_step, (case.steps.indexOf(step) + 1).toString(), case.steps.size.toString(),
                view.case.planName.orEmpty(),
            ),
        )
        step.notes?.takeIf { it.isNotBlank() }?.let { Muted(it) }
    }
    // Keep an explicit choice visible, even if the original plan no longer contains this step.
    if (step != null || (onStep && offPlan)) {
        CheckRow(words.text(R.string.problems_treat_off_plan), offPlan, { offPlan = it })
    }
    if (!check) {
        Chips(
            listOf(
                false to words.text(R.string.problems_treat_kind_treated),
                true to words.text(R.string.problems_treat_kind_released),
            ),
            { release == it }, { release = it },
        )
    }
    if (!check && !release && book.recipes.isNotEmpty()) {
        Label(words.text(R.string.problems_treat_recipe))
        Chips(
            book.recipes.map { it.id as String? to it.name } + (null to words.text(R.string.problems_treat_something_else)),
            { recipeId == it },
            { picked ->
                recipeId = picked
                book.recipes.firstOrNull { it.id == picked }?.let { eating = it.daysBeforeEating?.toString().orEmpty() }
            },
        )
        if (recipe != null) {
            if (recipe.ingredients.isNotEmpty()) Muted(recipe.ingredients.joinToString(" · ") { words.ingredient(it) })
            recipe.method?.takeIf { it.isNotBlank() }?.let { Muted(it) }
        }
    }
    if (!check && recipe == null) {
        Field(
            words.text(if (release) R.string.problems_treat_what_released else R.string.problems_treat_what_used),
            what, { what = it },
            placeholder = words.text(
                if (release) R.string.problems_treat_release_placeholder else R.string.problems_treat_what_placeholder,
            ),
        )
    }
    DateButton(
        words.text(R.string.problems_trap_count_when), occurred, words.date(occurred),
        { picked ->
            day = picked.toString()
            // A hand picked next date that is now before this one is given up
            if (next.isNotEmpty() && LocalDate.parse(next) < picked) next = ""
        },
        max = book.today,
    )
    if (!check && !onPlan) {
        DateButton(
            words.text(R.string.problems_treat_next_due), nextDue, words.date(nextDue), { next = it.toString() },
            min = occurred,
        )
        Muted(words.plural(R.plurals.problems_treat_next_hint, view.case.intervalDays))
    }
    if (!check && !release) {
        Field(
            words.text(R.string.problems_treat_days_before_eating), eating, { eating = it }, number = true,
            hint = words.text(R.string.problems_treat_days_before_eating_hint),
        )
    }
    if (!check && !release && book.recipes.isEmpty() && nav.hasRecipePage) {
        SecondaryButton(words.text(R.string.feeds_treat_recipes_link), nav.enabled, { nav.open("treatment-recipes") })
    }
    val pickedNotes = remember(pickedNotesJson) {
        runCatching { Json.parseToJsonElement(pickedNotesJson).jsonArray.filterIsInstance<JsonObject>() }.getOrDefault(emptyList())
    }
    MentionField(
        note, pickedNotes, R.string.problems_case_edit_notes,
        hint = if (check) R.string.problems_treat_check_notes_placeholder else R.string.problems_treat_notes_placeholder,
        enabled = nav.enabled,
    ) { typedWords, list ->
        note = typedWords
        pickedNotesJson = JsonArray(list).toString()
    }
    if (canTick) SwitchRow(words.text(R.string.problems_treat_tick_switch), tickOff) { tickOff = it }
    // Photos that wait keep the choice, also when the plants were moved out of the case meanwhile
    val photoPlants = view.plants.ifEmpty { if (hasPhotos) book.plants.filter { it.inCollection } else emptyList() }
    val photoPlant = if (target == null) null else {
        nav.photos.onCaseForm(nav, target, hasPhotos, photoPlants, view.case.foundOnPlantIds, marksSeen = false)
    }
    error?.let { ErrorLine(words.text(it)) }
    if (!maySave) Muted(words.text(R.string.garden_changed))
    val photosReady = target == null || photoPlant != null || (!hasPhotos && nav.photos.inboxLoaded())
    FormButtons(nav, words.text(if (check) R.string.problems_case_log_check else R.string.problems_case_log_treatment), maySave && photosReady) {
        val days = eating.trim().ifEmpty { null }
        val number = days?.toIntOrNull()
        error = when {
            !check && release && what.isBlank() -> R.string.problems_release_needs_what
            !check && !release && days != null && (number == null || number !in 0..MAX_DAYS_BEFORE_EATING) ->
                R.string.problems_days_before_eating_range
            else -> null
        }
        if (error == null) {
            val ticking = canTick && tickOff
            val input = TreatInput(
                kind = if (check) PestTreatmentKind.Checked else PestTreatmentKind.Treated,
                day = occurred,
                what = what,
                note = note,
                nextDue = nextDue.takeUnless { onPlan },
                daysBeforeEating = number,
                recipeId = recipe?.id,
                release = release,
                stepId = step?.id.takeIf { onPlan },
                round = if (onPlan) openedRound ?: return@FormButtons else 0,
                picked = pickedNotes,
                ticking = ticking,
            )
            // The checklist for ticking off the plants as they are treated follows the treatment
            val after = if (ticking) After.Open("ticks:${case.id}:") else After.Back
            nav.save(after) { treat(case.id, input, target.takeIf { photoPlant != null || hasPhotos }, photoPlant) }
        }
    }
}

/** TrapCountSheet.razor: everything on the trap, a new trap, or both. */
@Composable
internal fun TrapPage(nav: ProblemNav, book: ProblemBook, case: CaseRead) {
    val words = nav.words
    var count by rememberSaveable { mutableStateOf("") }
    var fresh by rememberSaveable { mutableStateOf(false) }
    var day by rememberSaveable { mutableStateOf(book.today.toString()) }
    var note by rememberSaveable { mutableStateOf("") }
    var error by rememberSaveable { mutableStateOf<Int?>(null) }
    WatchForm(nav, count, fresh, day, note)
    val on = LocalDate.parse(day)
    val typed = count.trim().ifEmpty { null }

    FormTitle(words.text(R.string.problems_case_count_trap), nav, case)
    Field(
        words.text(R.string.problems_trap_count_on_trap), count, { count = it }, number = true,
        hint = words.text(R.string.problems_trap_count_hint),
        placeholder = words.text(R.string.problems_trap_count_placeholder),
    )
    DateButton(words.text(R.string.problems_trap_count_when), on, words.date(on), { day = it.toString() }, max = book.today)
    CheckRow(
        words.text(if (typed == null) R.string.problems_trap_count_new_trap else R.string.problems_trap_count_new_trap_after),
        fresh, { fresh = it },
    )
    Field(
        words.text(R.string.problems_trap_count_notes), note, { note = it },
        placeholder = words.text(R.string.problems_trap_count_notes_placeholder),
    )
    error?.let { ErrorLine(words.text(it)) }
    FormButtons(
        nav,
        words.text(
            if (typed == null && fresh) R.string.problems_trap_count_log_new else R.string.problems_trap_count_log_count,
        ),
    ) {
        val number = typed?.toIntOrNull()
        error = when {
            typed != null && number == null -> R.string.problems_trap_count_below_zero
            number != null && number < 0 -> R.string.problems_trap_count_below_zero
            number == null && !fresh -> R.string.problems_trap_count_fill_in
            else -> null
        }
        if (error == null) nav.save { trapCount(case.id, on, number, fresh, note) }
    }
}

@Composable
internal fun FollowPage(nav: ProblemNav, book: ProblemBook, case: CaseRead) {
    val words = nav.words
    var planId by rememberSaveable { mutableStateOf(book.plans.singleOrNull()?.id) }
    var day by rememberSaveable { mutableStateOf(book.today.toString()) }
    WatchForm(nav, planId, day)
    val on = LocalDate.parse(day)
    val plan = book.plans.firstOrNull { it.id == planId }

    FormTitle(words.text(R.string.problems_case_follow_plan), nav, case)
    Chips(book.plans.map { it.id to it.name }, { planId == it }, { planId = it })
    plan?.let { Muted(words.summary(it)) }
    DateButton(
        words.text(R.string.problems_case_start_on), on, words.date(on), { day = it.toString() },
        min = case.view.case.startedOn, max = book.today,
    )
    FormButtons(nav, words.text(R.string.problems_case_start_plan), enabled = plan != null) {
        val picked = plan?.id ?: return@FormButtons
        nav.save { followPlan(case.id, picked, on) }
    }
}

@Composable
internal fun MovePage(nav: ProblemNav, book: ProblemBook, case: CaseRead) {
    val words = nav.words
    val view = case.view
    val step = view.step?.takeIf { nav.page == Pages.move(case.id, it.id, view.round) }
    val current = view.nextDue?.takeIf { it > book.today } ?: book.today
    var day by rememberSaveable { mutableStateOf(current.toString()) }
    WatchForm(nav, day)
    val on = LocalDate.parse(day)

    FormTitle(words.text(R.string.problems_case_move), nav, case)
    DateButton(words.text(R.string.problems_case_move_to), on, words.date(on), { day = it.toString() }, min = book.today)
    if (step == null) Muted(words.text(R.string.garden_changed))
    FormButtons(nav, words.text(R.string.problems_case_move), enabled = step != null) {
        val id = step?.id ?: return@FormButtons
        nav.save { moveStep(case.id, id, view.round, on) }
    }
}

/** Ids kept as one text, so a picked set survives the phone being turned. */
private fun String.ids() = split(',').filter { it.isNotEmpty() }
private fun String.with(id: String) = (ids() - id + id).joinToString(",")
private fun String.without(id: String) = (ids() - id).joinToString(",")

private const val MATCHES_SHOWN = 6

/** A search field that offers the plants matching what is typed. */
@Composable
private fun PlantFinder(nav: ProblemNav, book: ProblemBook, plants: List<Plant>, onPick: (Plant) -> Unit) {
    val words = nav.words
    var search by rememberSaveable { mutableStateOf("") }
    Field(words.text(R.string.problems_case_edit_search_plants), search, { search = it })
    if (search.isBlank()) return
    val matches = remember(plants, search, words, book.places) {
        val query = search.trim()
        plants.filter { matches(nav, book, it, query) }
    }
    if (matches.isEmpty()) Muted(words.text(R.string.problems_case_edit_no_plants_match))
    for (plant in matches.take(MATCHES_SHOWN)) {
        SecondaryButton(words.name(plant).text, nav.enabled, {
            onPick(plant)
            search = ""
        }, Modifier.fillMaxWidth())
    }
}

private fun matches(nav: ProblemNav, book: ProblemBook, plant: Plant, query: String): Boolean {
    if (query.isEmpty()) return true
    return nav.words.name(plant).text.contains(query, ignoreCase = true) ||
        plant.genus?.contains(query, ignoreCase = true) == true ||
        plant.species?.contains(query, ignoreCase = true) == true ||
        plant.cultivar?.contains(query, ignoreCase = true) == true ||
        book.places.nameOf(plant.placeId)?.contains(query, ignoreCase = true) == true
}

/** Found some on a case being watched: ask where first, then go back to treating. */
@Composable
internal fun FoundPage(nav: ProblemNav, book: ProblemBook, case: CaseRead) {
    val words = nav.words
    val view = case.view
    val found = view.case.foundOnPlantIds
    val foundSet = remember(found) { found.toHashSet() }
    val keeper = remember { listSaver<FoundChecks, String>(
        save = { listOf(it.on.joinToString(","), it.off.joinToString(",")) },
        restore = { FoundChecks(it[0].ids().toSet(), it[1].ids().toSet()) },
    ) }
    var checks by rememberSaveable(stateSaver = keeper) { mutableStateOf(FoundChecks()) }
    var extra by rememberSaveable { mutableStateOf("") }
    val tickedSet = remember(checks, foundSet) { checks.checked(foundSet) }
    val extraList = remember(extra) { extra.ids() }
    WatchForm(nav, checks.on.sorted(), checks.off.sorted())
    val viewIds = remember(view.plants) { view.plants.mapTo(HashSet()) { it.id } }
    val outside = remember(book.plants, viewIds) { book.plants.filter { it.inCollection && it.id !in viewIds } }
    val outsideById = remember(outside) { outside.associateBy { it.id } }
    val shown = remember(view.plants, extraList, outsideById) { view.plants + extraList.mapNotNull(outsideById::get) }
    val shownIds = remember(shown) { shown.mapTo(HashSet()) { it.id } }
    val remainingOutside = remember(outside, shownIds) { outside.filter { it.id !in shownIds } }

    FormTitle(words.text(R.string.problems_case_where_title), nav, case)
    Muted(words.text(R.string.problems_case_where_hint))
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        items(shown, key = { it.id }) { plant ->
            CheckRow(
                words.name(plant).text, plant.id in tickedSet,
                { checks = checks.pick(plant.id, it, foundSet) },
                detail = book.places.nameOf(plant.placeId),
            )
        }
    }
    PlantFinder(nav, book, remainingOutside) {
        extra = extra.with(it.id)
        checks = checks.pick(it.id, true, foundSet)
    }
    FormButtons(nav, words.text(R.string.problems_case_back_to_treating)) {
        val (add, remove) = checks.changes(shownIds)
        // Nothing ticked is allowed, and the case still goes back to treating
        nav.save(After.Open(Pages.treat(case.id))) { seen(case.id, add, remove, resume = true) }
    }
}

private const val SEARCH_FROM = 8

private fun errorText(error: CaseFormError) = when (error) {
    CaseFormError.StartInFuture -> R.string.problems_start_date_in_future
    CaseFormError.IntervalTooShort -> R.string.problems_pest_case_interval_too_short
    CaseFormError.PickRoom -> R.string.problems_pest_case_pick_room
    CaseFormError.PickPlant -> R.string.problems_pest_case_pick_plant
    CaseFormError.ResolvedInFuture -> R.string.problems_pest_case_resolved_in_future
    CaseFormError.ResolvedBeforeStart -> R.string.problems_pest_case_resolved_before_start
}

private fun intervalHint(pest: Pest) = when (pest) {
    Pest.SpiderMites -> R.string.problems_case_edit_hint_spider_mites
    Pest.Thrips -> R.string.problems_case_edit_hint_thrips
    Pest.FungusGnats -> R.string.problems_case_edit_hint_fungus_gnats
    Pest.Mealybugs -> R.string.problems_case_edit_hint_mealybugs
    Pest.Scale -> R.string.problems_case_edit_hint_scale
    Pest.Aphids -> R.string.problems_case_edit_hint_aphids
    Pest.Whitefly -> R.string.problems_case_edit_hint_whitefly
    Pest.Other -> R.string.problems_case_edit_hint_other
}

/** The form of a case, which stays when the case is deleted somewhere else, so nothing typed is lost. */
@Composable
internal fun EditCasePage(nav: ProblemNav, book: ProblemBook, case: CaseRead?) {
    val opened by rememberSaveable { mutableStateOf(case?.stored?.toString()) }
    val formId = rememberSaveable { Uuid.random().toString() }
    LaunchedEffect(formId) { nav.question.opened(formId) }
    val stored = opened
    if (stored == null) Muted(nav.words.text(R.string.problems_case_gone)) else CaseFormPage(nav, book, stored)
}

/**
 * PestCaseEdit.razor: a new case, or changes to the stored case in [opened], as it was when the form opened. [plantId] is
 * the plant a new case was started from, which is picked and marked as seen.
 */
@Composable
internal fun CaseFormPage(nav: ProblemNav, book: ProblemBook, opened: String?, plantId: String = "") {
    val words = nav.words
    val old = remember(opened) {
        opened?.let { CaseWrites.form(Json.parseToJsonElement(it).jsonObject, TimeZone.currentSystemDefault()) }
    }
    val from = book.plants.firstOrNull { it.id == plantId && it.inCollection }?.id.orEmpty()

    var pestName by rememberSaveable { mutableStateOf((old?.pest ?: Pest.SpiderMites).name) }
    var day by rememberSaveable { mutableStateOf((old?.startedOn ?: book.today).toString()) }
    var statusName by rememberSaveable { mutableStateOf((old?.status ?: PestCaseStatus.Active).name) }
    var resolved by rememberSaveable { mutableStateOf(old?.resolvedOn?.toString().orEmpty()) }
    var scopeName by rememberSaveable { mutableStateOf((old?.scope ?: PestScope.PickedPlants).name) }
    var placeId by rememberSaveable { mutableStateOf(old?.placeId) }
    var picked by rememberSaveable { mutableStateOf(old?.plantIds?.joinToString(",") ?: from) }
    var found by rememberSaveable { mutableStateOf(old?.foundOnPlantIds?.joinToString(",") ?: from) }
    var interval by rememberSaveable { mutableStateOf((old?.intervalDays ?: usualIntervalDays(Pest.SpiderMites)).toString()) }
    var notes by rememberSaveable { mutableStateOf(old?.notes.orEmpty()) }
    var planId by rememberSaveable { mutableStateOf<String?>(null) }
    var search by rememberSaveable { mutableStateOf("") }
    var errors by rememberSaveable { mutableStateOf("") }

    val pest = Pest.valueOf(pestName)
    val status = PestCaseStatus.valueOf(statusName)
    val scope = PestScope.valueOf(scopeName)
    val started = LocalDate.parse(day)
    val resolvedOn = if (status == PestCaseStatus.Resolved) resolved.ifEmpty { null }?.let(LocalDate::parse) ?: book.today else null
    val plants = remember(book.plants) { book.plants.filter { it.inCollection } }
    val pickedList = remember(picked) { picked.ids() }
    val pickedSet = remember(pickedList) { pickedList.toHashSet() }
    val foundList = remember(found) { found.ids() }
    val foundSet = remember(foundList) { foundList.toHashSet() }
    val target = if (opened == null) nav.photos?.target(nav.page) else null
    val hasPhotos = target != null && nav.photos?.waitFor(target) == true
    // What Save would store, so a search for a plant, or one ticked and unticked, is no change
    WatchForm(
        nav, pest, day, status, resolved.takeIf { status == PestCaseStatus.Resolved }, scope,
        placeId.takeIf { scope == PestScope.Room },
        pickedList.sorted().takeIf { scope == PestScope.PickedPlants }, foundList.sorted(),
        interval.trim(), notes.ifBlank { null }, planId, photos = hasPhotos,
    )

    Title(words.text(if (old == null) R.string.problems_open_acase else R.string.problems_case_edit_title))

    Heading(words.text(R.string.problems_case_edit_what_found))
    Label(words.text(R.string.problems_case_edit_pest))
    Chips(Pest.entries.map { it to words.pest(it) }, { pest == it }, { next ->
        // The interval follows the pest on a new case, unless a number of one's own was typed
        if (old == null && interval == usualIntervalDays(pest).toString()) interval = usualIntervalDays(next).toString()
        pestName = next.name
    })
    DateButton(
        words.text(R.string.problems_case_edit_found_on), started, words.date(started), { day = it.toString() },
        max = book.today,
    )
    PestCaseGuide(pest, words.text(if (old == null) R.string.problems_open_acase else R.string.problems_case_edit_title))
    if (old != null) {
        Label(words.text(R.string.problems_case_edit_how_it_stands))
        Chips(PestCaseStatus.entries.map { it to words.status(it) }, { status == it }, { statusName = it.name })
        Muted(words.text(R.string.problems_case_edit_status_hint))
        if (resolvedOn != null) {
            DateButton(
                words.text(R.string.problems_case_edit_resolved_on), resolvedOn, words.date(resolvedOn),
                { resolved = it.toString() }, min = started, max = book.today,
            )
        }
    }

    Heading(words.text(R.string.problems_case_edit_what_covers))
    Chips(
        listOf(
            PestScope.PickedPlants to words.text(R.string.problems_case_edit_pick_plants),
            PestScope.Room to words.text(R.string.problems_case_edit_one_room),
            PestScope.Everywhere to words.text(R.string.problems_case_edit_all_plants),
        ),
        { scope == it },
        { next ->
            scopeName = next.name
            if (next != PestScope.Room) placeId = null
            picked = if (next == PestScope.PickedPlants) found.ids().fold(picked) { all, id -> all.with(id) } else ""
        },
    )
    if (scope == PestScope.PickedPlants) {
        if (plants.size > SEARCH_FROM) Field(words.text(R.string.problems_case_edit_search_plants), search, { search = it })
        Muted(words.text(R.string.problems_case_edit_picked, pickedSet.size.toString()))
        val shown = remember(plants, search, words, book.places) {
            if (plants.size > SEARCH_FROM) {
                val query = search.trim()
                plants.filter { matches(nav, book, it, query) }
            } else {
                plants
            }
        }
        if (shown.isEmpty()) Muted(words.text(R.string.problems_case_edit_no_plants_match))
        if (shown.isNotEmpty()) LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(shown, key = { it.id }) { plant ->
                val on = plant.id in pickedSet
                val seenHere = plant.id in foundSet
                val name = words.name(plant).text
                Column {
                    CheckRow(name, on, {
                        picked = if (it) picked.with(plant.id) else picked.without(plant.id)
                        // A plant taken out of the case isn't one the pest was seen on any more
                        if (!it) found = found.without(plant.id)
                    }, detail = book.places.nameOf(plant.placeId))
                    if (on) {
                        val label = words.text(R.string.problems_case_seen_here)
                        Chips(
                            listOf(Unit to label), { seenHere },
                            { found = if (seenHere) found.without(plant.id) else found.with(plant.id) },
                            description = "$label, $name",
                        )
                    }
                }
            }
        }
    } else {
        if (scope == PestScope.Room) {
            Label(words.text(R.string.problems_case_edit_room))
            val language = words.text(R.string.today_language)
            val choices = remember(book.places, language) {
                val byName = compareBy<Place, String>(displayNameOrder(language)) { it.name }
                val spots = book.places.live.groupBy { book.places.find(it.roomId)?.id }
                book.places.rooms.sortedWith(byName).flatMap { room ->
                    listOf(room) + spots[room.id].orEmpty().sortedWith(byName)
                }.mapNotNull { place -> book.places.nameOf(place.id)?.let { place.id as String? to it } }
            }
            Chips(
                choices,
                { placeId == it }, { placeId = it },
            )
        } else {
            Muted(words.text(R.string.problems_case_edit_everywhere))
        }
        val seen = remember(plants, foundSet) { plants.filter { it.id in foundSet } }
        val unseen = remember(plants, foundSet) { plants.filter { it.id !in foundSet } }
        Label(words.text(R.string.problems_app_seen_on))
        for (plant in seen) {
            val name = words.name(plant).text
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Body(name) }
                QuietButton(words.text(R.string.problems_app_remove), nav.enabled, { found = found.without(plant.id) })
            }
        }
        PlantFinder(nav, book, unseen) { found = found.with(it.id) }
    }

    val photoPlants = remember(plants, scope, pickedSet) {
        if (scope == PestScope.PickedPlants) plants.filter { it.id in pickedSet } else plants
    }
    val photoPlant = if (target == null) null else {
        nav.photos?.onCaseForm(nav, target, hasPhotos, photoPlants, foundList, marksSeen = true)
    }

    Heading(words.text(R.string.problems_case_edit_treatment))
    if (old == null && book.plans.isNotEmpty()) {
        Label(words.text(R.string.problems_case_edit_plan))
        Chips(
            listOf(null as String? to words.text(R.string.problems_case_edit_no_plan)) + book.plans.map { it.id to it.name },
            { planId == it }, { planId = it },
        )
        book.plans.firstOrNull { it.id == planId }?.let { Muted(words.summary(it)) }
    }
    Field(
        words.text(R.string.problems_case_edit_treat_every), interval, { interval = it }, number = true,
        hint = words.text(intervalHint(pest)),
    )
    Field(words.text(R.string.problems_case_edit_notes), notes, { notes = it }, lines = 3)

    for (name in errors.ids()) ErrorLine(words.text(errorText(CaseFormError.valueOf(name))))
    val save: () -> Unit = save@{
        val form = CaseForm(
            pest, started, status, resolvedOn, scope, placeId.takeIf { scope == PestScope.Room },
            if (scope == PestScope.PickedPlants) picked.ids() else emptyList(), found.ids(),
            interval.trim().toIntOrNull() ?: 0, notes.ifBlank { null },
        )
        val wrong = CaseWrites.errors(form, book.today)
        errors = wrong.joinToString(",") { it.name }
        if (wrong.isNotEmpty()) return@save nav.question.hide()
        if (opened == null) {
            val plan = planId
            nav.save(After.Open(Pages.case(""))) {
                openCase(form, plan, target.takeIf { photoPlant != null || hasPhotos }, photoPlant)
            }
        } else {
            val answers = nav.question.answers
            nav.save { editCase(opened, form, answers) }
        }
    }
    if (opened != null) {
        NewerVersion(
            nav.question, remember(book, words) { CaseFormWords(words, book) }, nav.enabled, onBringBack = save, onLeave = nav.drop,
            goneNote = words.text(R.string.newer_gone_treatments),
        )
    }
    val photosReady = target == null || photoPlant != null || (!hasPhotos && nav.photos?.inboxLoaded() == true)
    FormButtons(nav, words.text(if (old == null) R.string.problems_case_edit_open else R.string.problems_app_save),
        enabled = photosReady, onSave = save)
}

/** What the question about a newer version calls the parts of a case, which is what the form calls them. */
private class CaseFormWords(private val words: ProblemWords, private val book: ProblemBook) : EditWords {
    override fun heading(unit: EditUnit) = words.text(
        when (unit.fields.first()) {
            "pest" -> R.string.problems_case_edit_pest
            "startedOn" -> R.string.problems_case_edit_found_on
            "status" -> R.string.problems_case_edit_how_it_stands
            "scope" -> R.string.problems_case_edit_what_covers
            "intervalDays" -> R.string.problems_case_edit_treat_every
            else -> R.string.problems_case_edit_notes
        },
    )

    override fun value(unit: EditUnit, values: JsonObject): String? {
        fun text(name: String) = (values[name] as? JsonPrimitive)?.contentOrNull
        val value = text(unit.fields.first()) ?: return null
        return when (unit.fields.first()) {
            "pest" -> words.pest(Pest.valueOf(value))
            "startedOn" -> words.date(LocalDate.parse(value))
            "status" -> words.joined(words.status(PestCaseStatus.valueOf(value)), text("resolvedOn")?.let { words.date(LocalDate.parse(it)) })
            "scope" -> when (PestScope.valueOf(value)) {
                PestScope.Everywhere -> words.text(R.string.today_scope_all_plants)
                PestScope.Room -> book.places.nameOf(text("placeId"))
                PestScope.PickedPlants -> {
                    val picked = (values["plantIds"] as? JsonArray).orEmpty().map { it.jsonPrimitive.content }.toSet()
                    book.plants.filter { it.id in picked }.joinToString { words.name(it).text }.ifEmpty { null }
                }
            } ?: words.text(R.string.newer_not_here)
            else -> value
        }
    }

    override fun reason(reason: Any) = words.text(errorText(reason as CaseFormError))

    override fun loses(what: List<String>) = words.text(
        R.string.newer_loses_seen,
        book.plants.filter { it.id in what }.joinToString { words.name(it).text }.ifEmpty { words.text(R.string.newer_not_here) },
    )
}

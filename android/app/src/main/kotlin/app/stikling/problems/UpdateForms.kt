package app.stikling.problems

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import app.stikling.R
import app.stikling.core.edits.EditUnit
import app.stikling.core.problems.ProblemBook
import app.stikling.core.problems.ProblemRead
import app.stikling.core.today.ProblemUpdateWrites
import app.stikling.core.today.UpdateAction
import app.stikling.core.today.UpdateForm
import app.stikling.core.today.UpdateFormError
import app.stikling.core.today.UpdateTrend
import app.stikling.edits.EditWords
import app.stikling.edits.NewerVersion
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/** ProblemSheet.razor in update mode. It stays when the problem is deleted somewhere else, so nothing typed is lost. */
@Composable
internal fun UpdatePage(nav: ProblemNav, book: ProblemBook, row: ProblemRead?) {
    val problem by rememberSaveable { mutableStateOf(row?.stored?.toString()) }
    val opened = problem ?: return Muted(nav.words.text(R.string.problems_problem_gone))
    UpdateFields(nav, book, row, opened, null)
}

/** ProblemSheet.razor for an update that is there already. */
@Composable
internal fun EditUpdatePage(nav: ProblemNav, book: ProblemBook, updateId: String) {
    val row = book.problems.firstOrNull { it.updates.any { update -> update.id == updateId } }
    val problem by rememberSaveable { mutableStateOf(row?.stored?.toString()) }
    val update by rememberSaveable { mutableStateOf(row?.updates?.first { it.id == updateId }?.stored?.toString()) }
    val opened = problem ?: return Muted(nav.words.text(R.string.problems_update_gone))
    val problemId = remember(opened) { ProblemUpdateWrites.id(json(opened)) }
    UpdateFields(nav, book, row ?: book.problems.firstOrNull { it.id.equals(problemId, ignoreCase = true) }, opened, update)
}

/**
 * The form, over the stored problem and update as they were when it opened. [update] is null for a new one, which is the
 * only kind that takes photos, as on the web. [row] is the problem as it is now, or null when it is gone.
 */
@Composable
private fun UpdateFields(nav: ProblemNav, book: ProblemBook, row: ProblemRead?, problem: String, update: String?) {
    val words = nav.words
    val startedOn = remember(problem) { ProblemUpdateWrites.startedOn(json(problem)) }
    val old = remember(update) { update?.let { ProblemUpdateWrites.form(json(it)) } }
    val oldChoice = remember(old) { old?.let(ProblemUpdateWrites::lookAgainChoice) }
    val of = rememberSaveable { words.joined(row?.plant?.let { words.name(it).text }, row?.let { words.signs(it.problem.knownSigns) }) }
    val hadUpdates = rememberSaveable { row?.updates?.isNotEmpty() == true }

    var trend by rememberSaveable { mutableStateOf(old?.trend.orEmpty()) }
    var did by rememberSaveable { mutableStateOf(known(old?.did.orEmpty()).joinToString(",") { it.name }) }
    var day by rememberSaveable { mutableStateOf((old?.occurredOn ?: book.today).toString()) }
    var note by rememberSaveable { mutableStateOf(old?.note.orEmpty()) }
    var again by rememberSaveable { mutableStateOf(oldChoice ?: row?.lookAgainGap ?: 0) }
    var errors by rememberSaveable { mutableStateOf("") }
    var deleting by rememberSaveable { mutableStateOf(false) }
    val on = LocalDate.parse(day)
    val actions = known(did.split(','))
    val photos = nav.photos.takeIf { update == null }
    val target = photos?.target(nav.page)
    val hasPhotos = target != null && photos.waitFor(target)
    WatchForm(nav, trend, actions.sorted(), day, note, again, photos = hasPhotos)
    LaunchedEffect(nav.page) { nav.question.opened(problemFormId(nav.page)) }

    Title(words.text(if (old == null) R.string.problems_problem_how_does_it_look else R.string.problems_update_change))
    Muted(of)
    Chips(
        UpdateTrend.entries.map { it.name to words.trend(it) }, { trend == it },
        { trend = if (trend == it) "" else it },
    )
    Label(words.text(R.string.problems_sheet_what_did_you_do))
    Chips(
        UpdateAction.entries.map { it to words.action(it) }, { it in actions },
        { picked -> did = (if (picked in actions) actions - picked else actions + picked).joinToString(",") { it.name } },
    )
    DateButton(
        words.text(R.string.problems_problem_closed_on), on, words.date(on), { day = it.toString() },
        min = startedOn, max = book.today,
    )
    if (target != null) photos.OnForm(nav, target)
    Field(words.text(R.string.problems_sheet_note), note, { note = it }, lines = 3)
    LookAgain(nav, again) { again = it }

    val stored = old?.did.orEmpty()
    // What wasn't touched is saved as it was, also when the form shows it a little differently
    val form = UpdateForm(
        on, trend.ifEmpty { null },
        if (actions.toSet() == known(stored).toSet()) stored else ProblemUpdateWrites.names(stored, actions),
        note.ifBlank { null },
        if (old != null && again == oldChoice && on == old.occurredOn) old.lookAgainOn else ProblemUpdateWrites.lookAgainOn(on, again),
    )
    val id = remember(update) { update?.let { ProblemUpdateWrites.id(json(it)) } }
    val now = id?.let { row?.updates?.firstOrNull { update -> update.id.equals(it, ignoreCase = true) } }
    for (name in errors.split(',').filter { it.isNotEmpty() }) ErrorLine(words.updateError(UpdateFormError.valueOf(name)))
    val save: () -> Unit = save@{
        val onLine = if (hasPhotos) 1 else now?.photoIds?.size ?: 0
        val wrong = ProblemUpdateWrites.errors(form, startedOn, onLine, book.today)
        errors = wrong.joinToString(",") { it.name }
        if (wrong.isNotEmpty()) return@save nav.question.hide()
        val answers = nav.question.answers
        nav.save { if (update == null) addUpdate(problem, form, target, answers) else editUpdate(problem, update, form, answers) }
    }
    NewerVersion(
        nav.question, remember(words) { UpdateFormWords(words) }, nav.enabled, onBringBack = save, onLeave = nav.drop,
        goneNote = when {
            row != null -> null
            update != null -> words.text(R.string.newer_gone_problem)
            hadUpdates -> words.text(R.string.newer_gone_updates)
            else -> null
        },
    )
    PrimaryButton(words.text(R.string.problems_app_save), nav.enabled, save, Modifier.fillMaxWidth())
    QuietButton(words.text(R.string.cancel), nav.enabled, nav.back)
    if (now != null) {
        QuietButton(words.text(R.string.problems_update_delete), nav.enabled, { deleting = true }, danger = true)
        if (deleting) {
            val text = if (now.photoIds.isEmpty()) R.string.problems_update_delete_ask else R.string.problems_update_delete_ask_photos
            Confirm(words.text(text), words.text(R.string.problems_update_delete), {
                deleting = false
                nav.save { removeUpdate(now.id) }
            }) { deleting = false }
        }
    }
}

private fun json(text: String) = Json.parseToJsonElement(text).jsonObject

private fun known(names: List<String>) = names.mapNotNull { name -> UpdateAction.entries.firstOrNull { it.name == name } }

private fun ProblemWords.updateError(error: UpdateFormError) = text(
    when (error) {
        UpdateFormError.NeedsSomething -> R.string.problems_app_update_empty
        UpdateFormError.BeforeProblem -> R.string.problems_update_before_problem
        UpdateFormError.InFuture -> R.string.problems_update_in_future
        UpdateFormError.LookAgainBefore -> R.string.problems_update_look_again_after
    },
)

/** What the question about a newer version calls the parts of an update, which is what the form calls them. */
private class UpdateFormWords(private val words: ProblemWords) : EditWords {
    override fun heading(unit: EditUnit) = words.text(
        when (unit.fields.first()) {
            "trend" -> R.string.problems_problem_how_does_it_look
            "did" -> R.string.problems_sheet_what_did_you_do
            "occurredOn" -> R.string.problems_problem_closed_on
            "lookAgainOn" -> R.string.problems_sheet_look_again
            else -> R.string.problems_sheet_note
        },
    )

    override fun value(unit: EditUnit, values: JsonObject): String? {
        val field = unit.fields.first()
        // An answer a newer version of the app wrote has no words here
        val unknown = words.text(R.string.newer_not_here)
        if (field == "did") {
            val names = (values[field] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            return if (names.isEmpty()) null else words.actions(names).ifEmpty { unknown }
        }
        val value = (values[field] as? JsonPrimitive)?.contentOrNull ?: return null
        return when (field) {
            "trend" -> words.trend(value) ?: unknown
            "occurredOn", "lookAgainOn" -> words.date(LocalDate.parse(value))
            else -> value
        }
    }

    override fun reason(reason: Any) = words.updateError(reason as UpdateFormError)
}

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
import app.stikling.core.model.ProblemSign
import app.stikling.core.problems.ProblemBook
import app.stikling.core.problems.ProblemRead
import app.stikling.core.today.ProblemForm
import app.stikling.core.today.ProblemFormError
import app.stikling.core.today.ProblemUpdateWrites
import app.stikling.edits.EditWords
import app.stikling.edits.NewerVersion
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/**
 * ProblemSheet.razor for a problem that is there already: what was seen, since when, the note and when to look again. [row]
 * is the problem as it is now, or null when it is gone. The form stays then, so nothing typed is lost.
 */
@Composable
internal fun EditProblemPage(nav: ProblemNav, book: ProblemBook, row: ProblemRead?) {
    val words = nav.words
    val stored by rememberSaveable { mutableStateOf(row?.stored?.toString()) }
    val opened = stored
    if (opened == null || !nav.canEdit) return Muted(words.text(R.string.problems_problem_gone))
    val problem = remember(opened) { Json.parseToJsonElement(opened).jsonObject }
    val old = remember(problem) { ProblemUpdateWrites.problemForm(problem) }
    val oldChoice = remember(old) { ProblemUpdateWrites.lookAgainChoice(old.startedOn, old.lookAgainOn) }
    val name = rememberSaveable { row?.plant?.let { words.name(it).text }.orEmpty() }

    var signs by rememberSaveable { mutableStateOf(known(old.signs).joinToString(",") { it.name }) }
    var day by rememberSaveable { mutableStateOf(old.startedOn.toString()) }
    var note by rememberSaveable { mutableStateOf(old.note.orEmpty()) }
    var again by rememberSaveable { mutableStateOf(oldChoice) }
    var errors by rememberSaveable { mutableStateOf("") }
    val on = LocalDate.parse(day)
    val seen = known(signs.split(','))
    WatchForm(nav, seen.sorted(), day, note, again)
    LaunchedEffect(nav.page) { nav.question.opened(problemFormId(nav.page)) }

    Title(words.text(R.string.problems_problem_somethings_wrong))
    Muted(name)
    Signs(nav, seen) { signs = it.joinToString(",") { sign -> sign.name } }
    val plant = row?.plant?.takeIf { it.inCollection }
    if (seen.isNotEmpty() && plant != null) {
        SecondaryButton(words.text(R.string.symptoms_check_button), nav.enabled, { nav.open(Pages.symptoms(plant.id, seen)) })
    }
    DateButton(words.text(R.string.problems_sheet_since), on, words.date(on), { day = it.toString() }, max = book.today)
    Field(words.text(R.string.problems_sheet_note), note, { note = it }, lines = 3)
    LookAgain(nav, again) { again = it }

    // What wasn't touched is saved as it was, also when the form shows it a little differently
    val form = ProblemForm(
        on, if (seen.toSet() == known(old.signs).toSet()) old.signs else ProblemUpdateWrites.signNames(old.signs, seen),
        note.ifBlank { null },
        if (again == oldChoice && on == old.startedOn) old.lookAgainOn else ProblemUpdateWrites.lookAgainOn(on, again),
    )
    for (error in errors.split(',').filter { it.isNotEmpty() }) ErrorLine(words.problemError(ProblemFormError.valueOf(error)))
    val save: () -> Unit = save@{
        val wrong = ProblemUpdateWrites.errors(form, ProblemUpdateWrites.closedOn(problem), book.today)
        errors = wrong.joinToString(",") { it.name }
        if (wrong.isNotEmpty()) return@save nav.question.hide()
        val answers = nav.question.answers
        nav.save { editProblem(opened, form, answers) }
    }
    NewerVersion(
        nav.question, remember(words) { ProblemFormWords(words) }, nav.enabled, onBringBack = save, onLeave = nav.drop,
        goneNote = words.text(R.string.newer_gone_updates),
    )
    PrimaryButton(words.text(R.string.problems_app_save), nav.enabled && form.signs.isNotEmpty(), save, Modifier.fillMaxWidth())
    QuietButton(words.text(R.string.cancel), nav.enabled, nav.back)
}

private fun known(names: List<String>) = names.mapNotNull { name -> ProblemSign.entries.firstOrNull { it.name == name } }

private fun ProblemWords.problemError(error: ProblemFormError) = text(
    when (error) {
        ProblemFormError.NeedsSigns -> R.string.problems_problem_pick_signs
        ProblemFormError.StartInFuture -> R.string.problems_start_date_in_future
        ProblemFormError.EndBeforeStart -> R.string.problems_problem_end_before_start
        ProblemFormError.LookAgainBefore -> R.string.problems_problem_look_again_after
    },
)

/** What the question about a newer version calls the parts of a problem, which is what the form calls them. */
private class ProblemFormWords(private val words: ProblemWords) : EditWords {
    override fun heading(unit: EditUnit) = words.text(
        when (unit.fields.first()) {
            "startedOn" -> R.string.problems_sheet_since
            "signs" -> R.string.problems_sheet_what_do_you_see
            "lookAgainOn" -> R.string.problems_sheet_look_again
            else -> R.string.problems_sheet_note
        },
    )

    override fun value(unit: EditUnit, values: JsonObject): String? {
        val field = unit.fields.first()
        if (field == "signs") {
            val names = (values[field] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            // A sign a newer version of the app wrote has no words here
            return if (names.isEmpty()) null else known(names).takeIf { it.isNotEmpty() }?.let(words::signs) ?: words.text(R.string.newer_not_here)
        }
        val value = (values[field] as? JsonPrimitive)?.contentOrNull ?: return null
        return if (field == "note") value else words.date(LocalDate.parse(value))
    }

    override fun reason(reason: Any) = words.problemError(reason as ProblemFormError)
}

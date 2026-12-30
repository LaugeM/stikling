package app.stikling.problems

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import app.stikling.R
import app.stikling.core.edits.EditUnit
import app.stikling.core.model.Plant
import app.stikling.core.problems.ProblemBook
import app.stikling.edits.EditWords
import app.stikling.edits.NewerVersion
import kotlin.uuid.Uuid
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** A plant is looked over for pests without a case: nothing was found, or what was found goes on a case. */
@Composable
internal fun CheckPlantPage(nav: ProblemNav, book: ProblemBook, plantId: String) {
    val words = nav.words
    val plant = checkable(nav, book, plantId) ?: return
    val opening = rememberSaveable(nav.space, plant.id) { Uuid.random().toString() }
    var day by rememberSaveable { mutableStateOf(book.today.toString()) }
    var notes by rememberSaveable { mutableStateOf("") }
    WatchForm(nav, day, notes)
    val on = LocalDate.parse(day)

    Title(words.text(R.string.problems_check_title))
    Muted(words.name(plant).text)
    DateButton(words.text(R.string.problems_check_day), on, words.date(on), { day = it.toString() }, max = book.today)
    Field(words.text(R.string.problems_check_notes), notes, { notes = it }, lines = 2)
    LaunchedEffect(nav.page) { nav.question.opened(problemFormId(nav.page)) }
    val save: () -> Unit = {
        val answers = nav.question.answers
        nav.save { checkPlant(plant.id, on, notes, opening, answers) }
    }
    NewerVersion(nav.question, remember(words) { CheckWords(words) }, nav.enabled, onBringBack = save, onLeave = nav.drop)
    PrimaryButton(words.text(R.string.problems_check_no_signs), nav.enabled, save)
    SecondaryButton(words.text(R.string.problems_check_found), nav.enabled, {
        nav.open(if (book.cases.any { it.view.case.isOpen }) Pages.foundOn(plant.id) else Pages.newCase(plant.id))
    })
    QuietButton(words.text(R.string.cancel), nav.enabled, nav.back)
}

/** What the question about a newer version calls the parts of a check, which is what the form calls them. */
private class CheckWords(private val words: ProblemWords) : EditWords {
    override fun heading(unit: EditUnit) = words.text(
        if (unit.fields.first() == "occurredOn") R.string.problems_check_day else R.string.problems_check_notes)

    override fun value(unit: EditUnit, values: JsonObject): String? {
        val field = unit.fields.first()
        val value = (values[field] as? JsonPrimitive)?.contentOrNull ?: return null
        return if (field == "notes") value else words.date(LocalDate.parse(value))
    }

    override fun reason(reason: Any) = reason.toString()
}

/** Which case the pests on a plant belong to: one that is open already, or a new one. */
@Composable
internal fun FoundOnPage(nav: ProblemNav, book: ProblemBook, plantId: String) {
    val words = nav.words
    val plant = checkable(nav, book, plantId) ?: return
    Title(words.text(R.string.problems_check_found_title))
    Muted(words.name(plant).text)
    Muted(words.text(R.string.problems_check_found_hint))
    book.cases.filter { it.view.case.isOpen }.forEach { row ->
        OpenRow(words.pest(row.view.case.pest), {
            if (nav.enabled) nav.save(After.Open(Pages.case(row.id))) { foundOnCase(row.id, plant.id) }
        }, R.drawable.ic_pest, alertTile = true) { Muted(words.scope(row.view)) }
    }
    SecondaryButton(words.text(R.string.problems_check_new_case), nav.enabled, { nav.open(Pages.newCase(plant.id)) })
}

/** The plant, when it is still here and the person may write. Says so when it is gone. */
@Composable
private fun checkable(nav: ProblemNav, book: ProblemBook, plantId: String): Plant? {
    val plant = book.plants.firstOrNull { it.id == plantId && it.inCollection }
    if (plant == null) Muted(nav.words.text(R.string.problems_check_plant_gone))
    return plant.takeIf { nav.canEdit }
}

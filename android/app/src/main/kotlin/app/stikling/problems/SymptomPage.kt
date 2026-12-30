package app.stikling.problems

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import app.stikling.R
import app.stikling.core.model.ProblemSign
import app.stikling.core.problems.HowFast
import app.stikling.core.problems.ProblemBook
import app.stikling.core.problems.SoilNow
import app.stikling.core.problems.SymptomCause
import app.stikling.core.problems.SymptomCauseKind
import app.stikling.core.problems.SymptomCheck
import app.stikling.core.problems.SymptomContext
import app.stikling.core.problems.SymptomFactKind
import app.stikling.core.problems.WhichLeaves
import app.stikling.guides.GuideLink

/**
 * SymptomCheckView.razor, "What could it be?": the few likely causes for the [signs] someone picked, and what to look at for
 * each. It reads what the app knows about the plant and saves nothing, so it is there for everyone who can see the plant.
 */
@Composable
internal fun SymptomPage(nav: ProblemNav, book: ProblemBook, plantId: String, signs: List<ProblemSign>) {
    val words = nav.words
    val plant = book.plants.firstOrNull { it.id == plantId }
    if (plant == null) {
        Muted(words.text(R.string.problems_problem_gone))
        return
    }
    var leaves by rememberSaveable { mutableStateOf(WhichLeaves.NotSure) }
    var speed by rememberSaveable { mutableStateOf(HowFast.NotSure) }
    // Null until it is answered, and then a meter reading answers it
    var answered by rememberSaveable { mutableStateOf<SoilNow?>(null) }
    var unticked by rememberSaveable { mutableStateOf("") }
    // Worked out before the page is drawn, so it is whole at once and keeps its place when the phone is turned
    val known = remember(book, plantId) { book.symptoms(plantId) }
    val soil = answered ?: known?.soilFromMeter ?: SoilNow.NotSure
    val out = unticked.split(',').filter { it.isNotEmpty() }.map(SymptomFactKind::valueOf).toSet()

    Title(words.text(R.string.symptoms_check_button))
    Muted(words.joined(words.name(plant).text, words.signs(signs)))
    Body(words.text(R.string.symptoms_intro))

    Question(words, R.string.symptoms_question_leaves, SymptomWords.leaves, leaves) { leaves = it }
    Question(words, R.string.symptoms_question_fast, SymptomWords.speeds, speed) { speed = it }
    Question(words, R.string.symptoms_question_soil, SymptomWords.soils, soil) { answered = it }
    known?.meterDay?.takeIf { known.soilFromMeter == soil }?.let { Muted(words.text(R.string.symptoms_from_meter, words.date(it))) }

    if (known == null) return
    if (known.lines.isNotEmpty()) {
        Heading(words.text(R.string.symptoms_knows_heading))
        Muted(words.text(R.string.symptoms_knows_hint))
        for (line in known.lines) {
            CheckRow(SymptomWords.fact(words, line), line.kind !in out, { ticked ->
                unticked = (if (ticked) out - line.kind else out + line.kind).joinToString(",") { it.name }
            })
        }
    }

    val causes = SymptomCheck.rank(signs, leaves, speed, soil, known.facts.without(out))
    val names = causes.joinToString(", ") { words.text(SymptomWords.name(it.kind)) }
        .ifEmpty { words.text(R.string.symptoms_no_clear) }
    // The answers are above the causes, so a screen reader hears what they changed
    Heading(words.text(R.string.symptoms_causes_heading), Modifier.semantics {
        liveRegion = LiveRegionMode.Polite
        stateDescription = names
    })
    if (causes.isEmpty()) {
        Body(words.text(R.string.symptoms_no_clear))
        Panel { SymptomWords.general.forEach { LookAt(words.text(it)) } }
    }
    for (cause in causes) CausePanel(nav, cause, known, plantId, canOpenCase = nav.canEdit && plant.inCollection)
}

@Composable
private fun <T> Question(words: ProblemWords, question: Int, options: List<Pair<T, Int>>, picked: T, onPick: (T) -> Unit) {
    Label(words.text(question))
    Chips(options.map { (value, label) -> value to words.text(label) }, { it == picked }, onPick)
}

@Composable
private fun CausePanel(nav: ProblemNav, cause: SymptomCause, known: SymptomContext, plantId: String, canOpenCase: Boolean) = Panel {
    val words = nav.words
    val context = LocalContext.current
    Heading(words.text(SymptomWords.name(cause.kind)))
    Label(words.text(R.string.symptoms_look_at))
    SymptomWords.checks(cause.kind).forEach { LookAt(words.text(it)) }
    if (cause.kind == SymptomCauseKind.Pests && canOpenCase) {
        SecondaryButton(words.text(R.string.symptoms_open_pest_case), nav.enabled, { nav.open(Pages.newCase(plantId)) })
    }
    if (cause.kind == SymptomCauseKind.Pests) GuideLink("checking-for-pests", words.text(R.string.symptoms_guide_link))
    // The facts that moved it up, in the words of their lines
    val why = cause.because.mapNotNull { fact -> known.lines.firstOrNull { it.kind == fact } }.map { SymptomWords.fact(words, it) }
    if (why.isNotEmpty()) Muted("${words.text(R.string.symptoms_why)} ${words.joined(*why.toTypedArray())}")
    if (cause.sources.isNotEmpty()) {
        Muted(words.text(R.string.symptoms_sources))
        for (source in cause.sources) {
            QuietButton(words.text(SymptomWords.title(source)), true, { openSource(context, source.url) })
        }
    }
}

@Composable
private fun LookAt(text: String) = Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    Body("•", Modifier.semantics { hideFromAccessibility() })
    Body(text, Modifier.weight(1f))
}

private fun openSource(context: Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()).addCategory(Intent.CATEGORY_BROWSABLE))
        return
    } catch (_: ActivityNotFoundException) {
        // No browser, so the address is shown instead
    } catch (_: SecurityException) {
        // The phone may block opening links
    }
    Toast.makeText(context, context.getString(R.string.more_no_browser, url), Toast.LENGTH_LONG).show()
}

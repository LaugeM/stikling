package app.stikling.problems

import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import app.stikling.R
import app.stikling.core.problems.CaseRead
import app.stikling.core.problems.ProblemBook
import kotlinx.datetime.daysUntil
import kotlin.uuid.Uuid

/** The case, rather than a map pin, is the entry point. Merely opening it writes nothing. */
@Composable
internal fun CaseNeighbourPanel(nav: ProblemNav, book: ProblemBook, case: CaseRead) {
    if (!nav.canEdit) return
    val neighbours = remember(book, case.id) { book.neighbours(case.view.case) }
    if (neighbours.isEmpty()) return
    val words = nav.words
    var expanded by rememberSaveable(case.id) { mutableStateOf(false) }
    Panel {
        Heading(words.text(R.string.pleje_case_neighbours))
        QuietButton(words.text(R.string.pleje_case_check_neighbours, neighbours.size), nav.enabled, { expanded = !expanded },
            modifier = Modifier.semantics { if (expanded) collapse { expanded = false; true } else expand { expanded = true; true } })
        Muted(words.text(R.string.pleje_case_neighbours_hint))
        if (expanded) for (row in neighbours) key(row.plant.id) {
            val id = row.plant.id
            val name = words.name(row.plant).text
            val inspection = rememberSaveable(case.id, id) { Uuid.random().toString() }
            HorizontalDivider()
            PlantLink(nav, book, row.plant)
            Muted(row.lastChecked?.let { words.text(R.string.pleje_case_checked, words.daysAgo(maxOf(0, it.daysUntil(book.today)))) }
                ?: words.text(R.string.pleje_case_never_checked))
            Buttons {
                fun label(res: Int) = words.text(res) + ", " + name
                SecondaryButton(words.text(R.string.pleje_case_clean), nav.enabled,
                    { nav.save(After.NeighbourNotice(R.string.pleje_case_neighbour_checked, name)) { neighbour(case.id, id, inspection) } },
                    Modifier.semantics { contentDescription = label(R.string.pleje_case_clean) })
                SecondaryButton(words.text(R.string.pleje_case_add_to_case), nav.enabled,
                    { nav.save(After.NeighbourNotice(R.string.pleje_case_neighbour_added, name)) { neighbour(case.id, id, null) } },
                    Modifier.semantics { contentDescription = label(R.string.pleje_case_add_to_case) })
            }
        }
    }
}

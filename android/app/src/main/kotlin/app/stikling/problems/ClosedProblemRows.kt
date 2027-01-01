package app.stikling.problems

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.plants.PlantPage

/** PlantDetail's history after the leaves. Both profile layouts use one lazy item per problem. */
@Composable
internal fun closedProblemRows(page: PlantPage, spaceId: String?): LazyListScope.() -> Unit {
    val rows = page.closedProblems
    if (rows.isEmpty()) return {}
    var showAll by rememberSaveable(spaceId, page.row.plant.id) { mutableStateOf(false) }
    val res = LocalResources.current
    val words = remember(res, stringResource(R.string.today_language)) { ProblemWords(res) }
    val open = LocalOpenProblem.current
    return {
        item(key = "closed-problems") {
            Heading(stringResource(R.string.plant_problem_history_heading), Modifier.padding(top = 16.dp, bottom = 4.dp))
        }
        items(if (showAll) rows else rows.take(5), key = { "closed-problem:${it.id}" }) { row ->
            val tap = if (open == null) Modifier.semantics(mergeDescendants = true) {}
                else Modifier.clickable(role = Role.Button) { open(Pages.problem(row.id)) }
            Column(Modifier.fillMaxWidth().then(tap).heightIn(min = 48.dp).padding(vertical = 8.dp),
                verticalArrangement = Arrangement.Center) {
                Label(words.signs(row.signs))
                Muted(words.joined(words.monthYear(row.closedOn), words.duration(row.daysLasted),
                    row.outcome?.let { words.outcome(it).replaceFirstChar(Char::lowercase) }))
            }
            HorizontalDivider()
        }
        if (!showAll && rows.size > 5) item(key = "closed-problems-all") {
            QuietButton(stringResource(R.string.plant_problem_history_all, rows.size), true, { showAll = true })
        }
    }
}

package app.stikling.plants

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.plants.PlantPage
import app.stikling.core.plants.recentChanges
import app.stikling.core.problems.PlantChangeKind
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil

@Composable
internal fun RecentChanges(page: PlantPage, today: LocalDate) {
    val look by (LocalContext.current.applicationContext as StiklingApplication).look.state.collectAsStateWithLifecycle()
    val days = look.recentChangesDays
    val changes = remember(page, today, days) { recentChanges(page.row.plant, page.diary, today, days) }
    if (changes.isEmpty()) return
    val labels = changes.map {
        val age = when (val n = it.day.daysUntil(today)) {
            0 -> stringResource(R.string.today_days_ago_today)
            1 -> stringResource(R.string.today_days_ago_yesterday)
            else -> stringResource(R.string.today_days_ago_many, n.toString())
        }
        val place = page.row.location
        if (it.kind == PlantChangeKind.Moved && place != null) {
            stringResource(R.string.display_moved_to, place, age)
        } else stringResource(when (it.kind) {
            PlantChangeKind.Arrived -> R.string.display_arrived
            PlantChangeKind.Repotted -> R.string.display_repotted
            PlantChangeKind.Moved -> R.string.display_moved
        }, age)
    }
    Text(labels.joinToString(" · "), style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

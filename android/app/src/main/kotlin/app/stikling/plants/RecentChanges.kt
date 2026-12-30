package app.stikling.plants

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.core.plants.PlantPage
import app.stikling.core.plants.recentChanges
import app.stikling.core.problems.PlantChangeKind
import kotlinx.datetime.LocalDate

@Composable
internal fun RecentChanges(page: PlantPage, today: LocalDate, text: DiaryText) {
    val days = (LocalContext.current.applicationContext as StiklingApplication).look.state.value.recentChangesDays
    val changes = remember(page, today, days) { recentChanges(page.row.plant, page.diary, today, days) }
    if (changes.isEmpty()) return
    val labels = changes.map {
        stringResource(when (it.kind) {
            PlantChangeKind.Arrived -> R.string.display_arrived
            PlantChangeKind.Repotted -> R.string.display_repotted
            PlantChangeKind.Moved -> R.string.display_moved
        }, text.date(it.day, today))
    }
    Text(labels.joinToString(" · "), style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

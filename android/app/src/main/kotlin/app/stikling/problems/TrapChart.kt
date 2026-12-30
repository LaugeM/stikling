package app.stikling.problems

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.problems.TrapCatch

/** "3 new ones on the trap in 7 days, about 3 a week." */
internal fun ProblemWords.caught(latest: TrapCatch): String {
    val count = plural(R.plurals.trap_catches_new, latest.caught)
    val text = if (latest.days == 0) {
        text(R.string.trap_catches_caught_no_days, count)
    } else {
        text(
            R.string.trap_catches_caught, count,
            plural(R.plurals.problems_duration_day, latest.days),
        )
    }
    return latest.wholePerWeek?.let { text(R.string.trap_catches_about, text, it.toString()) }
        ?: text(R.string.trap_catches_plain, text)
}

private const val SHOWN = 6

/**
 * TrapChart.razor: the catch per week at each of the latest counts, so bars that get shorter say the treatment is working.
 * The bars lie down with the day above each, which leaves room for large text.
 */
@Composable
internal fun TrapChart(words: ProblemWords, catches: List<TrapCatch>) {
    val points = catches.filter { it.perWeek != null }.takeLast(SHOWN)
    // One bar has nothing to be compared with
    if (points.size < 2) return
    val highest = points.maxOf { it.perWeek ?: 0.0 }
    val description = words.text(
        R.string.trap_catches_chart,
        points.joinToString(", ") { words.text(R.string.trap_catches_point, it.wholePerWeek.toString(), words.date(it.on)) },
    )
    Column(
        Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = description },
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (point in points) {
            Column {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Muted(words.date(point.on), Modifier.weight(1f))
                    Body(point.wholePerWeek.toString())
                }
                // A week with none still shows a sliver, so it reads as counted
                val part = if (highest > 0) (point.perWeek!! / highest).toFloat().coerceAtLeast(0.02f) else 0.02f
                Box(
                    Modifier.fillMaxWidth(part).height(8.dp)
                        .background(MaterialTheme.colorScheme.error, RoundedCornerShape(4.dp)),
                )
            }
        }
    }
    Muted(words.text(R.string.trap_catches_caption))
}

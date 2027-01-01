package app.stikling.plants

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.displayFormats
import app.stikling.core.care.NotLoggedStretch
import app.stikling.core.edits.NotLoggedEdits
import app.stikling.core.edits.NotLoggedResult
import app.stikling.core.edits.newestNotLogged
import app.stikling.plantform.GuardForm
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate
import kotlinx.datetime.toJavaLocalDate

private const val Prefix = "not-logged:"
internal fun String.notLoggedTarget(): NotLoggedStretch? {
    if (!startsWith(Prefix)) return null
    val parts = removePrefix(Prefix).split(':')
    if (parts.size != 2) return null
    return NotLoggedStretch(LocalDate.parse(parts[0]), LocalDate.parse(parts[1]))
}

/** Labels.Date uses an abbreviated month and the user’s selected date order. */
@Composable
private fun periodDate(day: LocalDate): String =
    day.toJavaLocalDate().format(displayFormats.fullDate(LocalResources.current.configuration.locales[0]))

/** Nothing is shown on older plants without this list. Helpers and viewers get the facts, not an edit button. */
@Composable
internal fun NotLoggedPeriodLine(days: List<NotLoggedStretch>, edit: Boolean, open: (String) -> Unit) {
    val latest = newestNotLogged(days) ?: return
    val line = stringResource(R.string.not_logged_period_line, periodDate(latest.from), periodDate(latest.to))
    val change = stringResource(R.string.not_logged_period_change)
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Meta(line)
        if (edit) TextButton({ open("$Prefix${latest.from}:${latest.to}") },
            modifier = Modifier.heightIn(min = 48.dp).semantics { onClick("$change: $line", null) }) {
            Text(change)
        }
    }
}

/** Only four dates survive rotation/process death, never a copy of the plant or the rest of its periods. */
@Composable
internal fun NotLoggedPeriodSheet(
    opened: NotLoggedStretch, plantId: String, space: String, opening: String, today: LocalDate,
    canEdit: Boolean, close: () -> Unit, write: suspend (NotLoggedStretch, NotLoggedStretch) -> NotLoggedResult,
) = key(space, plantId, opening, opened.from.toString(), opened.to.toString()) {
    var from by rememberSaveable { mutableStateOf(opened.from.toString()) }
    var until by rememberSaveable { mutableStateOf(opened.to.toString()) }
    var trouble by rememberSaveable { mutableStateOf<SaveProblem?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val days = NotLoggedStretch(LocalDate.parse(from), LocalDate.parse(until))
    val valid = NotLoggedEdits.fits(days, today)
    val changed = days != opened
    GuardForm("plant-period|$plantId|$opening", space, makes = null, unsaved = changed, photos = false,
        leave = close, saving = busy)
    val problem = if (!canEdit) SaveProblem.Refused else trouble
    Sheet(stringResource(R.string.not_logged_period_change), stringResource(R.string.plant_page_save),
        ready = canEdit && valid && changed, busy = busy, problem = problem, close = { if (!busy) close() },
        submit = {
            if (!busy && valid && canEdit && changed) {
                busy = true
                trouble = null
                scope.launch {
                    try {
                        when (write(opened, days)) {
                            NotLoggedResult.Saved, NotLoggedResult.Unchanged -> close()
                            NotLoggedResult.Denied -> trouble = SaveProblem.Refused
                            NotLoggedResult.Changed -> trouble = SaveProblem.Changed
                            NotLoggedResult.Invalid -> trouble = SaveProblem.Failed
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        trouble = SaveProblem.Failed
                    } finally {
                        busy = false
                    }
                }
            }
        }, changed = changed, holds = true) {
        Text(stringResource(R.string.not_logged_period_line, periodDate(opened.from), periodDate(opened.to)))
        DayField(stringResource(R.string.not_logged_period_from), periodDate(days.from), days.from.coerceAtMost(today), today, today) {
            if (!busy) { from = it.toString(); trouble = null }
        }
        DayField(stringResource(R.string.not_logged_period_until), periodDate(days.to), days.to.coerceAtMost(today), today, today) {
            if (!busy) { until = it.toString(); trouble = null }
        }
        if (!valid) Text(stringResource(if (days.from >= days.to) R.string.not_logged_period_order else R.string.not_logged_period_by_today),
            Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }
}

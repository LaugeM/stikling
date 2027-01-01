package app.stikling.plants

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.plants.CareCalendarDay
import app.stikling.core.plants.CareDayMark
import app.stikling.core.plants.PlantCareCalendar
import app.stikling.displayFormats
import kotlinx.datetime.toJavaLocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Read-only. The screen reader gets the totals, one button per marked month and the actual marked
 * dates on expansion, rather than hundreds of anonymous cells. Only one month is open at a time. */
@Composable
internal fun PlantCareYear(calendar: PlantCareCalendar, owner: String) {
    var open by rememberSaveable(owner) { mutableStateOf<String?>(null) }
    val language = stringResource(R.string.today_language)
    val dayPattern = stringResource(R.string.plant_care_year_day_format)
    val formats = displayFormats
    val (monthFormat, dayFormat) = remember(formats, language, dayPattern) {
        val locale = Locale.forLanguageTag(language)
        DateTimeFormatter.ofPattern("MMM", locale) to formats.date(dayPattern, locale)
    }
    // Match the web's aligned day columns without clipping longer Danish month names at 200%.
    val measure = rememberTextMeasurer()
    val labelStyle = MaterialTheme.typography.bodyMedium
    val labelPx = remember(calendar.months, monthFormat, measure, labelStyle) {
        calendar.months.maxOfOrNull { month ->
            measure.measure(monthFormat.format(month.start.toJavaLocalDate()), labelStyle, softWrap = false).size.width
        } ?: 0
    }
    val labelWidth = with(LocalDensity.current) { labelPx.toDp() }
    val watered = pluralStringResource(R.plurals.plant_care_year_times, calendar.waterings, calendar.waterings)
    val fed = pluralStringResource(R.plurals.plant_care_year_times, calendar.feeds, calendar.feeds)
    val readings = pluralStringResource(R.plurals.plant_care_year_readings, calendar.readings, calendar.readings)
    Column(Modifier.fillMaxWidth().padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.plant_care_year_last_year), Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.plant_care_year_summary, watered, fed, readings),
            style = MaterialTheme.typography.bodyMedium)
        for (month in calendar.months) {
            val name = monthFormat.format(month.start.toJavaLocalDate())
            val key = month.start.toString()
            val marked = remember(month) { month.days.filter { it.mark != CareDayMark.None } }
            val description = pluralStringResource(R.plurals.plant_care_year_month_days, marked.size,
                name, month.start.year, marked.size)
            val expanded = open == key
            val state = stringResource(if (expanded) R.string.week_screen_expanded else R.string.week_screen_collapsed)
            val action = if (marked.isEmpty()) Modifier.semantics { contentDescription = description }
                else Modifier.clickable(role = Role.Button) { open = if (expanded) null else key }
                    .heightIn(min = 48.dp)
                    .semantics { contentDescription = description; stateDescription = state }
            Row(Modifier.fillMaxWidth().then(action), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(name, Modifier.width(labelWidth).clearAndSetSemantics {}, style = labelStyle)
                YearDays(month.days, Modifier.weight(1f).height(12.dp))
            }
            if (expanded) for (day in marked) {
                val kind = when (day.mark) {
                    CareDayMark.Fed -> R.string.plant_care_year_fed_day
                    CareDayMark.Watered -> R.string.plant_care_year_watered_day
                    CareDayMark.Reading -> R.string.plant_care_year_reading_day
                    CareDayMark.None -> continue
                }
                Text(stringResource(R.string.plant_care_year_day_mark, dayFormat.format(day.date.toJavaLocalDate()),
                    stringResource(kind)), Modifier.padding(start = 16.dp), style = MaterialTheme.typography.bodyMedium)
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            YearKey(CareDayMark.Watered, stringResource(R.string.plant_care_year_watered))
            YearKey(CareDayMark.Fed, stringResource(R.string.plant_care_year_fed))
            YearKey(CareDayMark.Reading, stringResource(R.string.plant_care_year_reading))
        }
        Text(stringResource(R.string.plant_care_year_hint), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun YearDays(days: List<CareCalendarDay>, modifier: Modifier) {
    val ink = MaterialTheme.colorScheme.primary
    val empty = MaterialTheme.colorScheme.outlineVariant
    Canvas(modifier) {
        // The same column width in February and in March. A reading has a ring; food is square
        // and watering is round, so the legend and days also work without colour.
        val step = minOf(size.width / 31f, 14.dp.toPx())
        val diameter = minOf(size.height, step * 0.78f)
        for ((i, day) in days.withIndex()) {
            val mark = if (day.future) CareDayMark.None else day.mark
            yearMark(mark, Offset(step * (i + 0.5f), size.height / 2), diameter, ink,
                if (day.future) empty.copy(alpha = 0.35f) else empty)
        }
    }
}

@Composable
private fun YearKey(mark: CareDayMark, label: String) {
    val ink = MaterialTheme.colorScheme.primary
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Canvas(Modifier.size(12.dp)) { yearMark(mark, center, size.minDimension * 0.82f, ink, ink) }
        Text(label, style = MaterialTheme.typography.bodySmall)
    }
}

private fun DrawScope.yearMark(mark: CareDayMark, at: Offset, diameter: Float, ink: Color, empty: Color) {
    if (diameter <= 0f) return
    val r = diameter / 2
    when (mark) {
        CareDayMark.None -> drawCircle(empty, r * 0.55f, at)
        CareDayMark.Reading -> {
            val width = minOf(1.5.dp.toPx(), r * 0.6f)
            drawCircle(ink, r - width / 2, at, style = Stroke(width))
        }
        CareDayMark.Watered -> drawCircle(ink, r, at)
        CareDayMark.Fed -> drawRect(ink, Offset(at.x - r, at.y - r), Size(diameter, diameter))
    }
}

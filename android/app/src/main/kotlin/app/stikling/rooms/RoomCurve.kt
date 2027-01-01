package app.stikling.rooms

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.lights.*
import app.stikling.displayFormats
import app.stikling.readings.RoomTextButton
import app.stikling.settings.LocalUnits
import java.util.Locale
import kotlin.math.hypot
import kotlinx.datetime.LocalDate
import kotlinx.datetime.toJavaLocalDate

/** The chart belongs to this place's About section. Its measurements and the plants' range
 * are from the same local snapshot as the tiles. The units change the labels, not the geometry. */
@Composable
internal fun RoomCurve(
    placeId: String, placeName: String, curves: List<RoomReadingCurve>, edit: ((String) -> Unit)?,
) {
    if (curves.isEmpty()) return
    var choice by rememberSaveable(placeId) { mutableStateOf(RoomMeasure.Light) }
    val chart = curves.find { it.measure == choice } ?: curves.first()
    val lang = stringResource(R.string.today_language)
    val units = LocalUnits.current.copy(danish = lang == "da")
    val formats = displayFormats
    val pattern = stringResource(R.string.week_screen_short_day)
    val spansYears = chart.points.first().reading.day.year != chart.points.last().reading.day.year
    val formatter = remember(formats, lang, pattern, spansYears) {
        val locale = Locale.forLanguageTag(lang)
        if (spansYears) formats.fullDate(locale) else formats.date(pattern, locale)
    }
    fun date(day: LocalDate): String = formatter.format(day.toJavaLocalDate())
    fun value(point: RoomCurvePoint) = requireNotNull(point.reading.values.label(chart.measure, units))
    val first = chart.points.first()
    val last = chart.points.last()
    val firstDay = date(first.reading.day)
    val lastDay = date(last.reading.day)
    val name = stringResource(measureName(chart.measure))
    val description = stringResource(R.string.room_curve_description, name, placeName, chart.points.size,
        firstDay, lastDay, value(last))
    val caption = chart.band?.let { band ->
        fun lux(n: Int) = requireNotNull(RoomReadingValues(n, null, null).label(RoomMeasure.Light, units))
        val range = band.high?.let { "${lux(band.low)} – ${lux(it)}" } ?: "≥ ${lux(band.low)}"
        stringResource(R.string.room_curve_band) + " " + range
    }
    Column(Modifier.fillMaxWidth().padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (curves.size > 1) {
            val switch = stringResource(R.string.room_curve_switch)
            FlowRow(Modifier.fillMaxWidth().selectableGroup().semantics { contentDescription = switch },
                horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (other in curves) {
                    val selected = chart.measure == other.measure
                    Row(Modifier.selectable(selected, role = Role.RadioButton, onClick = { choice = other.measure })
                        .heightIn(min = 48.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected, onClick = null)
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(measureName(other.measure)))
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            // Keep the unit with each value, and let very large text wrap rather than truncate it.
            Column(Modifier.widthIn(max = 100.dp).heightIn(min = 116.dp).padding(end = 4.dp),
                verticalArrangement = if (chart.lowest.value == chart.highest.value) Arrangement.Center else Arrangement.SpaceBetween) {
                Text(value(chart.highest), style = MaterialTheme.typography.labelMedium)
                if (chart.lowest.value != chart.highest.value)
                    Text(value(chart.lowest), style = MaterialTheme.typography.labelMedium)
            }
            CurvePlot(chart, listOfNotNull(description, caption).joinToString(" "), edit,
                Modifier.weight(1f).height(136.dp))
        }
        Row(Modifier.fillMaxWidth()) {
            Text(firstDay, Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
            Text(lastDay, Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.End)
        }
        caption?.let { Hint(it) }
        // Closely spaced points can overlap. The ordered list is reachable by touch, keyboard and TalkBack.
        var showPoints by rememberSaveable(placeId, chart.measure) { mutableStateOf(false) }
        RoomTextButton({ showPoints = true }) { Text(stringResource(R.string.room_curve_points)) }
        if (showPoints) AlertDialog(
            onDismissRequest = { showPoints = false },
            title = { Text(name) },
            text = {
                LazyColumn(Modifier.heightIn(max = 400.dp)) {
                    items(chart.points.size, key = { chart.points[it].reading.id }) { index ->
                        val point = chart.points[index]
                        val label = stringResource(R.string.room_curve_point, value(point), date(point.reading.day))
                        if (edit == null) Text(label, Modifier.padding(vertical = 6.dp))
                        else RoomTextButton({ showPoints = false; edit(point.reading.id) }) { Text(label) }
                    }
                }
            },
            confirmButton = { RoomTextButton({ showPoints = false }) { Text(stringResource(R.string.st_history_close)) } },
        )
    }
}

private fun measureName(measure: RoomMeasure) = when (measure) {
    RoomMeasure.Light -> R.string.r7_readinglight
    RoomMeasure.Temperature -> R.string.r7_readingtemperature
    RoomMeasure.Humidity -> R.string.r7_readinghumidity
}

@Composable
private fun CurvePlot(chart: RoomReadingCurve, description: String, edit: ((String) -> Unit)?, modifier: Modifier) {
    val ink = MaterialTheme.colorScheme.primary
    val band = MaterialTheme.colorScheme.secondaryContainer
    val guides = MaterialTheme.colorScheme.outline
    val surface = MaterialTheme.colorScheme.surface
    val open by rememberUpdatedState(edit)
    val tap = if (edit == null) Modifier else Modifier.pointerInput(chart) {
        detectTapGestures { at ->
            fun distance(p: RoomCurvePoint) = hypot(at.x - size.width * p.x.toFloat(), at.y - size.height * p.y.toFloat())
            chart.points.minByOrNull(::distance)?.takeIf { distance(it) <= 24.dp.toPx() }?.let { open?.invoke(it.reading.id) }
        }
    }
    Canvas(modifier.then(tap).semantics { contentDescription = description; role = Role.Image }) {
        chart.area?.let {
            val top = size.height * it.top.toFloat()
            val bottom = size.height * it.bottom.toFloat()
            drawRect(band, Offset(0f, top), Size(size.width, (bottom - top).coerceAtLeast(0f)))
            // Two edges remain visible without relying on the colour fill alone.
            listOf(top, bottom).forEach { edge ->
                drawLine(guides, Offset(0f, edge), Offset(size.width, edge), 1.dp.toPx())
            }
        }
        drawLine(guides, Offset(0f, size.height - 1f), Offset(size.width, size.height - 1f), 1.dp.toPx())
        fun center(p: RoomCurvePoint) = Offset(size.width * p.x.toFloat(), size.height * p.y.toFloat())
        for (i in 1 until chart.points.size)
            drawLine(ink, center(chart.points[i - 1]), center(chart.points[i]), 2.dp.toPx())
        chart.points.forEachIndexed { index, p ->
            drawCircle(if (index == chart.points.lastIndex) ink else surface, 3.5.dp.toPx(), center(p))
            drawCircle(ink, 3.5.dp.toPx(), center(p), style = Stroke(1.5.dp.toPx()))
        }
    }
}

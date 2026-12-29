package app.stikling.core.measurements

import app.stikling.core.settings.DateStyle
import app.stikling.core.stock.storedDecimal
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlinx.serialization.json.JsonPrimitive
import kotlin.math.abs
import kotlin.math.round

/** Bind these two calls to the current resources. Numbers in 'args' stay integers for Android plurals. */
interface GrowthCurveWords {
    fun text(resource: String, vararg args: Any): String

    /** Use invariant English or Danish month names, not the device's default language. */
    fun date(day: LocalDate, pattern: String): String
}

data class GrowthChartPoint(val x: Double, val y: Double, val latest: Boolean, val label: String, val entryId: String?)
data class GrowthChartMarker(val x: Double, val label: String, val entryId: String?)
data class GrowthAxisLabel(val at: Double, val label: String)
data class GrowthChart(
    val name: String, val latest: String, val description: String, val points: List<GrowthChartPoint>,
    val markers: List<GrowthChartMarker>, val xLabels: List<GrowthAxisLabel>, val yLabels: List<GrowthAxisLabel>,
)
data class GrowthCharts(val charts: List<GrowthChart>, val title: String?, val legend: String?)

private fun rounding(value: String, scale: Int, even: Boolean): String {
    val whole = value.substringBefore('.')
    val frac = value.substringAfter('.', "")
    if (frac.length <= scale) return value
    val kept = (whole + frac.take(scale)).toCharArray()
    val digit = frac[scale]
    val up = digit > '5' || (digit == '5' && (!even || frac.drop(scale + 1).any { it != '0' } ||
        kept.last().digitToInt() % 2 == 1))
    var i = kept.lastIndex
    if (up) {
        while (i >= 0 && kept[i] == '9') { kept[i] = '0'; i-- }
        if (i >= 0) kept[i] = kept[i] + 1
    }
    val digits = (if (up && i < 0) "1" else "") + kept.concatToString()
    return if (scale == 0) digits else (digits.dropLast(scale) + "." + digits.takeLast(scale)).trimEnd('0').trimEnd('.')
}

// The input-box helper deliberately leaves very large or very precise input in cm. A chart must still
// convert it. Decimal division first rounds to 96 bits; the two display roundings come afterwards.
private fun exactInches(cm: String): String {
    val fraction = cm.substringAfter('.', "").length
    var remainder = 0
    val digits = buildString {
        for (c in cm.replace(".", "") + "00" + "0".repeat(32)) {
            remainder = 10 * remainder + c.digitToInt()
            append(remainder / 254)
            remainder %= 254
        }
    }
    val scale = fraction + 32
    val whole = digits.dropLast(scale).trimStart('0').ifEmpty { "0" }
    val quotient = whole + "." + digits.takeLast(scale) + if (remainder != 0) "1" else ""
    val decimal = requireNotNull(storedDecimal(JsonPrimitive(quotient)))
    return rounding(rounding(decimal, 2, true), 1, false)
}

/** The number is never taken from an already localised label. */
internal fun growthNumber(value: String, length: Boolean, inches: Boolean, danish: Boolean): String {
    val unsigned = value.removePrefix("-")
    val magnitude = MeasurementAmount.readStored(JsonPrimitive(unsigned))
    val shown = when {
        !length || !inches -> magnitude.forUnit(true).display
        (magnitude.whole + magnitude.fraction).trimStart('0').length <= 14 && magnitude.fraction.length <= 10 ->
            MeasurementForm.shown(true, magnitude.json, true, false)
        else -> exactInches(unsigned)
    }
    val sign = if (shown != "0" && value.startsWith('-')) "-" else ""
    return sign + if (danish) shown.replace('.', ',') else shown
}

/** LineChart passes binary coordinates back as decimal for its labels. Keep the headline's exact stored value separate. */
private fun coordinateValue(value: Double, fallback: String): String {
    val positive = abs(value)
    if (positive == 0.0) return "0"
    val exponent = ((positive.toBits() ushr 52).toInt() and 2047) - 1022
    if (exponent < -94) return "0"
    if (exponent > 96) return fallback // A damaged record at decimal.MaxValue is still readable.
    var power = 14 - ((exponent * 19728) shr 16)
    var scaled = positive
    if (power >= 0) {
        power = minOf(power, 28)
        scaled *= ("1e" + power).toDouble()
    } else if (power != -1 || scaled >= 1e15) {
        scaled /= ("1e" + -power).toDouble()
    } else power = 0
    if (scaled < 1e14 && power < 28) { scaled *= 10; power++ }
    val digits = round(scaled).toLong().toString()
    val number = if (power <= 0) digits + "0".repeat(-power) else {
        val pad = digits.padStart(power + 1, '0')
        (pad.dropLast(power) + "." + pad.takeLast(power)).trimEnd('0').trimEnd('.')
    }
    return if (value < 0 && number != "0") "-$number" else number
}

private fun GrowthEventKind.label(words: GrowthCurveWords) = words.text(when (this) {
    GrowthEventKind.Repotted -> "plants_care_repotted"
    GrowthEventKind.Moved -> "growth_curve_moved"
    GrowthEventKind.Fed -> "growth_curve_fed"
    GrowthEventKind.Treated -> "problems_treat_kind_treated"
})

internal fun GrowthSeries.name(words: GrowthCurveWords): String = when (kind) {
    MeasureKind.Height -> words.text("measure_height")
    MeasureKind.Width -> words.text("measure_width")
    MeasureKind.Leaves -> words.text("measure_leaves")
    MeasureKind.RootLength -> words.text("measure_root_length")
    null -> ownName.orEmpty()
}

internal fun GrowthCurvePage.dayText(day: LocalDate, words: GrowthCurveWords): String {
    startDay?.daysUntil(day)?.takeIf { it >= 0 }?.let { return words.text("growth_curve_day", it) }
    val pattern = when (dateStyle) {
        DateStyle.DayFirst -> words.text("plant_stats_year_grown_day_format")
        DateStyle.MonthFirst -> "MMM d"
        DateStyle.YearFirst -> "MM-dd"
    }
    return words.date(day, pattern)
}

/** Coordinates are in the web's 300 by 100 view box. Only a marker with an entry id is a button. */
fun GrowthCurvePage.charts(words: GrowthCurveWords): GrowthCharts {
    val charts = series.map { s ->
        val points = s.points.sortedBy { it.day }
        val first = points.first().day
        val last = points.last().day
        val days = first.daysUntil(last)
        fun x(day: LocalDate) = if (days == 0) 150.0 else 10.0 + first.daysUntil(day).toDouble() / days * 280.0
        val max = points.maxBy { it.value.toDouble() }
        val min = points.minBy { it.value.toDouble() }
        val high = max.value.toDouble()
        val low = min.value.toDouble()
        fun y(value: Double) = if (low == high) 50.0 else 10.0 + (high - value) / (high - low) * 80.0
        fun value(v: String): String {
            val number = growthNumber(v, s.isLength, inches, danish)
            return if (!s.isLength) number else number + " " + if (inches) words.text("plant_form_unit_inch") else "cm"
        }
        fun drawnValue(p: GrowthPoint) = value(coordinateValue(p.value.toDouble(), p.value))
        fun day(d: LocalDate) = dayText(d, words)
        val chartPoints = points.mapIndexed { i,p ->
            val target = p.entryId.takeIf { diaryEntries == null || it in diaryEntries }
            GrowthChartPoint(x(p.day), y(p.value.toDouble()), i == points.lastIndex,
                words.text(if (target != null) "growth_curve_point" else "plant_page_dose", drawnValue(p), day(p.day)), target)
        }
        val drawn = events.filter { it.day in first..last }.map { event ->
            event to words.text("plant_page_dose", event.kind.label(words), day(event.day))
        }
        val markerPoints = drawn.groupBy { it.first.day }.map { (d, group) ->
            GrowthChartMarker(x(d), group.joinToString(", ") { it.second }, group.firstNotNullOfOrNull { e -> e.first.entryId?.takeIf { diaryEntries == null || it in diaryEntries } })
        }
        val latest = value(s.latest.value)
        val name = s.name(words)
        val description = words.text("growth_curve_description", name, points.size, day(s.points.first().day), day(s.latest.day), latest) +
            if (drawn.isEmpty()) "" else " " + words.text("growth_curve_markers_description") + " " +
                drawn.joinToString(" ") { it.second + "." }
        GrowthChart(name, latest, description, chartPoints, markerPoints,
            if (first == last) listOf(GrowthAxisLabel(0.0, day(first))) else listOf(GrowthAxisLabel(0.0, day(first)), GrowthAxisLabel(300.0, day(last))),
            if (low == high) listOf(GrowthAxisLabel(50.0, drawnValue(max))) else listOf(GrowthAxisLabel(10.0, drawnValue(max)), GrowthAxisLabel(90.0, drawnValue(min))))
    }
    return GrowthCharts(charts, words.text("growth_curve_title").takeIf { charts.isNotEmpty() },
        if (charts.any { it.markers.isNotEmpty() }) words.text("growth_curve_markers_legend") else null)
}

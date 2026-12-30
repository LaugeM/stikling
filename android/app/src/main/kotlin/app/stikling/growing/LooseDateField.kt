package app.stikling.growing

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.stikling.R
import app.stikling.core.flowering.DatePrecision
import app.stikling.core.flowering.precision
import app.stikling.core.model.LooseDate
import app.stikling.plantform.ChipLabel
import app.stikling.plantform.Chips
import app.stikling.plantform.Dropdown
import app.stikling.plantform.PickField
import app.stikling.plantform.PickSheet
import app.stikling.plants.DayField
import app.stikling.rooms.LinkButton
import app.stikling.rooms.PickChip
import kotlinx.datetime.LocalDate
import kotlinx.datetime.number

/** The way a date is written when this much of it is known. */
private val DatePrecision.length get() = when (this) {
    DatePrecision.Year -> 4
    DatePrecision.Month -> 7
    DatePrecision.Day -> 10
}

/** A date of which only the month or the year can be known. No day to come can be picked. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LooseDateField(label: String, value: String?, today: LocalDate, words: FloweringWords, enabled: Boolean, pick: (String?) -> Unit) {
    var chosen by rememberSaveable { mutableStateOf(DatePrecision.Day) }
    // A month needs both its parts, so the first one picked waits here for the other
    var firstYear by rememberSaveable { mutableStateOf<Int?>(null) }
    var firstMonth by rememberSaveable { mutableStateOf<Int?>(null) }
    val date = value?.let(::LooseDate)
    val precision = date?.precision ?: chosen
    fun set(day: LocalDate?, to: DatePrecision = precision) {
        if (enabled) pick(day?.toString()?.take(to.length))
    }
    // The three dates of a flowering have the same choices, so each stays together for a screen reader
    Column(Modifier.semantics { isTraversalGroup = true }, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ChipLabel(label)
        Chips {
            for ((size, name) in listOf(DatePrecision.Day to R.string.plant_form_when_day, DatePrecision.Month to R.string.plant_form_when_month,
                DatePrecision.Year to R.string.plant_form_when_year)) {
                PickChip(stringResource(name), precision == size, {
                    chosen = size
                    firstYear = null
                    firstMonth = null
                    set(date?.start, size)
                }, enabled)
            }
        }
        val none = stringResource(R.string.plant_form_not_set)
        if (precision == DatePrecision.Day) DayField(label, date?.let { words.days.picked(it.start, today) } ?: none,
            date?.start ?: today, today, today) { set(it) }
        else FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp), maxItemsInEachRow = 2) {
            val byMonth = precision == DatePrecision.Month
            val year = date?.start?.year ?: firstYear.takeIf { byMonth }
            val month = date?.start?.month?.number ?: firstMonth
            fun lastMonth(year: Int?) = if (year == today.year) today.month.number else 12
            fun setMonth(year: Int?, month: Int?) {
                if (!enabled) return
                val both = year != null && month != null
                firstYear = year.takeUnless { both }
                firstMonth = month.takeUnless { both }
                set(if (both) LocalDate(year, minOf(month, lastMonth(year)), 1) else null)
            }
            if (byMonth) Dropdown(stringResource(R.string.plant_form_when_month), month?.toString(),
                listOf(null to none) + (1..lastMonth(year)).map { it.toString() to words.monthName(it) },
                Modifier.weight(1f).widthIn(min = 140.dp)) { picked -> setMonth(year, picked?.toInt()) }
            YearField(year, today, Modifier.weight(1f).widthIn(min = 120.dp)) { picked ->
                if (byMonth) setMonth(picked, month) else set(picked?.let { LocalDate(it, 1, 1) })
            }
        }
        if (value != null) LinkButton(stringResource(R.string.plant_form_clear), { set(null) }, enabled = enabled)
    }
}

@Composable
private fun YearField(year: Int?, today: LocalDate, modifier: Modifier, pick: (Int?) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    val none = stringResource(R.string.plant_form_not_set)
    val label = stringResource(R.string.plant_form_year)
    PickField(label, year?.toString() ?: none, modifier) { open = true }
    if (open) PickSheet(label, none, (today.year downTo 1900).map { it.toString() to it.toString() }, year?.toString(), { open = false }) {
        pick(it?.toInt())
        open = false
    }
}

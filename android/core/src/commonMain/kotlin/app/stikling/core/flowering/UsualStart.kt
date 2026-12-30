package app.stikling.core.flowering

import app.stikling.core.model.DotNetText
import app.stikling.core.model.FloweringMark
import app.stikling.core.model.LooseDate
import app.stikling.core.model.RecordReader
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.webField
import app.stikling.core.today.FloweringPeriod
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.number
import kotlinx.datetime.plus
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** How much of a loose date is known. */
enum class DatePrecision { Year, Month, Day }

val LooseDate.precision get() = when (text.trim().length) {
    4 -> DatePrecision.Year
    7 -> DatePrecision.Month
    else -> DatePrecision.Day
}

/** The last day the date can mean: the end of its month or year when that is all it says. */
val LooseDate.end: LocalDate get() = when (precision) {
    DatePrecision.Year -> LocalDate(start.year, 12, 31)
    DatePrecision.Month -> lastOfMonth(start.year, start.month.number)
    DatePrecision.Day -> start
}

private fun lastOfMonth(year: Int, month: Int) = LocalDate.fromEpochDays(
    LocalDate(year, month, 1).plus(1, DateTimeUnit.MONTH).toEpochDays() - 1)

/** When a plant usually starts flowering: the latest [month] any of its [years] years started in. */
data class UsualStart(val month: Int, val lateThisYear: Boolean, val years: Int) {
    companion object {
        fun of(flowerings: List<FloweringPeriod>, today: LocalDate): UsualStart? {
            // A year alone can't say which month, and a lone done has no start
            val starts = flowerings.filter { it.hasStart && it.start.precision != DatePrecision.Year }.map { it.start.start }
            val years = starts.distinctBy { it.year }.size
            if (years < 2) return null
            val month = starts.maxOf { it.month.number }
            val late = flowerings.none { it.start.start.year == today.year } && today > lastOfMonth(today.year, month)
            return UsualStart(month, late, years)
        }
    }
}

/** What is wrong with a past flowering, in the order the web shows it. */
enum class PastFloweringError {
    InFuture, BudsAfterFlowers, EndBeforeBegin;

    companion object {
        fun of(buds: LooseDate?, flower: LooseDate, until: LooseDate?, today: LocalDate): List<PastFloweringError> = buildList {
            if (listOfNotNull(buds, flower, until).any { it.start > today }) add(InFuture)
            if (buds != null && buds.start > flower.start) add(BudsAfterFlowers)
            if (until != null && until.start < flower.start) add(EndBeforeBegin)
        }
    }
}

private val markFields = listOf("id", "plantId", "stage", "on", "createdAt", "updatedAt", "deletedAt")

/** The mark as the calendar reads it, whatever spelling its fields have. Null when it can't be read. */
fun RecordReader.floweringMark(row: RawRecord): FloweringMark? = try {
    decode(JsonObject(buildMap {
        for (name in markFields) row.data.webField(name)?.let { value ->
            put(name, if (name == "on" && value is JsonPrimitive && value.isString) JsonPrimitive(DotNetText.trim(value.content)) else value)
        }
    }))
} catch (_: IllegalArgumentException) {
    null
}

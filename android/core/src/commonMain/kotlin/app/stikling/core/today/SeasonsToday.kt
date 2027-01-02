package app.stikling.core.today

import app.stikling.core.care.*
import app.stikling.core.model.*
import kotlin.math.*
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlinx.datetime.*

data class DaylightToday(val length: Duration, val weekAgo: Duration) {
    val midnightSun get() = length >= 24.hours
    val polarNight get() = length == Duration.ZERO
    val minutesChange: Int get() {
        val change = (length - weekAgo) / 1.minutes
        return (sign(change) * floor(abs(change) + 0.5)).toInt()
    }
}

object Daylight {
    fun today(day: LocalDate, latitude: Double) = DaylightToday(length(day, latitude), length(day.plusDays(-7), latitude))

    fun length(day: LocalDate, latitude: Double): Duration {
        val phi = latitude.coerceIn(-90.0, 90.0) * PI / 180
        val n = LocalDate(2000, 1, 1).daysUntil(day) + 0.0008
        fun mod(value: Double) = ((value % 360) + 360) % 360
        val m = mod(357.5291 + 0.98560028 * n)
        val radians = m * PI / 180
        val c = 1.9148 * sin(radians) + 0.0200 * sin(2 * radians) + 0.0003 * sin(3 * radians)
        val lambda = mod(m + c + 180 + 102.9372) * PI / 180
        val sinDelta = sin(lambda) * sin(23.4397 * PI / 180)
        val top = sin(-0.833 * PI / 180) - sin(phi) * sinDelta
        val bottom = cos(phi) * sqrt(1 - sinDelta * sinDelta)
        if (bottom < 1e-12) return if (top < 0) 24.hours else Duration.ZERO
        return (2 * acos((top / bottom).coerceIn(-1.0, 1.0)) * 180 / PI / 15).hours
    }
}

data class LightSeason(val start: LocalDate, val end: LocalDate)

object WinterLight {
    /** The key of the put-off for the season, with the year it started in it. */
    fun key(seasonStart: LocalDate) = "winter-light:${seasonStart.year}"

    /** The day the note comes back after being put off: the day after the season ends. */
    fun putOffUntil(season: LightSeason) = season.end.plusDays(1)

    fun seasonOf(day: LocalDate, hemisphere: Hemisphere, latitude: Double?): LightSeason? {
        val year = day.year
        if (latitude != null && latitude != 0.0 && !latitude.isNaN()) {
            val solstice = if (latitude < 0) LocalDate(year, 6, 21)
                else LocalDate(if (day.month.ordinal >= 6) year else year - 1, 12, 21)
            fun short(date: LocalDate) = Daylight.length(date, latitude) < 10.5.hours
            if (short(solstice)) {
                if (!short(day)) return null
                fun edge(step: Int): LocalDate {
                    var date = solstice
                    repeat(200) {
                        val next = date.plusDays(step)
                        if (!short(next)) return date
                        date = next
                    }
                    return date
                }
                return LightSeason(edge(-1), edge(1)).takeIf { day in it.start..it.end }
            }
        }
        val from = if (day.month.ordinal < 2) year - 1 else year
        val season = if (hemisphere == Hemisphere.Southern) LightSeason(LocalDate(year, 4, 15), LocalDate(year, 8, 31))
            else LightSeason(LocalDate(from, 10, 15), LocalDate(from + 1, 3, 1).plusDays(-1))
        return season.takeIf { day in it.start..it.end }
    }

    fun plants(data: TodayData, day: LocalDate, season: LightSeason?, language: String): List<Plant> {
        if (season == null || data.putOffs.isPutOff("winter-light:${season.start.year}", day)) return emptyList()
        return data.activePlants.filter {
            (it.likesLight == LightLevel.BrightIndirect || it.likesLight == LightLevel.DirectSun) &&
                !data.isLit(it) && !data.places.isOutdoors(it.placeId)
        }.sortedBy { it.sortName(language) }
    }
}

/** A day of the year. */
data class FrostDate(val month: Int, val day: Int)

object FrostDates {
    /** The month and day of a stored date like "10-15". Null when there is none, or it can't be read. */
    fun read(stored: String?): FrostDate? = parse(stored)?.let { FrostDate(it.month.number, it.day) }

    /** The date as it is stored, on the last day of the month when it hasn't that many. */
    fun store(month: Int, day: Int): String =
        "${month.toString().padStart(2, '0')}-${day.coerceIn(1, daysIn(month)).toString().padStart(2, '0')}"

    /** How many days the month has at most. */
    fun daysIn(month: Int): Int = LocalDate(2024, month, 1).let { it.daysUntil(it.plus(1, DateTimeUnit.MONTH)) }

    // A leap year, so 29 February can be read
    private fun parse(stored: String?): LocalDate? =
        if (stored?.length != 5) null else runCatching { LocalDate.parse("2024-$stored") }.getOrNull()

    fun firstAround(stored: String?, day: LocalDate) = around(stored, day, 7, 14)
    fun lastAround(stored: String?, day: LocalDate) = around(stored, day, -1, 28)

    /** The key of the put-off for bringing plants in, with the year of the first frost date in it. */
    fun bringInKey(firstFrost: LocalDate) = "bring-in:${firstFrost.year}"

    /** The key of the put-off for putting plants out, with the year of the last frost date in it. */
    fun putOutKey(lastFrost: LocalDate) = "put-out:${lastFrost.year}"

    /** The day after the list of plants to bring in ends, which Not this year hides it until. */
    fun bringInEnds(firstFrost: LocalDate) = firstFrost.plusDays(15)

    /** The day after the list of plants to put out ends, which Not this year hides it until. */
    fun putOutEnds(lastFrost: LocalDate) = lastFrost.plusDays(29)

    private fun around(stored: String?, day: LocalDate, before: Int, after: Int): LocalDate? {
        val date = parse(stored) ?: return null
        return (day.year - 1..day.year + 1).map { date.plus(it - 2024, DateTimeUnit.YEAR) }
            .firstOrNull { day in it.plusDays(-before)..it.plusDays(after) }
    }

    fun bringIn(data: TodayData, day: LocalDate, frost: LocalDate?, language: String): List<Plant> {
        if (frost == null || data.putOffs.isPutOff("bring-in:${frost.year}", day)) return emptyList()
        return data.activePlants.filter { data.places.inFrost(it.placeId) }
            .sortedWith(compareByDescending<Plant> { it.lowestTemperature?.takeIf { temp -> temp > 0 } }
                .thenBy { it.sortName(language) })
    }

    fun putOut(data: TodayData, day: LocalDate, frost: LocalDate?, zone: TimeZone, language: String): List<Plant> {
        if (frost == null || data.putOffs.isPutOff("put-out:${frost.year}", day)) return emptyList()
        val inside = data.activePlants.filter { it.placeId != null && !data.places.inFrost(it.placeId) }
        return FrostHistory(data.places).stoodOutside(inside, data.index, frost, zone).sortedBy { it.sortName(language) }
    }

    private fun Places.inFrost(id: String?) = isOutdoors(id) && !isFrostFree(id)
}

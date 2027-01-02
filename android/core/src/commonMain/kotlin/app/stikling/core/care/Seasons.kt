package app.stikling.core.care

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.TransitionHandler
import kotlinx.datetime.toInstant
import kotlin.math.abs

/**
 * The time of year, as far as watering goes: whether the days are getting shorter, and which
 * part of the year two dates share. Only a guess at the hemisphere is needed, from the time zone.
 */
object Seasons {
    // Zones in the south that don't use summer time, so they can't be told apart by it
    private val southernZones = listOf(
        "Australia/", "Antarctica/", "Pacific/Auckland", "Pacific/Chatham", "Pacific/Fiji",
        "America/Argentina", "America/Buenos_Aires", "America/Sao_Paulo", "America/Santiago",
        "America/Montevideo", "America/Asuncion", "America/Lima", "America/La_Paz",
        "Africa/Johannesburg", "Africa/Maputo", "Africa/Harare", "Africa/Windhoek",
        "Indian/Mauritius", "Indian/Reunion", "Indian/Antananarivo",
    )

    /**
     * Southern when the zone is on summer time in mid January, or is one of the southern zones
     * without summer time. Northern otherwise, which includes the zones near the equator.
     */
    fun hemisphereOf(zone: TimeZone, year: Int): Hemisphere {
        if (southernZones.any { zone.id.startsWith(it) }) return Hemisphere.Southern

        val january = LocalDateTime(year, 1, 15, 12, 0).toInstant(zone, TransitionHandler.USE_OFFSET_BEFORE)
        val july = LocalDateTime(year, 7, 15, 12, 0).toInstant(zone, TransitionHandler.USE_OFFSET_BEFORE)
        return if (zone.offsetAt(january).totalSeconds > zone.offsetAt(july).totalSeconds) {
            Hemisphere.Southern
        } else {
            Hemisphere.Northern
        }
    }

    /**
     * True while the days are getting shorter: from 21 June up to 21 December in the north, and
     * the other half of the year in the south.
     */
    fun daysShortening(day: LocalDate, hemisphere: Hemisphere): Boolean {
        val north = day >= LocalDate(day.year, 6, 21) && day < LocalDate(day.year, 12, 21)
        return if (hemisphere == Hemisphere.Northern) north else !north
    }

    /**
     * True in the half of the year with more daylight: from 21 March up to 21 September in the
     * north, and the other half of the year in the south.
     */
    fun inBrighterHalf(day: LocalDate, hemisphere: Hemisphere): Boolean {
        val north = day >= LocalDate(day.year, 3, 21) && day < LocalDate(day.year, 9, 21)
        return if (hemisphere == Hemisphere.Northern) north else !north
    }

    /** True when two dates fall within some days of each other in the year, wrapping round new year. */
    fun sameTimeOfYear(a: LocalDate, b: LocalDate, withinDays: Int = 30): Boolean {
        val apart = abs(a.dayOfYear - b.dayOfYear)
        return minOf(apart, 365 - apart) <= withinDays
    }
}

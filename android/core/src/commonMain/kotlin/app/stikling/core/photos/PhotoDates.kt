package app.stikling.core.photos

import app.stikling.core.model.DotNetText
import app.stikling.core.today.PlantLogMoment
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.atTime
import kotlinx.datetime.TransitionHandler
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime

/** Where a photo's date came from. Anything but the camera is a guess. */
enum class PhotoDateSource { Camera, FileName, File }

/** When a photo was taken rather than added, as the web's `PhotoDates` and `Clock`. */
object PhotoDates {
    /**
     * The date the camera saved in the photo, then a date in the file name, then the file's own date. A date in the
     * future means a wrong clock, so it is passed over. [cameraDate] is the EXIF text, like "2023:05:14 10:22:31".
     */
    fun pick(
        cameraDate: String?, fileName: String?, fileDate: Instant, now: Instant, zone: TimeZone,
    ): Pair<PlantLogMoment, PhotoDateSource> {
        fromCamera(cameraDate)?.let { momentAt(it, zone) }?.takeIf { it.instant <= now }
            ?.let { return it to PhotoDateSource.Camera }
        fromFileName(fileName)?.let { (day, time) ->
            if (time == null) momentOn(day, now, zone) else momentAt(day.atTime(time), zone)
        }?.takeIf { it.instant <= now }?.let { return it to PhotoDateSource.FileName }
        return PlantLogMoment(minOf(fileDate, now)) to PhotoDateSource.File
    }

    /** Today means now. An earlier day has no time, so noon lands it on the right day. */
    fun momentOn(day: LocalDate, now: Instant, zone: TimeZone): PlantLogMoment =
        if (day == now.toLocalDateTime(zone).date) PlantLogMoment(now, zone.offsetAt(now)) else momentAt(day.atTime(12, 0), zone)

    // The offset .NET gives a local time: winter time for the hour that comes twice and for the one that is skipped.
    private fun momentAt(local: LocalDateTime, zone: TimeZone): PlantLogMoment {
        val first = local.toInstant(zone, TransitionHandler.USE_OFFSET_BEFORE)
        val second = local.toInstant(zone.offsetAt(first + 1.hours))
        val at = if (second.toLocalDateTime(zone) == local) second else first
        return PlantLogMoment(at, UtcOffset(seconds = (local.toInstant(UtcOffset.ZERO) - at).inWholeSeconds.toInt()))
    }

    private fun fromCamera(text: String?): LocalDateTime? {
        val parts = CAMERA.matchEntire(DotNetText.trim(text ?: return null))?.groupValues ?: return null
        val day = date(parts[1], parts[3], parts[4]) ?: return null
        return time(parts[5], parts[6], parts[7])?.let { day.atTime(it) }
    }

    private fun fromFileName(name: String?): Pair<LocalDate, LocalTime?>? {
        for (match in IN_NAME.findAll(name ?: return null)) {
            val parts = match.groupValues
            val day = date(parts[1], parts[3], parts[4]) ?: continue
            return day to if (parts[5].isEmpty()) null else time(parts[5], parts[6], parts[7])
        }
        return null
    }

    private fun date(year: String, month: String, day: String): LocalDate? = try {
        if (year.toInt() == 0) null else LocalDate(year.toInt(), month.toInt(), day.toInt())
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun time(hour: String, minute: String, second: String): LocalTime? = try {
        LocalTime(hour.toInt(), minute.toInt(), second.toInt())
    } catch (_: IllegalArgumentException) {
        null
    }

    private val CAMERA = Regex("([0-9]{4})([:-])([0-9]{2})\\2([0-9]{2}) ([0-9]{2}):([0-9]{2}):([0-9]{2})")

    // A year from 2000 on, then month and day with the same separator or none. A time may follow. Without one the date
    // can't run on into more digits, so a long number that starts with 20 isn't read as a date.
    private val IN_NAME = Regex(
        "(?<![0-9])(20[0-9]{2})([-_.]?)([0-9]{2})\\2([0-9]{2})" +
            "(?:(?:[-_\\sT]|\\sat\\s)([0-9]{2})[-_.:]?([0-9]{2})[-_.:]?([0-9]{2})|(?![0-9]))",
    )
}

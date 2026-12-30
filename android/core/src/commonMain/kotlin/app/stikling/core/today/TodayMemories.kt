package app.stikling.core.today

import app.stikling.core.care.SubjectType
import app.stikling.core.model.LooseDate
import app.stikling.core.model.Photo
import app.stikling.core.model.Plant
import app.stikling.core.care.plusDays
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.Month
import kotlinx.datetime.TimeZone
import kotlinx.datetime.daysUntil
import kotlinx.datetime.minus
import kotlinx.datetime.plus

/** The web clamps a timestamp at the minimum stored day when applying a negative offset. */
fun Photo.memoryDay(zone: TimeZone): LocalDate = takenAt.day(zone)

data class PhotoMemory(val plant: Plant, val old: Photo, val newest: Photo, val months: Int)
data class PlantAnniversary(val plant: Plant, val years: Int, val first: LocalDate) {
    val key get() = PutOffs.anniversary(plant.id, first.year)
    /** First day back, exclusive of the seven visible days. */
    val backOn get() = first.plusDays(7)
}

/** The calendar rules behind the quiet part of Today. None of these is a reminder or changes the badge. */
object TodayMemories {
    fun pick(plants: List<Plant>, photos: List<Photo>, today: LocalDate, zone: TimeZone, language: String): PhotoMemory? {
        val byPlant = photos.filter { !it.isDeleted && !it.isReference && it.subjectType == SubjectType.Plant }
            .groupBy { it.subjectId }
        // AddYears/AddMonths count back from today, clamping to the last day of a shorter month.
        val halfYear = today.minus(6, DateTimeUnit.MONTH)
        val candidates = plants.asSequence().filter { !it.isDeleted && it.inCollection }.mapNotNull { plant ->
            val own = byPlant[plant.id] ?: return@mapNotNull null
            val newest = own.maxBy { it.takenAt }
            val last = newest.memoryDay(zone)
            val best = own.mapNotNull matching@{ photo ->
                val day = photo.memoryDay(zone)
                if (photo.id == newest.id || day.daysUntil(last) < 30) return@matching null
                val years = today.year - day.year
                val months = when {
                    years >= 1 && today.minus(years, DateTimeUnit.YEAR) == day -> years * 12
                    day == halfYear -> 6
                    else -> return@matching null
                }
                PhotoMemory(plant, photo, newest, months)
            }.minWithOrNull(compareByDescending<PhotoMemory> { it.months }.thenBy { it.old.takenAt })
            best?.let { it to own.size }
        }
        return candidates.minWithOrNull(compareByDescending<Pair<PhotoMemory, Int>> { it.first.months }
            .thenByDescending { it.second }.thenBy { it.first.plant.sortName(language) }.thenBy { it.first.plant.id })?.first
    }

    fun anniversaries(plants: List<Plant>, day: LocalDate, putOffs: PutOffs, language: String): List<PlantAnniversary> =
        plants.asSequence().filter { !it.isDeleted && it.inCollection }.mapNotNull { plant ->
            val acquired = plant.acquiredOn ?: return@mapNotNull null
            if (acquired.text.trim().length == 4) return@mapNotNull null
            // A December window can still be open in January. Month precision starts on the first.
            listOf(day.year, day.year - 1).firstNotNullOfOrNull { year ->
                val years = year - acquired.start.year
                if (years < 1) return@firstNotNullOfOrNull null
                val first = acquired.start.plus(years, DateTimeUnit.YEAR)
                PlantAnniversary(plant, years, first).takeIf { day >= first && day < it.backOn && !putOffs.isPutOff(it.key, day) }
            }
        }.sortedWith(compareByDescending<PlantAnniversary> { it.years }.thenBy { it.plant.sortName(language) }.thenBy { it.plant.id }).toList()

    /** Home's promotion is the previous year through January 15, never the incomplete January deck. */
    fun season(day: LocalDate, hiddenFor: Int?): Int? = when {
        day.month == Month.DECEMBER -> day.year
        day.month == Month.JANUARY && day.day <= 15 -> day.year - 1
        else -> null
    }?.takeUnless { it == hiddenFor }
}

/** PhotoDayCount.PlantAge. A month without a day doesn't imply a day-accurate age. */
data class MemoryAge(val days: Int? = null, val months: Int = 0)
fun photoAge(acquired: LooseDate?, taken: LocalDate): MemoryAge? {
    if (acquired == null || acquired.text.trim().length == 4 || taken < acquired.start) return null
    val start = acquired.start
    val months = (taken.year - start.year) * 12 + taken.month.ordinal - start.month.ordinal - (if (taken.day < start.day) 1 else 0)
    return when {
        months > 0 -> MemoryAge(months = months)
        acquired.text.trim().length == 10 -> MemoryAge(days = start.daysUntil(taken))
        else -> null
    }
}

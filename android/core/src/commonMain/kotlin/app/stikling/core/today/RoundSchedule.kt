package app.stikling.core.today

import app.stikling.core.care.*
import app.stikling.core.model.*
import kotlinx.datetime.*

class PutOffs(saved: List<PutOff> = emptyList(), private val loadedOn: LocalDate = MIN_DAY) {
    private val ended = saved.filterNot { it.isDeleted }.groupBy { it.key }.mapValues { (_, rows) -> rows.maxOf { it.until } }
    fun endedOn(key: String) = ended[key]
    fun isPutOff(key: String, today: LocalDate) = ended[key]?.let { it > loadedOn && it > today } == true

    companion object {
        const val PHOTO_ROUND = "photos"
        const val DAILY_ROUND = "round"
        fun stocktake(day: LocalDate) = "stocktake:${day.toString().take(7)}"
        fun check(id: String) = "check:$id"
        fun flag(id: String, attention: Attention) = "attention:$id:${attention.since}"
        fun problem(id: String, since: LocalDate) = "problem:$id:$since"
        fun quarantine(id: String, since: LocalDate) = "quarantine:$id:$since"
        fun transition(id: String, lastNews: LocalDate) = "transition:$id:$lastNews"
        fun rest(id: String, start: LocalDate) = "rest:$id:$start"
        fun pollen(id: String, floweringStart: LocalDate) = "pollen:$id:$floweringStart"
        fun planStep(id: String, step: String, round: Int = 1) =
            if (round <= 1) "step:$id:$step" else "step:$id:$step:$round"
        fun planDone(id: String) = "plandone:$id"
        fun resolve(id: String) = "resolve:$id"
        fun water(id: String, last: LocalDate?) = "water:$id:${last ?: ""}"
        fun interval(id: String, plant: String, last: LocalDate?) = "interval:$id:$plant:${last ?: ""}"
        fun backList(day: LocalDate) = "back:$day"
        fun round(id: String) = "round:$id"
    }
}

object RoundSchedule {
    fun isRoundDay(days: List<Weekday>?, day: LocalDate) = Weekday.entries[day.dayOfWeek.ordinal] in days.orEmpty()
    fun next(days: List<Weekday>?, day: LocalDate) = onOrAfter(days, day.plusDays(1))

    fun onOrAfter(days: List<Weekday>?, day: LocalDate): LocalDate? =
        if (days.isNullOrEmpty()) null else (0..6).map { day.plusDays(it) }.firstOrNull { isRoundDay(days, it) }

    fun longestGap(days: List<Weekday>?): Int {
        val sorted = days.orEmpty().map { it.ordinal }.distinct().sorted()
        if (sorted.isEmpty()) return 0
        return (sorted + (7 + sorted.first())).zipWithNext { a, b -> b - a }.max()
    }

    fun showOn(days: List<Weekday>?, due: LocalDate, earliest: LocalDate, usualDays: Int? = null): LocalDate {
        if (days.isNullOrEmpty() || (usualDays != null && usualDays < longestGap(days))) return due
        if (earliest > due) return onOrAfter(days, earliest) ?: due
        val halfway = earliest.plusDays(earliest.daysUntil(due) / 2)
        return (0..6).map { due.plusDays(-it) }.firstOrNull { it >= halfway && isRoundDay(days, it) } ?: due
    }
}

data class DailyRoundSuggestion(val room: Place, val plants: Int, val propagations: Int)

object DailyRound {
    fun suggest(data: TodayData, day: LocalDate, zone: TimeZone, language: String = "en"): DailyRoundSuggestion? {
        val days = data.settings.roundDays
        if (data.putOffs.isPutOff(PutOffs.DAILY_ROUND, day) ||
            (!days.isNullOrEmpty() && !RoundSchedule.isRoundDay(days, day))
        ) return null
        val last = mutableMapOf<String, LocalDate>()
        fun seen(room: String?, date: LocalDate) {
            if (room != null && date < day && date > (last[room] ?: MIN_DAY)) last[room] = date
        }
        val rooms = data.activePlants.associate { it.id to data.places.roomOf(it.placeId)?.id }
        data.careLogs.filterNot { it.isDeleted }.forEach { seen(rooms[it.plantId], it.occurredOn) }
        for (subject in data.subjects) {
            val moment = data.lastActivity[subject.id] ?: continue
            seen(data.places.roomOf(subject.placeId)?.id, moment.day(zone))
        }
        val plants = rooms.values.groupingBy { it }.eachCount()
        val cuttings = data.activeCuttings.groupingBy { data.places.roomOf(it.placeId)?.id }.eachCount()
        return data.places.currentRooms.filter {
            (it.id in plants || it.id in cuttings) && !data.putOffs.isPutOff(PutOffs.round(it.id), day)
        }.minWithOrNull(compareBy({ last[it.id] ?: MIN_DAY }, { it.name.sortName(language) }))?.let {
            DailyRoundSuggestion(it, plants[it.id] ?: 0, cuttings[it.id] ?: 0)
        }
    }

    fun dueIn(roomId: String, due: List<WateringDue>, places: Places) =
        due.count { it.dueNow && places.roomOf(it.plant.placeId)?.id == roomId }
}

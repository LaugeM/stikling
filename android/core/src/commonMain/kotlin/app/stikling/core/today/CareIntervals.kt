package app.stikling.core.today

import app.stikling.core.care.*
import app.stikling.core.model.*
import kotlinx.datetime.*

data class IntervalItem(
    val interval: CareInterval, val plant: Plant, val last: LocalDate?, val due: LocalDate,
    val showOn: LocalDate, val feedId: String?, val label: String,
) {
    val key get() = PutOffs.interval(interval.id, plant.id, last)
}

data class IntervalGroup(
    val kind: CareKind, val ownKindId: String?, val feedId: String?, val label: String,
    val interval: CareInterval, val items: List<IntervalItem>,
) {
    val earliestDue = items.minOf { it.due }
}

object CareIntervals {
    private val labels = mapOf(
        CareKind.Fertilised to "LabelFertilise", CareKind.Flushed to "LabelFlush",
        CareKind.Repotted to "LabelRepot", CareKind.Pruned to "LabelPrune", CareKind.Rotated to "LabelRotate",
        CareKind.LeavesCleaned to "LabelCleanLeaves", CareKind.Harvested to "LabelHarvest",
    )

    private fun effective(stored: CareInterval, own: OwnCareKind?): CareInterval? {
        if (stored.isDeleted) return null
        val interval = if (stored.ownKindId == null) {
            if (stored.kind !in labels) return null
            stored
        } else {
            if (own == null) return null
            val kind = own.countsAs ?: CareKind.Rotated
            if (kind != CareKind.Fertilised && kind != CareKind.Rotated) return null
            stored.copy(kind = kind, feedId = stored.feedId.takeIf { kind == CareKind.Fertilised })
        }
        with(interval) {
            if (feedId != null && kind != CareKind.Fertilised || every < 1) return null
            if (fromMonth != null || toMonth != null) {
                if (fromMonth !in 1..12 || toMonth !in 1..12) return null
            }
            if (onlySemiHydro && scope != CareScope.Everywhere || scope == CareScope.Room && placeId == null ||
                scope == CareScope.Tag && tag.isNullOrBlank() || scope == CareScope.PickedPlants && plantIds.isEmpty()
            ) return null
        }
        return interval
    }

    private fun clean(tag: String) = tag.split(' ').map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" ")

    private fun CareInterval.covers(plant: Plant, places: Places) = when (scope) {
        CareScope.Everywhere -> !onlySemiHydro || plant.medium == GrowingMedium.Leca || plant.medium == GrowingMedium.Pon
        CareScope.Room -> places.isIn(plant.placeId, placeId)
        CareScope.Tag -> plant.tags.any { clean(it).equals(clean(tag.orEmpty()), true) }
        CareScope.PickedPlants -> plant.id in plantIds
    }

    private fun CareInterval.matches(log: CareLog) = when {
        log.isDeleted || log.ownKindId == "3271b0ba-716f-4e1d-9872-565911c5d149" -> false
        ownKindId != null -> log.ownKindId == ownKindId
        else -> log.kind == kind && (kind == CareKind.Fertilised || log.ownKindId == null)
    }

    private fun CareInterval.next(start: LocalDate): LocalDate {
        val date = start.plus(every, when (unit) {
            IntervalUnit.Days -> DateTimeUnit.DAY
            IntervalUnit.Weeks -> DateTimeUnit.WEEK
            IntervalUnit.Months -> DateTimeUnit.MONTH
            IntervalUnit.Years -> DateTimeUnit.YEAR
        })
        val from = fromMonth ?: return date
        val to = toMonth ?: return date
        val m = date.month.ordinal + 1
        val inSeason = if (from <= to) m in from..to else m >= from || m <= to
        return if (inSeason) date else LocalDate(if (m < from) date.year else date.year + 1, from, 1)
    }

    fun plan(data: TodayData, zone: TimeZone, language: String): List<IntervalItem> {
        if (data.careIntervals.isEmpty()) return emptyList()
        val kinds = data.ownCareKinds.filterNot { it.isDeleted }.associateBy { it.id }
        val feeds = data.feeds.filterNot { it.isDeleted }.associateBy { it.id }
        val plants = data.activePlants.sortedBy { it.sortName(language) }
        val items = mutableListOf<IntervalItem>()
        for (stored in data.careIntervals) {
            val own = kinds[stored.ownKindId]
            val interval = effective(stored, own) ?: continue
            val feed = feeds[interval.feedId]
            val what = own?.name?.trim()?.ifEmpty { null }
                ?: TodayStrings.format(language, labels[interval.kind] ?: "LabelCare")
            val label = feed?.name?.trim()?.takeIf { it.isNotEmpty() }?.let {
                TodayStrings.format(language, "LabelWithFeed", what, it)
            } ?: what
            for (plant in plants) {
                if (plant.isDormant && interval.kind == CareKind.Fertilised || !interval.covers(plant, data.places)) continue
                val last = data.index.careLogsByPlant[plant.id].orEmpty().filter { interval.matches(it) }.maxOfOrNull { it.occurredOn }
                val start = last ?: maxOf(interval.startsOn, plant.acquiredOn?.start ?: plant.createdAt.day(zone))
                val due = interval.next(start)
                val ended = data.putOffs.endedOn(PutOffs.interval(interval.id, plant.id, last))
                val earliest = maxOf(last?.plusDays(1) ?: start, ended ?: MIN_DAY)
                val show = RoundSchedule.showOn(data.settings.roundDays, due, earliest)
                items.add(IntervalItem(interval, plant, last, due, show, feed?.id, label))
            }
        }
        return items.groupBy { Triple(it.plant.id, it.interval.kind, it.interval.ownKindId) }.values.map {
            it.minWith(compareBy({ item -> item.due }, { item -> item.interval.createdAt }, { item -> item.interval.id }))
        }
    }

    fun group(items: List<IntervalItem>, language: String): List<IntervalGroup> =
        items.groupBy { Triple(it.interval.kind, it.interval.ownKindId, it.feedId) }.map { (key, group) ->
            val ordered = group.sortedBy { it.plant.sortName(language) }
            val first = ordered.minBy { it.due }
            IntervalGroup(key.first, key.second, key.third, first.label, first.interval, ordered)
        }.sortedWith(compareBy({ it.earliestDue }, { it.label.sortName(language) }))
}

data class WeekDay(val day: LocalDate, val water: List<WateringDue>, val care: List<IntervalGroup>, val away: Boolean) {
    val count get() = water.size + care.sumOf { it.items.size }
}

object WeekAhead {
    fun forDay(data: TodayData, today: LocalDate, zone: TimeZone, language: String = "en"): List<WeekDay> {
        val water = if (data.settings.wateringReminder) WateringRound(data, today, zone).due(language, 7) else emptyList()
        val care = CareIntervals.plan(data, zone, language)
        val last = today.plusDays(7)
        fun afterAway(date: LocalDate): LocalDate {
            var day = maxOf(today, date)
            while (day <= last && AwayTime.isOn(data.stretches, day)) day = day.plusDays(1)
            return day
        }
        val waterOn = water.groupBy { afterAway(it.showOn) }
        val careOn = care.groupBy {
            val end = if (data.putOffs.isPutOff(it.key, today)) data.putOffs.endedOn(it.key) else null
            afterAway(maxOf(it.showOn, end ?: today))
        }
        return (0..7).mapNotNull {
            val day = today.plusDays(it)
            WeekDay(day, waterOn[day].orEmpty(), CareIntervals.group(careOn[day].orEmpty(), language),
                AwayTime.isOn(data.stretches, day)).takeIf { it.away || it.count > 0 }
        }
    }
}

package app.stikling.core.today

import app.stikling.core.care.*
import app.stikling.core.model.*
import kotlinx.datetime.*

enum class BackReason { Pest, InWater, PastPace, Flagged }

data class BackRow(
    val subject: Subject, val name: String, val reason: BackReason,
    val pest: Pest? = null, val caseStart: LocalDate? = null, val daysSinceLogged: Int? = null,
    val usualDays: Int? = null, val daysSince: Int? = null, val flagReason: String? = null, val flagSince: LocalDate? = null,
)

object BackList {
    fun of(data: TodayData, backDay: LocalDate, day: LocalDate, zone: TimeZone, language: String): List<BackRow> {
        val entries = data.backTimelines[backDay].orEmpty().filterNot { it.isDeleted }
        val logs = data.careLogs.filterNot { it.isDeleted }
        val seen = entries.filter { it.event == TimelineEvent.LookedOver && it.occurredAt.day(zone) >= backDay }
            .map { it.subjectId }.toMutableSet()
        logs.filter {
            (it.kind == CareKind.Watered || it.kind == CareKind.ToppedUp) && it.occurredOn >= backDay
        }.mapTo(seen) { it.plantId }
        val cases = data.pestCases.filter { !it.isDeleted && it.isOpen && it.scope != PestScope.Everywhere }
            .sortedBy { it.startedOn }
        val pests = data.activePlants.mapNotNull { p ->
            val case = cases.firstOrNull { PestService.covers(it, p, data.places) } ?: return@mapNotNull null
            BackRow(p, p.displayName(language), BackReason.Pest, case.pest, case.startedOn)
        }.sortedWith(compareBy({ it.caseStart }, { it.name.sortName(language) }))

        val bySubject = entries.groupBy { it.subjectId }
        val water = data.activeCuttings.filter { it.medium == GrowingMedium.Water }.map { p ->
            val last = listOfNotNull(
                p.startedOn, bySubject[p.id]?.maxOf { it.occurredAt.day(zone) },
                data.index.careLogsByPlant[p.id]?.filterNot { it.isDeleted }?.maxOfOrNull { it.occurredOn },
            ).max()
            BackRow(p, p.displayName(language, true), BackReason.InWater, daysSinceLogged = maxOf(0, last.daysUntil(day)))
        }.sortedWith(compareByDescending<BackRow> { it.daysSinceLogged }.thenBy { it.subject.sortName(language) })

        val round = WateringRound(data.copy(plantChanges = entries, careLogs = logs), day, zone)
        val late = data.activePlants.mapNotNull { plant ->
            val guess = round.guessFor(plant)
            val since = guess.daysSince ?: return@mapNotNull null
            val usual = guess.usualDays ?: return@mapNotNull null
            if (guess.mode == WateringMode.Learning || since <= usual) return@mapNotNull null
            BackRow(plant, plant.displayName(language), BackReason.PastPace, usualDays = usual, daysSince = since)
        }.sortedWith(compareByDescending<BackRow> { (it.daysSince!! - it.usualDays!!).toDouble() / it.usualDays }
            .thenBy { it.name.sortName(language) })

        val flagged = TodayBoard.needsAttention(data, day, language).map {
            BackRow(it.subject, it.name, BackReason.Flagged, flagReason = it.attention.reason, flagSince = it.attention.since)
        }.sortedWith(compareBy({ it.flagSince }, { it.name.sortName(language) }))
        val rows = (pests + water + late + flagged).filter { seen.add(it.subject.id) }
        val length = data.settings.backListLength ?: 5
        return if (length <= 0) rows else rows.take(length)
    }
}

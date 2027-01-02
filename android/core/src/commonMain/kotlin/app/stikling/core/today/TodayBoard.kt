package app.stikling.core.today

import app.stikling.core.care.*
import app.stikling.core.model.*
import kotlin.time.Instant
import kotlinx.datetime.*

/** A recent entry and its actual subject; a plant and a propagation may use the same id. */
data class RecentEntry(val entry: TimelineEntry, val subject: Subject)

data class PropagationCheck(val propagation: Propagation, val lastSeen: LocalDate, val daysSince: Int, val showOn: LocalDate)
data class AttentionItem(val subject: Subject, val name: String, val attention: Attention, val from: LooseDate?)
data class MonthResult(val pottedUp: Int, val total: Int)
data class LookAgain(val problem: Problem, val plant: Plant, val since: LocalDate)
data class WaterChangeDue(val propagation: Propagation, val lastChanged: LocalDate?, val daysSince: Int)
data class PhotoDue(val subject: Subject, val name: String, val location: String?, val lastPhoto: LocalDate?)
enum class GoodMonthKind { Cuttings, Repotting, Pruning, Dividing }
data class GoodMonthCount(val kind: GoodMonthKind, val plants: Int)

object TodayBoard {
    fun finishedThisMonth(propagations: List<Propagation>, day: LocalDate): MonthResult? {
        val finished = propagations.filter {
            !it.isDeleted && it.finishedOn?.year == day.year && it.finishedOn.month == day.month
        }
        val potted = finished.sumOf { it.pottedUpCount }
        val total = potted + finished.sumOf { it.failedCount }
        return if (total == 0) null else MonthResult(potted, total)
    }

    fun candidates(data: TodayData, day: LocalDate, zone: TimeZone, afterDays: Int = 7) =
        data.activeCuttings.filterNot { it.isDormant }.map { p ->
            val last = listOfNotNull(
                p.startedOn, data.latest[p.id]?.occurredAt?.day(zone), data.propagationCareDays[p.id],
            ).max()
            val earliest = maxOf(last.plusDays(1), data.putOffs.endedOn(PutOffs.check(p.id)) ?: MIN_DAY)
            val showOn = RoundSchedule.showOn(data.settings.roundDays, last.plusDays(afterDays), earliest)
            PropagationCheck(p, last, last.daysUntil(day), showOn)
        }

    fun needsAttention(data: TodayData, day: LocalDate, language: String = "en") =
        data.subjects.mapNotNull { subject ->
            val flag = subject.attention ?: return@mapNotNull null
            val from = subject.attentionLater?.takeIf { it.flagSince == flag.since }?.from
            if (from != null && from.start > day) return@mapNotNull null
            AttentionItem(subject, subject.displayName(language, list = true), flag, from)
        }.sortedWith(compareBy({ maxOf(it.attention.since, it.from?.start ?: MIN_DAY) }, { it.name.sortName(language) }))

    fun quarantineUp(data: TodayData, day: LocalDate, language: String = "en") =
        data.activePlants.filter { it.quarantineEnds?.let { end -> end <= day } == true }
            .sortedWith(compareBy({ it.quarantineEnds }, { it.sortName(language) }))

    fun transitionQuiet(data: TodayData, day: LocalDate, language: String = "en") =
        data.activePlants.filter {
            it.inTransition && it.transitionLastNews!!.plusDays((it.transitionCheckWeeks ?: 6) * 7) <= day
        }.sortedWith(compareBy({ it.transitionLastNews }, { it.sortName(language) }))

    fun latelySince(day: LocalDate, zone: TimeZone) = day.plusDays(-30).atStartOfDayIn(zone)

    fun recentActivity(
        entries: List<TimelineEntry>, subjectIds: Set<String>, since: Instant, count: Int = 8,
        referencePhotoIds: Set<String> = emptySet(),
    ) = entries.recent(since, count, referencePhotoIds) { it.subjectId in subjectIds }

    /** Lately on Today. An orphan of any other kind cannot use up one of the eight places. */
    fun lately(data: TodayData, day: LocalDate, zone: TimeZone): List<RecentEntry> {
        val plants = data.plants.asSequence().filterNot { it.isDeleted }.associateBy { it.id }
        val cuttings = data.propagations.asSequence().filterNot { it.isDeleted }.associateBy { it.id }
        fun subject(entry: TimelineEntry): Subject? = when (entry.subjectType) {
            SubjectType.Plant -> plants[entry.subjectId]
            SubjectType.Propagation -> cuttings[entry.subjectId]
            else -> null
        }
        return data.entries.recent(latelySince(day, zone), 8, data.referencePhotoIds) { subject(it) != null }
            .map { RecentEntry(it, checkNotNull(subject(it))) }
    }

    private fun List<TimelineEntry>.recent(
        since: Instant, count: Int, referencePhotoIds: Set<String>, present: (TimelineEntry) -> Boolean,
    ) = asSequence().filter {
        !it.isDeleted && it.occurredAt >= since && present(it) &&
            it.event != TimelineEvent.LookedOver && it.event != TimelineEvent.MovedHouse &&
            !(it.photoIds.isNotEmpty() && it.photoIds.all(referencePhotoIds::contains) && it.text.isNullOrBlank())
    }.sortedWith(newestFirst).take(count.coerceAtLeast(0)).toList()

    fun daysSinceBackup(lastBackup: LocalDate?, day: LocalDate) = lastBackup?.daysUntil(day)?.coerceAtLeast(0)
}

/**
 * The day of the newest word on a problem, and the day it asked for another look. Opened again, the problem counts
 * from then, so updates from before it closed lose to it.
 */
private fun newestLook(problem: Problem, updates: List<ProblemUpdate>): Pair<LocalDate, LocalDate?> {
    var on = problem.reopenedOn ?: problem.startedOn
    var at = if (problem.reopenedOn != null) problem.reopenedAt ?: problem.createdAt else problem.createdAt
    var again = problem.lookAgainOn
    for (update in updates.filterNot { it.isDeleted }) {
        if (update.occurredOn > on || (update.occurredOn == on && update.createdAt >= at)) {
            on = update.occurredOn
            at = update.createdAt
            again = update.lookAgainOn
        }
    }
    return on to again
}

/** The choices for "Look again", in days from the day of the problem or update. */
val lookAgainChoices = listOf(3, 7, 14)

/** The choice closest to the gap that is planned now, so the next update starts on the same one. */
fun lookAgainGap(problem: Problem, updates: List<ProblemUpdate>): Int? {
    if (problem.closedOn != null) return null
    val (on, again) = newestLook(problem, updates)
    return again?.let { day -> lookAgainChoices.minBy { kotlin.math.abs(it - on.daysUntil(day)) } }
}

/**
 * The day [problem] asked to look again, when that day has come by [day]. Null when it asked for no look again, or
 * when the day is still ahead. [updates] are the problem's updates that are not deleted.
 */
fun lookAgainDueOn(problem: Problem, updates: List<ProblemUpdate>, day: LocalDate): LocalDate? =
    newestLook(problem, updates).second?.takeIf { it <= day }

internal fun lookAgainDue(data: TodayData, day: LocalDate): List<LookAgain> {
    val plants = data.activePlants.associateBy { it.id }
    val updates = data.problemUpdates.filterNot { it.isDeleted }.groupBy { it.problemId }
    return data.problems.filter { !it.isDeleted && it.closedOn == null }.mapNotNull { problem ->
        val plant = plants[problem.subjectId] ?: return@mapNotNull null
        lookAgainDueOn(problem, updates[problem.id].orEmpty(), day)?.let { LookAgain(problem, plant, it) }
    }.sortedBy { it.since }
}

object WaterChangeReminders {
    fun due(data: TodayData, day: LocalDate, language: String): List<WaterChangeDue> {
        val changes = data.propagationCareLogs.filter { !it.isDeleted && it.kind == PropagationCareKind.ChangedWater }
            .groupBy { it.propagationId }
        return data.activeCuttings.mapNotNull { p ->
            val every = p.waterChangeDays ?: return@mapNotNull null
            if (p.isDormant || (p.medium != GrowingMedium.Water && p.medium != GrowingMedium.CormRiser)) return@mapNotNull null
            val last = changes[p.id]?.maxOf { it.occurredOn }
            val since = (last ?: p.startedOn).daysUntil(day)
            if (since >= every) WaterChangeDue(p, last, since) else null
        }.sortedWith(compareByDescending<WaterChangeDue> { it.daysSince - it.propagation.waterChangeDays!! }
            .thenBy { it.propagation.sortName(language) })
    }
}

object PhotoRound {
    fun due(data: TodayData, day: LocalDate, zone: TimeZone, language: String) =
        data.subjects.filterNot { it.isDormant }.mapNotNull { subject ->
            val last = data.newestPhotos[subject.id]?.takenAt?.day(zone)
            if (last != null && last >= LocalDate(day.year, day.month, 1)) return@mapNotNull null
            PhotoDue(subject, subject.displayName(language, list = true), data.places.nameOf(subject.placeId), last)
        }.sortedWith(compareBy({ it.location.isNullOrBlank() }, { it.location?.sortName(language) }, { it.name.sortName(language) }))
}

object StocktakeRules {
    fun remainingForSeason(data: TodayData, day: LocalDate): Int {
        val from = day.plusDays(-30)
        val checked = data.stocktakeEntries.filter { !it.isDeleted && it.answer != null && it.on in from..day }
            .map { it.plantId }.toSet()
        return data.activePlants.count { it.id !in checked }
    }
}

object GoodMonths {
    fun inMonth(month: Int, data: TodayData) = GoodMonthKind.entries.mapNotNull { kind ->
        val count = data.activePlants.count { month in it.goodMonths?.get(kind.name).orEmpty() }
        if (count > 0) GoodMonthCount(kind, count) else null
    }
}

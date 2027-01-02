package app.stikling.core.today

import app.stikling.core.care.*
import app.stikling.core.model.*
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant
import kotlinx.datetime.*

data class NextRoundCount(val day: LocalDate, val count: Int)
data class DuePestGroup(val heading: String, val cases: List<PestCaseView>)
data class RestDue(val plant: Plant, val windowStart: LocalDate)

/**
 * All sections before display filtering, which [shown] does on an easy day. The same snapshot can be used for
 * several days.
 */
class TodaySections private constructor(
    private val data: TodayData, val day: LocalDate, private val zone: TimeZone, private val now: Instant,
    val language: String, private val seasonFactors: MutableMap<Int, Double?>,
    /** Built as [easyDayOnly], with what can wait left out. */
    private val cut: Boolean,
) {
    companion object {
        fun forDay(
            data: TodayData, day: LocalDate, zone: TimeZone, now: Instant = day.atStartOfDayIn(zone),
            language: String = "en", seasonFactors: MutableMap<Int, Double?> = mutableMapOf(),
        ) = TodaySections(data, day, zone, now, language, seasonFactors, cut = false)
    }

    /** The sections as Today shows them: cut down to [easyDayOnly] on an easy day. */
    fun shown() = if (isEasyDay) easyDayOnly() else this

    /**
     * What Today shows on an easy day: only what is worse for waiting, which is pest treatments due,
     * plants flagged Needs attention and water to change on a cutting. The away and quiet block and the
     * list on the day back stay as they are. Everything else is left out and not counted.
     */
    fun easyDayOnly() = TodaySections(data, day, zone, now, language, seasonFactors, cut = true)

    private inline fun <T> unlessCut(left: T, value: () -> T): T = if (cut) left else value()

    private val settings = data.settings
    private val rounds = settings.roundDays
    private val hemisphere = Seasons.hemisphereOf(zone, day.year)
    private val putOffs = data.putOffs
    private fun shown(key: String) = !putOffs.isPutOff(key, day)

    val awayNow = AwayTime.current(data.stretches, day)
    val away = awayNow != null
    val isEasyDay = cut || settings.easyDay == day
    val backDay = AwayTime.backDay(data.stretches, day)
    val backRows = backDay?.let { BackList.of(data, it, day, zone, language) }.orEmpty()
    val holding = backDay != null && backRows.isNotEmpty() && shown(PutOffs.backList(backDay))
    val roundSuggestion = unlessCut(null) {
        if (settings.dailyRound) DailyRound.suggest(data, day, zone, language) else null
    }

    private val pests = PestService.describe(data, day, language)
    private val due = pests.filter { it.isDue }.sortedBy { it.daysUntilDue }
    val dueTreatments = due.filterNot { it.isCheck }
    val dueChecks = unlessCut(emptyList()) {
        due.filter { it.isCheck && !(it.readyToResolve && shown(PutOffs.resolve(it.case.id))) }
    }
    val duePests get() = listOf(
        DuePestGroup(TodayStrings.format(language, "TreatmentDue"), dueTreatments),
        DuePestGroup(TodayStrings.format(language, "CheckForPests"), dueChecks),
    ).filter { it.cases.isNotEmpty() }
    val readyNow = unlessCut(emptyList()) {
        pests.filter { it.readyToResolve && shown(PutOffs.resolve(it.case.id)) }.sortedByDescending { it.cleanDays }
    }
    val planDoneNow = unlessCut(emptyList()) {
        pests.filter { it.planDone && shown(PutOffs.planDone(it.case.id)) }.sortedBy { it.planDoneOn }
    }

    val flaggedNow = TodayBoard.needsAttention(data, day, language).filter { shown(PutOffs.flag(it.subject.id, it.attention)) }
    // A plant and a cutting can have the same legacy id. Keep public reminder keys stable for
    // ordinary rows and give colliding rows distinct list/handoff tokens, without changing wire keys.
    private val sharedFlagIds by lazy { flaggedNow.groupingBy { it.subject.id }.eachCount().filterValues { it > 1 }.keys }
    fun flagRowId(item: AttentionItem): String = if (item.subject.id !in sharedFlagIds) item.subject.id
        else (if (item.subject is Plant) "plant:" else "propagation:") + item.subject.id
    val lookAgainNow = unlessCut(emptyList()) {
        lookAgainDue(data, day).filter { shown(PutOffs.problem(it.problem.id, it.since)) }
    }
    val quarantineNow = unlessCut(emptyList()) {
        TodayBoard.quarantineUp(data, day, language)
            .filter { shown(PutOffs.quarantine(it.id, it.quarantinedSince!!)) }
    }
    val transitionNow = unlessCut(emptyList()) {
        TodayBoard.transitionQuiet(data, day, language)
            .filter { shown(PutOffs.transition(it.id, it.transitionLastNews!!)) }
    }
    val restNow = unlessCut(emptyList()) {
        data.activePlants.mapNotNull { plant ->
            if (plant.isDormant || plant.growingSeason == null) return@mapNotNull null
            val subject = plant.care()
            val periods = DormantPeriods.of(subject, data.index.plantChangesBySubject[plant.id].orEmpty(), zone)
            val start = RestSeason.windowStart(subject, periods, hemisphere, day) ?: return@mapNotNull null
            if (periods.starts.any { it >= start } || !shown(PutOffs.rest(plant.id, start))) null
            else RestDue(plant, start)
        }.sortedBy { it.plant.sortName(language) }
    }
    val winterLightSeason = unlessCut(null) { WinterLight.seasonOf(day, hemisphere, settings.latitude) }
    val winterLightNow = unlessCut(emptyList()) { WinterLight.plants(data, day, winterLightSeason, language) }
    val firstFrost = FrostDates.firstAround(settings.firstFrost, day)
    val lastFrost = FrostDates.lastAround(settings.lastFrost, day)
    val bringInNow = unlessCut(emptyList()) { FrostDates.bringIn(data, day, firstFrost, language) }
    val putOutNow = unlessCut(emptyList()) { FrostDates.putOut(data, day, lastFrost, zone, language) }
    val daylight = unlessCut(null) { settings.latitude?.let { Daylight.today(day, it) } }
    val outerPot = unlessCut(OuterPotReminders()) {
        OuterPotReminders.find(data, shifted(now, day, zone), zone, language)
    }

    val wateringOn = settings.wateringReminder
    /** Done watering rows must never bring back a section Today has deliberately put away. */
    val allowsWaterReplies = wateringOn && !away && !holding && !isEasyDay
    val wateringDue = unlessCut(emptyList()) {
        if (wateringOn) WateringRound(data, day, zone, seasonFactors).due(language) else emptyList()
    }
    val waterNow = wateringDue.filter { it.dueNow }
    val waterComing = wateringDue.filter { !it.dueNow && !it.gathered }
    val careItems = unlessCut(emptyList()) { CareIntervals.plan(data, zone, language) }
    private val visibleCare = careItems.filter { shown(it.key) }
    val careNow = CareIntervals.group(visibleCare.filter { it.showOn <= day }, language)
    val careComing = CareIntervals.group(visibleCare.filter { it.showOn > day && it.due <= day.plusDays(2) }, language)
    val ordersArriving = unlessCut(emptyList()) {
        if (away) emptyList() else data.orders.filter {
            it.isOnTheWay && it.order.expectedOn != null && it.order.expectedOn <= day
        }.sortedWith(compareBy({ it.order.expectedOn }, { it.order.createdAt })).map {
            OrderArriving(it.order.id, it.sellerName, it.order.expectedOn!!, it.order.expectedOn == day)
        }
    }

    private val candidates = unlessCut(emptyList()) { TodayBoard.candidates(data, day, zone) }
    val checks = candidates.filter { it.showOn <= day }.sortedWith(
        compareByDescending<PropagationCheck> { it.daysSince }.thenBy { it.propagation.sortName(language) },
    )
    val checksNow = checks.filter { check ->
        shown(PutOffs.check(check.propagation.id)) && flaggedNow.none { it.subject.id == check.propagation.id }
    }
    val waterChanges = WaterChangeReminders.due(data, day, language)
    val photosDue = unlessCut(emptyList()) {
        if (settings.photoReminder) PhotoRound.due(data, day, zone, language) else emptyList()
    }
    val photoRoundShows = photosDue.isNotEmpty() && shown(PutOffs.PHOTO_ROUND)
    val stocktakeTotal = unlessCut(0) { data.activePlants.size }
    val stocktakeRemaining = unlessCut(0) { StocktakeRules.remainingForSeason(data, day) }
    val stocktakeShows = settings.stocktakeReminder && day.month.ordinal in listOf(2, 8) &&
        stocktakeRemaining > 0 && shown(PutOffs.stocktake(day))
    val goodMonthsNow = unlessCut(emptyList()) {
        if (settings.goodMonthsLine && day.day == 1) GoodMonths.inMonth(day.month.ordinal + 1, data) else emptyList()
    }

    val nextRound: NextRoundCount?
    val careNextRound: NextRoundCount?
    val nextRoundChecks: NextRoundCount?

    init {
        val next = RoundSchedule.next(rounds, day)?.takeUnless { RoundSchedule.isRoundDay(rounds, day) }
        val care = visibleCare.filter { it.showOn == next }.map { it.plant.id }.toSet()
        val water = wateringDue.filter { it.gathered && !it.dueNow && it.showOn == next }.map { it.plant.id }.toSet()
        val count = candidates.count { it.showOn == next && shown(PutOffs.check(it.propagation.id)) }
        nextRound = if (next != null && water.isNotEmpty()) NextRoundCount(next, (water + care).size) else null
        careNextRound = if (next != null && water.isEmpty() && care.isNotEmpty()) NextRoundCount(next, care.size) else null
        nextRoundChecks = if (next != null && count > 0) NextRoundCount(next, count) else null
    }

    val dueCount: Int = if (away) 0 else {
        val regular = if (holding) backRows.size else
            checksNow.size + waterNow.size + careNow.sumOf { it.items.size } + waterChanges.size
        val cards = listOf(
            winterLightNow.isNotEmpty(), bringInNow.isNotEmpty(), putOutNow.isNotEmpty(),
            roundSuggestion != null, photoRoundShows, !holding && stocktakeShows,
        ).count { it }
        dueTreatments.size + dueChecks.size + readyNow.size + planDoneNow.size + flaggedNow.size +
            lookAgainNow.size + quarantineNow.size + transitionNow.size + restNow.size + regular + cards
    }
}

// DayClock keeps wall time when projecting a later day. In an overlap .NET uses the later instant.
internal fun shifted(now: Instant, day: LocalDate, zone: TimeZone): Instant {
    val local = now.toLocalDateTime(zone)
    if (local.date == day) return now
    val wall = LocalDateTime(day, local.time)
    val first = wall.toInstant(zone, TransitionHandler.USE_OFFSET_BEFORE)
    val laterOffset = zone.offsetAt(first + 1.days)
    val later = wall.toInstant(laterOffset)
    return if (later > first && later.toLocalDateTime(zone) == wall) later else first
}

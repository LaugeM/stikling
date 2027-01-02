package app.stikling.core.today

import app.stikling.core.care.RestSeason
import app.stikling.core.care.plusDays
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus

/** A typed, dated target. Rebuild under the pull lock before writing: an action never answers a newer reminder. */
data class Later(val key: String, val skip: Skip? = null)
data class Skip(val kind: SkipKind, val key: String, val until: LocalDate)
enum class SkipKind { Today, Month, Season, Flowering, Year, Winter }

data class TodayButtonTargets(
    val day: LocalDate,
    val later: Map<String, Later>,
    val pots: Map<String, String>, // plant id -> the exact watering log that started its timer
    val changeWater: Map<String, LocalDate?>, // propagation id -> last change shown
    val water: Map<String, WaterOffer> = emptyMap(),
    val completions: Map<String, List<ReminderAction>> = emptyMap(),
) {
    companion object {
        val days = listOf(1, 3, 7) // PutOffs.Days

        /**
         * The row a whole season section answers for. Bringing in, putting out and winter light each put off every
         * plant in the list at once, so their put-off belongs to the section instead of to one plant.
         */
        const val SeasonRow = "all"

        fun of(data: TodayData, s: TodaySections): TodayButtonTargets {
            val day = s.day
            if (s.away) return TodayButtonTargets(day, emptyMap(), emptyMap(), emptyMap())
            val nextMonth = LocalDate(day.year, day.month, 1).plus(1, DateTimeUnit.MONTH)
            val later = buildMap {
                fun row(section: String, id: String, key: String, skip: Skip? = null) {
                    put("$section:$id", Later(key, skip))
                }
                s.roundSuggestion?.let {
                    row("round", it.room.id, PutOffs.round(it.room.id), Skip(SkipKind.Today, PutOffs.DAILY_ROUND, day.plusDays(1)))
                }
                s.readyNow.forEach { row("ready", it.case.id, PutOffs.resolve(it.case.id)) }
                s.planDoneNow.forEach { row("planDone", it.case.id, PutOffs.planDone(it.case.id)) }
                s.flaggedNow.forEach { row("attention", s.flagRowId(it), PutOffs.flag(it.subject.id, it.attention)) }
                s.lookAgainNow.forEach { row("lookAgain", it.problem.id, PutOffs.problem(it.problem.id, it.since)) }
                s.quarantineNow.forEach { row("quarantine", it.id, PutOffs.quarantine(it.id, checkNotNull(it.quarantinedSince))) }
                s.transitionNow.forEach { row("semiHydro", it.id, PutOffs.transition(it.id, checkNotNull(it.transitionLastNews))) }
                s.restNow.forEach {
                    val key = PutOffs.rest(it.plant.id, it.windowStart)
                    row("dormant", it.plant.id, key, Skip(SkipKind.Year, key, it.windowStart.plusDays(RestSeason.WINDOW_DAYS)))
                }
                if (!s.isEasyDay && !s.holding) {
                    PollenMatches.forDay(data, day, s.language).forEach {
                        row("flowers", it.plant.id, it.putOffKey, Skip(SkipKind.Flowering, it.putOffKey, day.plus(1, DateTimeUnit.YEAR)))
                    }
                    s.checksNow.forEach { row("worthALook", it.propagation.id, PutOffs.check(it.propagation.id)) }
                    if (s.stocktakeShows) {
                        val key = PutOffs.stocktake(day)
                        row("stocktake", "stocktake", key, Skip(SkipKind.Season, key, nextMonth))
                    }
                }
                if (!s.holding) {
                    (s.waterNow + s.waterComing).forEach {
                        row("water", it.plant.id, PutOffs.water(it.plant.id, it.guess.lastWatered))
                    }
                    (s.careNow + s.careComing).flatMap { it.items }.forEach {
                        row("care", "${it.interval.id}:${it.plant.id}", it.key)
                    }
                }
                if (s.photoRoundShows) row("photoRound", "photoRound", PutOffs.PHOTO_ROUND,
                    Skip(SkipKind.Month, PutOffs.PHOTO_ROUND, nextMonth))
                // One put-off for the whole season list, as on the web: the key belongs to the frost or the season, not a plant.
                s.firstFrost?.let { frost ->
                    val key = FrostDates.bringInKey(frost)
                    if (s.bringInNow.isNotEmpty()) row("bringIn", SeasonRow, key, Skip(SkipKind.Year, key, FrostDates.bringInEnds(frost)))
                }
                s.lastFrost?.let { frost ->
                    val key = FrostDates.putOutKey(frost)
                    if (s.putOutNow.isNotEmpty()) row("putOut", SeasonRow, key, Skip(SkipKind.Year, key, FrostDates.putOutEnds(frost)))
                }
                s.winterLightSeason?.let { season ->
                    val key = WinterLight.key(season.start)
                    if (s.winterLightNow.isNotEmpty()) {
                        row("winterLight", SeasonRow, key, Skip(SkipKind.Winter, key, WinterLight.putOffUntil(season)))
                    }
                }
            }
            return TodayButtonTargets(day, later, s.outerPot.due.associate { it.plant.id to it.careLogId },
                if (s.holding) emptyMap() else s.waterChanges.associate { it.propagation.id to it.lastChanged },
                if (!s.allowsWaterReplies) emptyMap() else (s.waterNow + s.waterComing).associate { it.plant.id to waterOffer(it, data) },
                reminderActions(s))
        }
    }
}

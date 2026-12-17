package app.stikling.core.today

import app.stikling.core.care.*
import app.stikling.core.model.*
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.datetime.*

data class WateringDue(
    val plant: Plant, val guess: WateringGuess, val dueNow: Boolean, val showOn: LocalDate, val gathered: Boolean,
)

object WateringForms {
    fun of(plant: Plant, pots: Map<String, Pot>): WateringForm = when {
        plant.medium == GrowingMedium.Water -> WateringForm.InWater
        plant.medium in listOf(GrowingMedium.Leca, GrowingMedium.Pon, GrowingMedium.CormRiser) ||
            plant.waterInOuterPot || pots[plant.innerPotId]?.selfWatering != null ||
            pots[plant.outerPotId]?.selfWatering != null -> WateringForm.Reservoir
        else -> WateringForm.TopWatered
    }

    fun doneKind(form: WateringForm) = if (form == WateringForm.TopWatered) CareKind.Watered else CareKind.ToppedUp
}

class WateringRound(
    private val data: TodayData, private val day: LocalDate, private val zone: TimeZone,
    private val seasonFactors: MutableMap<Int, Double?> = mutableMapOf(),
) {
    private val hemisphere = Seasons.hemisphereOf(zone, day.year)
    private fun logs(p: Plant) = data.index.careLogsByPlant[p.id].orEmpty()
    private fun changes(p: Plant) = data.index.plantChangesBySubject[p.id].orEmpty()

    private val factor by lazy {
        val month = day.month.ordinal + 1
        if (month !in seasonFactors) {
            val samples = data.activePlants.filterNot(data::isLit).map { plant ->
                val subject = plant.care()
                val periods = DormantPeriods.of(subject, changes(plant), zone)
                subject to WateringGuess.gaps(subject, logs(plant), periods, false, data.stretches)
            }
            seasonFactors[month] = WateringSeasonFactor.forMonth(samples, month)
        }
        seasonFactors[month]
    }

    fun guessFor(plant: Plant) = WateringGuess.of(
        plant.care(), logs(plant), changes(plant), WateringForms.of(plant, data.potsById), data.isLit(plant),
        hemisphere, day, factor, data.stretches, zone,
    )

    fun due(language: String = "en", lookAheadDays: Int? = null): List<WateringDue> {
        val rounds = data.settings.roundDays
        val next = RoundSchedule.next(rounds, day)
        val gap = RoundSchedule.longestGap(rounds)
        val result = mutableListOf<WateringDue>()
        for (plant in data.activePlants) {
            if (!plant.wateringReminder) continue
            val guess = guessFor(plant)
            val check = guess.checkOn ?: continue
            if (guess.mode == WateringMode.Learning) continue
            val key = PutOffs.water(plant.id, guess.lastWatered)
            val deferred = data.putOffs.isPutOff(key, day)
            if (lookAheadDays == null && deferred) continue
            val gathered = !rounds.isNullOrEmpty() && (guess.usualDays == null || guess.usualDays >= gap)
            var showOn = check
            if (!rounds.isNullOrEmpty()) {
                val reading = logs(plant).filter { !it.isDeleted && it.kind == CareKind.MoistureReading }
                    .maxOfOrNull { it.occurredOn }
                val earliest = listOfNotNull(
                    MIN_DAY, guess.lastWatered?.plusDays(1), reading?.plusDays(1), data.putOffs.endedOn(key),
                ).max()
                showOn = RoundSchedule.showOn(rounds, check, earliest, guess.usualDays)
            }
            if (lookAheadDays != null) {
                if (deferred) showOn = maxOf(showOn, data.putOffs.endedOn(key)!!)
                if (showOn > day.plusDays(lookAheadDays)) continue
            } else if (showOn > day && (if (gathered) showOn > next!! else check > day.plusDays(2))) continue
            result.add(WateringDue(plant, guess, showOn <= day, showOn, gathered))
        }
        return result.sortedWith(compareBy({ it.showOn }, { it.guess.checkOn }, { it.plant.sortName(language) }))
    }
}

object WateringAnswers {
    /** A meter reading feeds the guess directly. Other answers defer the current reminder. */
    fun notYet(plant: Plant, guess: WateringGuess, reading: Int?, day: LocalDate): Pair<String, LocalDate>? {
        if (reading != null && guess.mode == WateringMode.Meter) return null
        return PutOffs.water(plant.id, guess.lastWatered) to day.plusDays(WateringGuess.stillWetWait(guess.usualDays ?: 1))
    }
}

data class OuterPotDue(val plant: Plant, val careLogId: String)
data class OuterPotReminders(val due: List<OuterPotDue> = emptyList(), val nextDueAt: Instant? = null) {
    companion object {
        fun find(data: TodayData, now: Instant, zone: TimeZone, language: String = "en"): OuterPotReminders {
            val wait = data.settings.emptyOuterPotMinutes ?: 60
            if (wait <= 0) return OuterPotReminders()
            val today = now.day(zone)
            val latest = data.careLogs.filter {
                !it.isDeleted && it.kind == CareKind.Watered && it.ownKindId == null && it.createdAt.day(zone) == it.occurredOn
            }.groupBy { it.plantId }.mapValues { (_, logs) -> logs.maxBy { it.createdAt } }
            val due = mutableListOf<OuterPotDue>()
            var next: Instant? = null
            for (plant in data.activePlants.sortedBy { it.sortName(language) }) {
                if (plant.outerPotId == null || plant.waterInOuterPot) continue
                val log = latest[plant.id] ?: continue
                if (log.outerPotEmptiedAt != null) continue
                val at = log.createdAt + wait.minutes
                if (log.occurredOn != today && at.day(zone) != today) continue
                if (at <= now) due.add(OuterPotDue(plant, log.id))
                else if (next == null || at < next) next = at
            }
            return OuterPotReminders(due, next)
        }
    }
}

package app.stikling.core.problems

import app.stikling.core.care.CareKind
import app.stikling.core.care.CareLog
import app.stikling.core.care.DormantPeriods
import app.stikling.core.care.MoistureReading
import app.stikling.core.care.RestSeason
import app.stikling.core.care.Seasons
import app.stikling.core.care.SubjectType
import app.stikling.core.care.TimelineEntry
import app.stikling.core.care.TimelineKind
import app.stikling.core.care.WateringForm
import app.stikling.core.care.WateringGuess
import app.stikling.core.care.WateringMode
import app.stikling.core.model.DotNetEnum
import app.stikling.core.model.LightLevel
import app.stikling.core.model.Plant
import app.stikling.core.plantform.HumidityName
import app.stikling.core.plantform.WaterNeedName
import app.stikling.core.storage.webField
import app.stikling.core.today.PestService
import app.stikling.core.today.TodayData
import app.stikling.core.today.WateringRound
import app.stikling.core.today.day
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.daysUntil
import kotlinx.datetime.plus
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** What a stored plant says about where it stands and what it likes, as far as only this check and its form use it. */
internal class PlantNeeds(val stands: LightLevel?, val dryOut: Boolean, val highHumidity: Boolean) {
    companion object {
        fun of(row: JsonObject) = PlantNeeds(
            row.choice("light", LightLevel.entries),
            row.choice("likesWater", WaterNeedName.entries) == WaterNeedName.DryOut,
            row.choice("likesHumidity", HumidityName.entries) == HumidityName.High,
        )

        private fun <T : Enum<T>> JsonObject.choice(field: String, values: List<T>): T? =
            (webField(field) as? JsonPrimitive)?.contentOrNull?.let { DotNetEnum.parse(it, values, ignoreCase = true) }
    }
}

/** What the app knows about a plant for the symptom check. `SymptomCheckService` in the web app's Core. It only reads. */
internal object SymptomGathering {
    fun of(plant: Plant, needs: PlantNeeds, data: TodayData, today: LocalDate, zone: TimeZone): SymptomContext {
        val hemisphere = Seasons.hemisphereOf(zone, today.year)
        val own = data.index.careLogsByPlant[plant.id].orEmpty().filterNot { it.isDeleted }
        val changes = data.index.plantChangesBySubject[plant.id].orEmpty()
        // The guess is worked out the way Today does it, so the plant's page and this agree
        val guess = WateringRound(data, today, zone).guessFor(plant)
        val since = guess.daysSince
        val usual = guess.usualDays

        val fedDays = own.filter { it.kind == CareKind.Fertilised }.map { it.occurredOn.daysUntil(today) }.distinct()
            .filter { it in 0 until SymptomScoring.FEEDING_WINDOW_DAYS }
        val resting = plant.dormantSince != null ||
            RestSeason.windowStart(plant.care(), DormantPeriods.of(plant.care(), changes, zone), hemisphere, today) != null
        val darkerHalf = !Seasons.inBrighterHalf(today, hemisphere)

        val facts = SymptomFacts(
            changes = recentChanges(plant, own, changes, today, zone),
            light = light(plant, needs),
            likesDryOut = needs.dryOut,
            likesHighHumidity = needs.highHumidity,
            meter = freshMeter(plant, own, guess.lastWatered, today),
            dryAt = plant.waterAt ?: SymptomScoring.METER_DRY_TO,
            wateredRecently = since != null && since <= SymptomScoring.WATERED_RECENTLY_DAYS,
            longerThanUsual = guess.mode != WateringMode.Learning && usual != null && since != null && since > usual,
            fedLastMonth = fedDays.any { it <= SymptomScoring.FED_LAST_MONTH_DAYS },
            // Not fed says nothing while it rests, so it isn't offered then
            feedingsLast3Months = fedDays.size.takeUnless { it == 0 && resting },
            notRepottedInTwoYears = notRepottedLongAgo(plant, own, today),
            openPestCase = data.pestCases.any { !it.isDeleted && it.isOpen && PestService.covers(it, plant, data.places) },
            resting = resting,
            waterCulture = guess.form != WateringForm.TopWatered,
            darkerHalf = darkerHalf,
            heatingHalf = darkerHalf,
        )
        val filling = facts.meter?.takeIf { it.daysAgo <= SymptomScoring.METER_FILLS_SOIL_DAYS }
        return SymptomContext(
            facts, lines(plant, facts, guess, today), filling?.let { SymptomCheck.soilFromMeter(it.value, facts.dryAt) }, filling?.on,
        )
    }

    private fun light(plant: Plant, needs: PlantNeeds): LightFit? {
        val stands = needs.stands ?: return null
        val likes = plant.likesLight ?: return null
        return if (stands < likes) LightFit.Darker else if (stands > likes) LightFit.Brighter else null
    }

    /** `RecentChanges.Of`: the newest arrival, repot and move of the last four weeks, oldest first. */
    private fun recentChanges(
        plant: Plant, own: List<CareLog>, timeline: List<TimelineEntry>, today: LocalDate, zone: TimeZone,
    ): List<PlantChange> {
        // Only a date known to the day counts as an arrival
        val arrived = plant.acquiredOn?.takeIf { it.text.trim().length == DAY_LENGTH }?.start
        val repotted = own.filter { it.kind == CareKind.Repotted }.maxOfOrNull { it.occurredOn }
        val moved = if (plant.placeId == null) null else timeline.filter { entry ->
            !entry.isDeleted && entry.kind == TimelineKind.Change && entry.subjectType == SubjectType.Plant &&
                entry.text.orEmpty().split('\n').map { it.trim() }.any { it.startsWith("Moved to ") || it.startsWith("Moved from ") }
        }.maxOfOrNull { it.occurredAt.day(zone) }
        return listOfNotNull(
            arrived?.let { PlantChange(PlantChangeKind.Arrived, it) }, repotted?.let { PlantChange(PlantChangeKind.Repotted, it) },
            moved?.let { PlantChange(PlantChangeKind.Moved, it) },
        ).filter { it.day.daysUntil(today) in 0..SymptomScoring.RECENT_CHANGE_DAYS }.sortedBy { it.day }
    }

    /** The newest reading, when it is recent and no watering came after it, since it then says nothing about the soil now. */
    private fun freshMeter(plant: Plant, own: List<CareLog>, lastWatered: LocalDate?, today: LocalDate): MoistureReading? {
        val newest = own.filter {
            it.kind == CareKind.MoistureReading && it.moisture != null && it.occurredOn <= today &&
                (plant.wateringSince == null || it.occurredOn >= plant.wateringSince)
        }.sortedWith(compareByDescending<CareLog> { it.occurredOn }.thenByDescending { it.createdAt }).firstOrNull() ?: return null
        val daysAgo = newest.occurredOn.daysUntil(today)
        if (daysAgo > SymptomScoring.METER_FRESH_DAYS || (lastWatered != null && newest.occurredOn <= lastWatered)) return null
        return MoistureReading(newest.moisture!!, newest.occurredOn, daysAgo)
    }

    /** The last repot, or the day it was got when it was never repotted here. Never knowing either counts as long ago. */
    private fun notRepottedLongAgo(plant: Plant, own: List<CareLog>, today: LocalDate): Boolean {
        val last = own.filter { it.kind == CareKind.Repotted }.maxOfOrNull { it.occurredOn } ?: plant.acquiredOn?.start
        return last == null || last.plus(DatePeriod(years = SymptomScoring.NOT_REPOTTED_YEARS)) < today
    }

    private fun lines(plant: Plant, facts: SymptomFacts, guess: WateringGuess, today: LocalDate) = buildList {
        fun plain(vararg kinds: SymptomFactKind) = kinds.filter(facts::has).forEach { add(SymptomFactLine(it)) }

        for (change in facts.changes) add(SymptomFactLine(change.kind.fact, listOf(change.day.daysUntil(today))))
        plain(SymptomFactKind.DarkerThanItLikes, SymptomFactKind.BrighterThanItLikes)
        facts.meter?.let { add(SymptomFactLine(SymptomFactKind.MeterReading, listOf(it.value, it.daysAgo))) }
        val since = guess.daysSince
        val usual = guess.usualDays
        if (facts.wateredRecently && since != null) add(SymptomFactLine(SymptomFactKind.WateredRecently, listOf(since)))
        if (facts.longerThanUsual && since != null && usual != null) {
            add(SymptomFactLine(SymptomFactKind.LongerThanUsual, listOf(since, usual)))
        }
        plain(SymptomFactKind.LikesDryOut, SymptomFactKind.LikesHumidity, SymptomFactKind.FedLastMonth)
        if (facts.has(SymptomFactKind.FedOften)) {
            add(SymptomFactLine(SymptomFactKind.FedOften, listOfNotNull(facts.feedingsLast3Months)))
        }
        plain(SymptomFactKind.NotFed, SymptomFactKind.NotRepotted, SymptomFactKind.PestCase)
        if (facts.resting) add(SymptomFactLine(SymptomFactKind.Resting, dormant = plant.dormantSince != null))
        plain(SymptomFactKind.WaterCulture, SymptomFactKind.DarkerHalf, SymptomFactKind.HeatingHalf)
    }

    // "2026-12-17"
    private const val DAY_LENGTH = 10
}

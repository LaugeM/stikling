package app.stikling.core.problems

import app.stikling.core.care.MoistureReading
import kotlinx.datetime.LocalDate

/** One thing the app knows about a plant that the symptom check can use. Each can be unticked, and nothing of it is stored. */
enum class SymptomFactKind {
    Arrived, Repotted, Moved, DarkerThanItLikes, BrighterThanItLikes, LikesDryOut, LikesHumidity, MeterReading,
    WateredRecently, LongerThanUsual, FedLastMonth, FedOften, NotFed, NotRepotted, PestCase, Resting, WaterCulture,
    DarkerHalf, HeatingHalf,
}

/** Whether a plant stands darker or brighter than it likes. `LightFit` on the web also has one for when it fits. */
enum class LightFit { Darker, Brighter }

enum class PlantChangeKind(val fact: SymptomFactKind) {
    Arrived(SymptomFactKind.Arrived), Repotted(SymptomFactKind.Repotted), Moved(SymptomFactKind.Moved),
}

/** Something that happened to a plant lately, and the local day it happened on. `RecentChange` on the web. */
data class PlantChange(val kind: PlantChangeKind, val day: LocalDate)

/** What the app knows about a plant, as far as the symptom check goes. Only what is true is set. */
data class SymptomFacts(
    /** Arrival, repot and move in the last 4 weeks, oldest first. */
    val changes: List<PlantChange> = emptyList(),
    /** Null when it fits, or when either side isn't set. */
    val light: LightFit? = null,
    val likesDryOut: Boolean = false,
    val likesHighHumidity: Boolean = false,
    /** The newest reading since the plant was last watered, when it is recent enough to say anything. */
    val meter: MoistureReading? = null,
    /** The reading at or below which the soil counts as dry: the plant's own watering level, or the usual 3. */
    val dryAt: Int = SymptomScoring.METER_DRY_TO,
    val wateredRecently: Boolean = false,
    /** Only once the app has learned the plant. */
    val longerThanUsual: Boolean = false,
    val fedLastMonth: Boolean = false,
    /** How many days it was fed on in the last 3 months. Null when this isn't known or was unticked. */
    val feedingsLast3Months: Int? = null,
    val notRepottedInTwoYears: Boolean = false,
    val openPestCase: Boolean = false,
    /** It is its rest time, or it is marked dormant. */
    val resting: Boolean = false,
    /** Semi-hydro, water or a self-watering pot. */
    val waterCulture: Boolean = false,
    val darkerHalf: Boolean = false,
    val heatingHalf: Boolean = false,
) {
    fun has(kind: SymptomFactKind): Boolean = when (kind) {
        SymptomFactKind.Arrived, SymptomFactKind.Repotted, SymptomFactKind.Moved -> changes.any { it.kind.fact == kind }
        SymptomFactKind.DarkerThanItLikes -> light == LightFit.Darker
        SymptomFactKind.BrighterThanItLikes -> light == LightFit.Brighter
        SymptomFactKind.LikesDryOut -> likesDryOut
        SymptomFactKind.LikesHumidity -> likesHighHumidity
        SymptomFactKind.MeterReading -> meter != null
        SymptomFactKind.WateredRecently -> wateredRecently
        SymptomFactKind.LongerThanUsual -> longerThanUsual
        SymptomFactKind.FedLastMonth -> fedLastMonth
        SymptomFactKind.FedOften -> feedingsLast3Months != null && feedingsLast3Months > SymptomScoring.FED_OFTEN_ABOVE
        SymptomFactKind.NotFed -> feedingsLast3Months == 0
        SymptomFactKind.NotRepotted -> notRepottedInTwoYears
        SymptomFactKind.PestCase -> openPestCase
        SymptomFactKind.Resting -> resting
        SymptomFactKind.WaterCulture -> waterCulture
        SymptomFactKind.DarkerHalf -> darkerHalf
        SymptomFactKind.HeatingHalf -> heatingHalf
    }

    /** The same facts with these taken out, for the ones the person unticked. */
    fun without(kinds: Iterable<SymptomFactKind>) = kinds.fold(this) { facts, kind -> facts.without(kind) }

    private fun without(kind: SymptomFactKind): SymptomFacts = if (!has(kind)) this else when (kind) {
        SymptomFactKind.Arrived, SymptomFactKind.Repotted, SymptomFactKind.Moved ->
            copy(changes = changes.filter { it.kind.fact != kind })
        SymptomFactKind.DarkerThanItLikes, SymptomFactKind.BrighterThanItLikes -> copy(light = null)
        SymptomFactKind.LikesDryOut -> copy(likesDryOut = false)
        SymptomFactKind.LikesHumidity -> copy(likesHighHumidity = false)
        SymptomFactKind.MeterReading -> copy(meter = null)
        SymptomFactKind.WateredRecently -> copy(wateredRecently = false)
        SymptomFactKind.LongerThanUsual -> copy(longerThanUsual = false)
        SymptomFactKind.FedLastMonth -> copy(fedLastMonth = false)
        SymptomFactKind.FedOften, SymptomFactKind.NotFed -> copy(feedingsLast3Months = null)
        SymptomFactKind.NotRepotted -> copy(notRepottedInTwoYears = false)
        SymptomFactKind.PestCase -> copy(openPestCase = false)
        SymptomFactKind.Resting -> copy(resting = false)
        SymptomFactKind.WaterCulture -> copy(waterCulture = false)
        SymptomFactKind.DarkerHalf -> copy(darkerHalf = false)
        SymptomFactKind.HeatingHalf -> copy(heatingHalf = false)
    }
}

/**
 * A fact as a line on the screen, like "Moved 5 days ago". [numbers] are the ones its words hold, in the order they are
 * read. [dormant] is a plant that is marked as dormant, which has other words than one in its rest time.
 */
data class SymptomFactLine(val kind: SymptomFactKind, val numbers: List<Int> = emptyList(), val dormant: Boolean = false)

/** [soilFromMeter] is the soil answer a reading from the last two days fills in, and [meterDay] the day of that reading. */
data class SymptomContext(
    val facts: SymptomFacts, val lines: List<SymptomFactLine>, val soilFromMeter: SoilNow?, val meterDay: LocalDate?,
)

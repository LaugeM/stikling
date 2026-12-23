package app.stikling.core.plantform

import app.stikling.core.model.GrowingMedium
import app.stikling.core.model.Plant
import app.stikling.core.model.PlantStatus
import app.stikling.core.model.RecordReader
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.hasValue
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.daysUntil
import kotlinx.datetime.plus
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** The three things to tick on the way to semi-hydro, under the names the rules know them by. */
enum class MoveStep(internal val field: String) {
    RootsWashed("rootsWashedOn"), FirstWaterRoot("firstWaterRootOn"), FirstNewLeaf("firstNewLeafOn")
}

/** A move to semi-hydro that is followed, or was. */
data class MoveOver(val since: LocalDate, val to: GrowingMedium?, val checkWeeks: Int?, val steps: Map<MoveStep, LocalDate>, val settledOn: LocalDate?) {
    /** `Plant.ShowsTransitionCard`: while it goes on, and for a week after it settled so a wrong tick can be undone. */
    fun showsCard(today: LocalDate) = settledOn == null || settledOn.plus(7, DateTimeUnit.DAY) >= today

    /** The first week is week 1. */
    fun week(today: LocalDate) = maxOf(0, since.daysUntil(today)) / 7 + 1
    val weeksToSettle get() = settledOn?.let { maxOf(1, since.daysUntil(it) / 7) }
}

/** Something the plant needs. [from] is the month or the day it was put off to. */
@Serializable
data class PlantFlag(val reason: String, val from: String? = null)

/** If it stays: [verdict] is Keep, Pass or Undecided. */
@Serializable
data class PlantVerdict(val verdict: String? = null, val reason: String? = null, val rating: Int? = null)

/** How a plant stands now, for the marks and the menu on its page. It is read from the record as it is stored. */
class PlantStanding private constructor(row: PlantRow, data: JsonObject, /** The other plants in its pot. */ val pottedHere: List<Plant>) {
    val status = row.status
    val inCollection = row.inCollection
    val livesElsewhere = row.flag("livesElsewhere")
    val pottedWith = row.id("pottedWithPlantId")
    val pottedSince = row.day("pottedWithSince")
    val favourite = row.flag("favourite")
    val hidden = row.flag("hiddenFromPublicPage")
    /** "CuttingsToSpare", "UpForSwap" or null. */
    val spare = row.text("spare")
    val count = row.howMany
    val tags = row.texts("tags")
    val hands = row.texts("needsAHand")
    val quarantinedSince = row.day("quarantinedSince")
    val quarantineDays = row.whole("quarantineDays")
    val dormantSince = row.day("dormantSince")
    val medium = row.medium
    val verdict = PlantVerdict(row.tolerant("verdict", VerdictName.entries)?.name, row.text("verdictReason"), row.whole("verdictRating"))

    /** `Plant.AsksVerdict`: whether it stays is asked about plants raised here from seed or cuttings, and ones that have an answer. */
    val asksVerdict = verdict.verdict != null || row.id("fromPropagationId") != null || when (row.text("origin")) {
        PlantOriginName.GrownFromSeed.name, PlantOriginName.Propagated.name -> true
        else -> row.tolerant("raisedAs", RaisedName.entries).let { it == RaisedName.Seed || it == RaisedName.Cutting }
    }

    val flag: PlantFlag?
    val flagSince: LocalDate?

    init {
        val stored = data["attention"] as? JsonObject
        val since = (stored?.get("since") as? JsonPrimitive)?.contentOrNull
        val later = data["attentionLater"] as? JsonObject
        flagSince = since?.let(::looseStart)
        flag = stored?.let {
            // A later only counts for the flag it was set for
            val from = (later?.get("from") as? JsonPrimitive)?.contentOrNull.takeIf { (later?.get("flagSince") as? JsonPrimitive)?.contentOrNull == since }
            PlantFlag((it["reason"] as? JsonPrimitive)?.contentOrNull.orEmpty(), from)
        }
    }

    /** The month or the day the flag waits for, or null when it counts already. */
    fun waitsFor(today: LocalDate): String? = flag?.from?.takeIf { from -> looseStart(from)?.let { it > today } == true }

    val move: MoveOver? = row.day("transitionSince")?.let { since ->
        val steps = MoveStep.entries.mapNotNull { step -> row.day(step.field)?.let { step to it } }.toMap()
        MoveOver(since, row.text("transitionTo")?.let { to -> GrowingMedium.entries.firstOrNull { it.name == to } }, row.whole("transitionCheckWeeks"), steps,
            if (row.transitionSettled) maxOf(steps.getValue(MoveStep.FirstWaterRoot), steps.getValue(MoveStep.FirstNewLeaf)) else null)
    }
    val isMoving get() = move != null && move.settledOn == null

    /** `Plant.DaysInQuarantine`: the first day is day 0. */
    fun quarantineDay(today: LocalDate) = quarantinedSince?.let { maxOf(0, it.daysUntil(today)) }

    val isGone get() = status != PlantStatus.Active

    companion object {
        /** Null when this version can't read the plant well enough to change it. */
        fun read(plant: RawRecord, others: List<RawRecord>, zone: TimeZone): PlantStanding? {
            if (plant.data.hasValue("deletedAt") || !PlantRecordRules.readable(plant.data)) return null
            val reader = RecordReader(zone)
            val inIt = others.filter { it.key != plant.key && !it.data.hasValue("deletedAt") && PlantRow(it.data).id("pottedWithPlantId") == plant.key.id }
            return PlantStanding(PlantRow(plant.data), plant.data, inIt.mapNotNull { other ->
                try { reader.decode<Plant>(other.data) } catch (_: IllegalArgumentException) { null }
            })
        }
    }
}

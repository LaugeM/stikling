package app.stikling.core.plants

import app.stikling.core.care.enumNumber
import app.stikling.core.care.tolerantValue
import app.stikling.core.measurements.bool
import app.stikling.core.measurements.idAt
import app.stikling.core.measurements.text
import app.stikling.core.model.*
import app.stikling.core.plantform.PlantFormChecks
import app.stikling.core.plantform.formText
import app.stikling.core.propagations.CuttingLetters
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.isDeletedByNameOnly
import app.stikling.core.storage.webField
import app.stikling.core.sync.timestamp
import app.stikling.core.today.displayName
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonNull

data class CollectionNumberLine(val key: RecordKey, val name: String, val code: String)
data class CollectionNumberPlan(val plants: List<CollectionNumberLine>, val cuttings: List<CollectionNumberLine>)

private data class Candidate(
    val key: RecordKey, val name: String, val code: String?, val eligible: Boolean,
    val day: LocalDate, val made: Instant, val parent: String?,
)

class NumberRangeFull : Exception()

/** The web's CollectionNumbers.Plan. An existing number, including that of a finished or gone subject, is never reassigned. */
fun collectionNumberPlan(
    space: RecordSpace, plants: List<RawRecord>, cuttings: List<RawRecord>, language: String, zone: TimeZone,
): CollectionNumberPlan {
    require(space.owner == RecordOwner.Collection)
    fun read(rows: List<RawRecord>, plant: Boolean): List<Candidate> {
        val ids = mutableSetOf<String>()
        return rows.mapNotNull { row ->
            val key = row.key
            val d = row.data
            require(key.space == space && key.kind == (if (plant) "plants" else "propagations") &&
                d.idAt("id") == key.id && ids.add(key.id))
            if (d.isDeleted()) {
                requireNotNull(timestamp(d.text("deletedAt"), zone))
                return@mapNotNull null
            }
            // A live edit must not silently restore a record the server considers deleted.
            require(!d.isDeletedByNameOnly())
            val code = PlantFormChecks.number(d.text("collectionNumber"))
            val eligible = if (plant) {
                val status = d.enumNumber("status", PlantStatus.entries, PlantStatus.Active.ordinal, false)
                require(d.webField("livesElsewhere") != JsonNull)
                status == PlantStatus.Active.ordinal && d.idAt("pottedWithPlantId") == null && d.bool("livesElsewhere") != true
            } else d.enumNumber("stage", PropagationStage.entries, PropagationStage.Started.ordinal, false) !in
                listOf(PropagationStage.Done.ordinal, PropagationStage.Failed.ordinal)
            val stamp = d.text("createdAt")
            val made = if (d.webField("createdAt") == null) MIN_INSTANT else requireNotNull(timestamp(stamp, zone))
            // DateTimeOffset.DateTime is the calendar day in the stamp's written offset, not UTC or the phone's zone.
            val day = if (plant) d.text("acquiredOn")?.let { LooseDate(it).start }
                ?: stamp?.let { LocalDate.parse(it.take(10)) } ?: MIN_DAY
            else if (d.webField("startedOn") == null) MIN_DAY else LocalDate.parse(requireNotNull(d.text("startedOn")))
            val qualifier = d.tolerantValue("nameQualifier", NameQualifier.entries)
            fun part(name: String) = formText(d.text(name))
            val subject: Subject = if (plant) Plant(key.id, part("nickname"), part("genus"), part("species"),
                part("cultivar"), qualifier, part("nameNote"))
            else Propagation(key.id, part("nickname"), part("genus"), part("species"),
                part("cultivar"), qualifier, part("nameNote"))
            Candidate(key, subject.displayName(language), code, eligible, day, made, if (plant) null else d.idAt("parentPlantId"))
        }
    }
    val parents = read(plants, true)
    val batches = read(cuttings, false)
    val codes = parents.mapNotNull { item -> item.code?.let { item.key.id to it } }.toMap().toMutableMap()
    val used = (codes.values + batches.mapNotNull { it.code }).toMutableSet()
    val byAge = compareBy<Candidate>({ it.day }, { it.made }, { it.key.id })
    var next = PlantFormChecks.nextAfter(parents.map { it.code })
    fun line(item: Candidate, code: String): CollectionNumberLine {
        // Do not hand out a number that the forms cannot subsequently save.
        if (PlantFormChecks.number(code) != code || !PlantFormChecks.numberFits(code)) throw NumberRangeFull()
        return CollectionNumberLine(item.key, item.name, code)
    }
    val numbered = parents.filter { it.eligible && it.code == null }.sortedWith(byAge).map { plant ->
        // A manually numbered batch can have a plain number too. Do not assign a second copy.
        while (!used.add(next.toString())) next++
        val code = (next++).toString()
        codes[plant.key.id] = code
        line(plant, code)
    }
    val letters = CuttingLetters(used)
    val lettered = batches.filter { it.eligible && it.code == null }.sortedWith(byAge).mapNotNull { batch ->
        codes[batch.parent]?.let { line(batch, letters.take(it)) }
    }
    return CollectionNumberPlan(numbered, lettered)
}

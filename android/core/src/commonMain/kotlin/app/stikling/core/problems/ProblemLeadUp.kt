package app.stikling.core.problems

import app.stikling.core.care.CareKind
import app.stikling.core.care.CareLog
import app.stikling.core.care.SubjectType
import app.stikling.core.care.TimelineEntry
import app.stikling.core.care.TimelineKind
import app.stikling.core.lights.RoomReadingValues
import app.stikling.core.lights.intValue
import app.stikling.core.model.Pest
import app.stikling.core.model.PestCase
import app.stikling.core.model.Plant
import app.stikling.core.model.Problem
import app.stikling.core.model.RecordReader
import app.stikling.core.model.TimelineEvent
import app.stikling.core.model.historyLines
import app.stikling.core.model.timelineFields
import app.stikling.core.stock.storedDecimal
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.webField
import app.stikling.core.sync.guid
import app.stikling.core.sync.timestamp
import app.stikling.core.today.PlantCareEntry
import app.stikling.core.today.TodayData
import app.stikling.core.today.careLine
import app.stikling.core.today.cleanCareText
import app.stikling.core.today.day
import kotlin.time.Instant
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.serialization.json.JsonObject

/** One thing that happened to a plant in the days before a problem started. */
sealed interface LeadUpItem {
    val day: LocalDate

    /** A line on the plant's history. [text] is what is saved, in English, and [lines] are its parts. */
    data class History(
        override val day: LocalDate, val id: String, val text: String?, val lines: List<JsonObject>,
        val kind: TimelineKind, val event: TimelineEvent?,
    ) : LeadUpItem

    /** A feeding from the care log, as the history line it would have been. */
    data class Fed(override val day: LocalDate, val id: String, val line: JsonObject) : LeadUpItem

    /** A pest case on [plant], the first other plant in the case that stands in the same room. */
    data class PestNearby(override val day: LocalDate, val caseId: String, val pest: Pest, val plant: Plant) : LeadUpItem

    /** A reading of the plant's place, or of the room its spot is in. */
    data class Reading(
        override val day: LocalDate, val id: String, val placeId: String, val placeName: String, val values: RoomReadingValues,
    ) : LeadUpItem
}

/**
 * What happened to a plant in the days before a problem started. `ProblemLeadUp` in the web app's Core. Nothing is
 * stored for it, and it states facts only, never what caused the problem. The plant's current place is used for nearby
 * plants and readings. A record this version can't read is left out, as it is on Today.
 */
internal class ProblemLeadUp(
    private val data: TodayData,
    timeline: List<RawRecord>,
    careLogs: List<RawRecord>,
    ownCareKinds: List<RawRecord>,
    placeReadings: List<RawRecord>,
    private val zone: TimeZone,
) {
    private val records = RecordReader(zone)
    private val timeline by lazy { timeline.groupBy { guid(it.data.string("subjectId")) } }
    private val careLogs by lazy { careLogs.groupBy { guid(it.data.string("plantId")) } }
    private val readings by lazy { placeReadings.mapNotNull { readable { reading(it) } } }

    // A kind that is removed still names what was logged with it
    private val ownNames by lazy {
        ownCareKinds.associate { it.key.id.lowercase() to cleanCareText(it.data.string("name")) }
    }

    /** Oldest first, up to and including the day [problem] started. */
    fun of(problem: Problem, plant: Plant): List<LeadUpItem> {
        val start = problem.startedOn
        val window = start.minus(DatePeriod(days = DAYS))..start
        val places = data.places

        val history = timeline[plant.id].orEmpty().mapNotNull { row ->
            readable {
                val entry = records.decode<TimelineEntry>(row.data) ?: return@readable null
                val day = entry.occurredAt.day(zone)
                // A pest treatment or check with photos is a Pest line too, but it isn't a change to the plant
                if (entry.subjectType != SubjectType.Plant || day !in window || !entry.counts ||
                    row.data.string("pestTreatmentId") != null) return@readable null
                val fields = timelineFields(row.data)
                Placed(LeadUpItem.History(day, row.key.id, entry.text, historyLines(fields), entry.kind, entry.event), 0, entry.occurredAt)
            }
        }
        // Repots, flushes and prunes wrote a line above already, so they are not counted twice
        val fed = careLogs[plant.id].orEmpty().mapNotNull { row ->
            readable {
                val log = records.decode<CareLog>(row.data) ?: return@readable null
                val feeds = log.kind == CareKind.Fertilised || log.kind == CareKind.ToppedUp && log.products.isNotEmpty()
                if (log.occurredOn !in window || !feeds) return@readable null
                val entry = PlantCareEntry.read(row.data)
                val ownName = entry.ownKindId?.let { ownNames[it] ?: cleanCareText(entry.ownKindName) }
                Placed(LeadUpItem.Fed(log.occurredOn, row.key.id, careLine(entry, ownName)), 1, log.createdAt)
            }
        }
        val pests = places.roomOf(plant.placeId)?.let { room ->
            data.pestCases.filter { case ->
                !case.isDeleted && case.startedOn <= start && case.resolvedOn.let { it == null || it >= window.start }
            }.mapNotNull { case ->
                // The day it really started, also when that was before the window
                nearby(case, plant, room.id)?.let { Placed(LeadUpItem.PestNearby(case.startedOn, case.id, case.pest, it), 2, case.createdAt) }
            }
        }.orEmpty()
        val measured = places.find(plant.placeId)?.let { place ->
            // A spot falls back to its room only when it has no readings of its own at all, as elsewhere
            readingsOf(place.id).ifEmpty { if (place.roomId == null) emptyList() else readingsOf(places.roomOf(place.id)?.id) }
        }.orEmpty().filter { it.item.day in window }

        return (history + fed + pests + measured)
            .sortedWith(compareBy<Placed> { it.item.day }.thenBy { it.kind }.thenBy { it.at }).map { it.item }
    }

    private class Placed(val item: LeadUpItem, val kind: Int, val at: Instant)

    /** What the plant started with, and the plain changes: moves, repots, a new medium or light, a new home, a pest found. */
    private val TimelineEntry.counts get() = kind == TimelineKind.Created ||
        kind == TimelineKind.Change && (event == null || event == TimelineEvent.MovedHouse || event == TimelineEvent.Pest)

    /** In the order the pest was found on the plants, and then the ones the case covers. */
    private fun nearby(case: PestCase, plant: Plant, roomId: String): Plant? =
        (case.foundOnPlantIds + case.plantIds).filter { it != plant.id }.firstNotNullOfOrNull { id ->
            data.plants.firstOrNull { it.id == id && !it.isDeleted && data.places.roomOf(it.placeId)?.id == roomId }
        }

    private fun readingsOf(placeId: String?) =
        readings.filter { (it.item as LeadUpItem.Reading).placeId == placeId }

    private fun reading(row: RawRecord): Placed? {
        val fields = row.data
        if (fields.string("deletedAt") != null) return null
        val place = data.places.find(guid(fields.string("placeId"))) ?: return null
        val values = RoomReadingValues(
            intValue(fields, "lux"), storedDecimal(fields.webField("temperatureC")), intValue(fields, "humidityPercent"),
        )
        val day = fields.day("day")
        val at = timestamp(fields.string("createdAt"), zone)
        if (day == null || !values.hasValue) return null
        val name = data.places.nameOf(place.id).orEmpty()
        return Placed(LeadUpItem.Reading(day, row.key.id, place.id, name, values), 3, at ?: Instant.DISTANT_PAST)
    }

    private inline fun <T> readable(read: () -> T): T? = try {
        read()
    } catch (_: IllegalArgumentException) {
        null
    }

    companion object {
        /** How far back the list goes. */
        const val DAYS = 30
    }
}

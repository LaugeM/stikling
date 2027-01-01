package app.stikling.core.today

import app.stikling.core.care.CareIntervalLogResult
import app.stikling.core.care.CareIntervalLogWrites
import app.stikling.core.care.SubjectType
import app.stikling.core.care.plusDays
import app.stikling.core.settings.DateStyle
import app.stikling.core.settings.SettingsReader
import app.stikling.core.sync.latestSettings
import app.stikling.core.storage.webField
import app.stikling.core.sellers.sellerPlantEnumView
import app.stikling.core.model.*
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.guid
import app.stikling.core.sync.string
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.descriptors.elementNames
import kotlinx.serialization.json.*
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

data class WeekPageData(val days: List<WeekDay>, val offersGoingAway: Boolean, val coverPhotoIds: Map<String, String>,
    val dateStyle: DateStyle = DateStyle.DayFirst) {
    /** The stacked week omits empty dates, not the quiet or away days that explain a gap. */
    val daysInList = days.filter { it.away || it.count > 0 }
}

class WeekPageLoader(private val store: RecordStore, private val person: RecordSpace) {
    suspend fun load(space: RecordSpace, role: CollectionRole, today: LocalDate, zone: TimeZone, language: String): WeekPageData {
        require(role != CollectionRole.Viewer)
        return store.withPullLock {
            // The same personal settings drive both scheduling and date labels; read them just
            // once under this lock. The week handles plants and cover photos separately.
            val settings = store.latestSettings(person, zone)
            val remaining = object : RecordStore by store {
                override suspend fun list(space: RecordSpace, kind: String): List<RawRecord> =
                    when {
                        space == person && kind == RecordKinds.settings.name -> listOfNotNull(settings)
                        kind == RecordKinds.plants.name || kind == RecordKinds.photos.name -> emptyList()
                        else -> store.list(space, kind)
                    }
            }
            val reader = RecordReader(zone)
            val read = ReadRecords().read(store, space, zone, RecordKinds.plants.name) { raw ->
                val row = raw.data
                reader.decode<Plant>(weekPlantFields(row))?.let { it to guid(row.webField("coverPhotoId").string) }
            }
            val data = TodayLoader(remaining, person).load(space, today, zone).copy(plants = read.values.map { it.first })
            val days = WeekPageRules.columns(WeekAhead.forDay(data, today, zone, language), today)
            val visible = buildSet {
                days.forEach { day ->
                    day.water.forEach { add(it.plant.id) }
                    day.care.forEach { group -> group.items.forEach { add(it.plant.id) } }
                }
            }
            val chosen = read.values.mapNotNull { (plant, id) ->
                id?.takeIf { plant.id in visible }?.let { plant.id to it }
            }.toMap()
            val hidden = if (chosen.isEmpty()) emptySet() else
                store.list(space, RecordKinds.photos.name).filter { weekCoverIsHidden(it.data) }.mapTo(mutableSetOf()) { it.key.id }
            WeekPageData(days, role == CollectionRole.Editor, chosen.filterValues { it !in hidden }, dateStyle(settings))
        }
    }

    companion object {
        fun dateStyle(settings: RawRecord?) =
            SettingsReader(settings?.data).choice("dates", DateStyle.entries) ?: DateStyle.DayFirst
    }
}

@OptIn(ExperimentalSerializationApi::class)
private val weekPlantNames = Plant.serializer().descriptor.elementNames.associateBy { it.lowercase() }

// Bind known properties in their stored order, like JsonSerializerOptions.Web. The raw record is never written.
private fun weekPlantFields(row: JsonObject): JsonObject = buildJsonObject {
    for ((field, value) in row) {
        val name = weekPlantNames[field.lowercase()] ?: continue
        put(name, if (name == "status") sellerPlantEnumView(name, value) else value)
    }
}

// CoverPhotos hides every tombstone, and references only for plants and propagations. An id whose
// photo is not on this device yet is still the chosen cover and can show a loading placeholder.
private fun weekCoverIsHidden(row: JsonObject): Boolean {
    if (row.webField("deletedAt")?.let { it != JsonNull } == true) return true
    if ((row.webField("isReference") as? JsonPrimitive)?.booleanOrNull != true) return false
    val token = row.webField("subjectType")
    val type = if (token == null) SubjectType.Plant else
        (token as? JsonPrimitive)?.let { DotNetEnum.parse(it.content, SubjectType.entries, ignoreCase = true) }
    return type == SubjectType.Plant || type == SubjectType.Propagation
}

/** A water tick belongs to a plant. A care tick also belongs to one particular interval. */
data class WeekTick(val plantId: String, val intervalId: String? = null)

object WeekPageRules {
    /** The service looks eight dates ahead but the page only shows seven. */
    fun columns(forecast: List<WeekDay>, today: LocalDate): List<WeekDay> {
        if (forecast.isEmpty()) return emptyList()
        val byDay = forecast.associateBy { it.day }
        return (0..6).map { offset ->
            val day = today.plusDays(offset)
            byDay[day] ?: WeekDay(day, emptyList(), emptyList(), false)
        }
    }

    fun folded(day: WeekDay, today: LocalDate) = day.day == today && !day.away && day.count > 6

    fun initialTicks(day: WeekDay, today: LocalDate): Set<WeekTick> = buildSet {
        if (day.away) return@buildSet
        if (day.day == today) day.water.forEach { add(WeekTick(it.plant.id)) }
        day.care.flatMap { it.items }.forEach { add(WeekTick(it.plant.id, it.interval.id)) }
    }

    /** Re-group just the selected care items as the service does. Water is always logged first. */
    fun steps(day: WeekDay, ticks: Set<WeekTick>, language: String): List<WeekMarkStep> = buildList {
        if (day.away) return@buildList
        day.water.filter { WeekTick(it.plant.id) in ticks }.forEach { add(WeekMarkStep.Water(it)) }
        val care = day.care.flatMap { it.items }.filter { WeekTick(it.plant.id, it.interval.id) in ticks }
        CareIntervals.group(care, language).forEach { add(WeekMarkStep.Care(it)) }
    }
}

/** Apply each step to fresh rows. Keep its receipt only after the writes have succeeded. */
sealed interface WeekMarkStep {
    data class Water(val due: WateringDue) : WeekMarkStep
    data class Care(val group: IntervalGroup) : WeekMarkStep

    fun writes(stored: List<RawRecord>, context: WriteContext, role: CollectionRole): CareIntervalLogResult =
        when (this) {
            is Water -> {
                val entry = PlantCareEntry(context.now.toLocalDateTime(context.zone).date, WateringForms.doneKind(due.guess.form))
                val writes = PlantCareWrites(context, role, stored).log(due.plant.id, entry)
                // A feed written alongside a watering is taken back by undoWatering, not counted as another tick.
                val id = writes.filterIsInstance<RecordWrite.New>().first { it.record.key.kind == RecordKinds.careLogs.name }.record.key.id
                CareIntervalLogResult(listOf(id), writes)
            }
            is Care -> CareIntervalLogWrites.log(group, group.items.map { it.plant.id }, stored, context, role)
        }
}

data class WeekLogReceipt(val waterings: List<String> = emptyList(), val care: List<String> = emptyList()) {
    val count get() = waterings.size + care.size
    fun after(step: WeekMarkStep, entryIds: List<String>) = when (step) {
        is WeekMarkStep.Water -> copy(waterings = waterings + entryIds)
        is WeekMarkStep.Care -> copy(care = care + entryIds)
    }

    fun undo(stored: List<RawRecord>, context: WriteContext, role: CollectionRole): List<RecordWrite> {
        val writer = PlantCareWrites(context, role, stored)
        return waterings.flatMap(writer::undoWatering) + CareIntervalLogWrites.undo(care, stored, context, role)
    }
}

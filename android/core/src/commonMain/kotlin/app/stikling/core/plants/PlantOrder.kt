package app.stikling.core.plants

import app.stikling.core.care.CareKind
import app.stikling.core.care.CareLog
import app.stikling.core.fields.FieldKind
import app.stikling.core.fields.FieldValues
import app.stikling.core.model.NameQualifier
import app.stikling.core.model.PlantStatus
import app.stikling.core.model.RecordReader
import app.stikling.core.names.PlantNames
import app.stikling.core.storage.webField
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.guid
import app.stikling.core.sync.timestamp
import app.stikling.core.today.displayName
import app.stikling.core.today.sortName
import kotlin.time.Instant
import kotlinx.datetime.*
import kotlinx.serialization.json.*

enum class PlantSort { Name, Newest, Room, Genus, LastActivity }
enum class PlantLayout { List, Grid, Table }

data class PlantActivity(
    val last: Instant?, val watered: LocalDate?, val fed: LocalDate?, val repotted: LocalDate?, val moisture: Int?,
    val measuredOn: LocalDate?,
)

/** Read the long logs only for a table or for ordering by activity. */
suspend fun PlantReader.activity(): Map<String, PlantActivity> {
    val reader = RecordReader(zone)
    val care = live(RecordKinds.careLogs) { _, row ->
        try { reader.decode<CareLog>(row) } catch (_: IllegalArgumentException) { null }
    }.groupBy { it.plantId }
    val latest = mutableMapOf<String, Instant>()
    live<Unit>(RecordKinds.timeline) { _, row ->
        val id = row.plantId() ?: return@live null
        val at = timestamp(row.text("occurredAt"), zone) ?: return@live null
        if (latest[id]?.let { it >= at } != true) latest[id] = at
        null
    }
    val order = compareBy<CareLog>({ it.occurredOn }, { it.createdAt })
    return (care.keys + latest.keys).associateWith { id ->
        val logs = care[id].orEmpty()
        fun last(vararg kinds: CareKind) = logs.filter { it.kind in kinds }.maxWithOrNull(order)
        val water = last(CareKind.Watered, CareKind.ToppedUp)
        val reading = logs.filter { it.kind == CareKind.MoistureReading && it.moisture != null }.maxWithOrNull(order)
        val day = logs.maxOfOrNull { it.occurredOn }?.atStartOfDayIn(TimeZone.UTC)
        PlantActivity(listOfNotNull(day, latest[id]).maxOrNull(), water?.occurredOn,
            last(CareKind.Fertilised)?.occurredOn, last(CareKind.Repotted)?.occurredOn,
            reading?.takeIf { water == null || order.compare(water, it) <= 0 }?.moisture, reading?.occurredOn)
    }
}

class PlantOrder(
    private val list: PlantList, private val language: String, private val zone: TimeZone,
    private val activity: Map<String, PlantActivity>,
    everyday: (String?, String?, String?) -> String?,
) {
    private val names = list.rows.associate { row ->
        val p = row.plant
        p.id to everyday(p.genus, PlantNames.speciesToLookUp(p.species, p.nameQualifier?.name), p.cultivar)
    }
    private val parents = list.parents
    fun measuredOn(row: PlantRow) = activity[row.plant.id]?.measuredOn
    private val fields = list.fields.associateBy { "field:" + it.id }
    fun everyday(row: PlantRow) = names[row.plant.id]
    private fun generation(row: PlantRow): Int? {
        val seen = mutableSetOf(row.plant.id)
        var parent = parents[row.plant.id]
        while (parent != null && parent in parents && seen.add(parent)) parent = parents[parent]
        return (seen.size - 1).takeIf { it > 0 }
    }

    private fun added(row: PlantRow) = timestamp(row.data.text("createdAt"), zone)
    fun sorted(rows: List<PlantRow>, sort: PlantSort, query: PlantQuery = PlantQuery()): List<PlantRow> {
        val byReason = query.status == PlantGroup.Gone && query.goneAs == PlantStatus.Died
        if (!byReason && sort == PlantSort.Name) return rows
        fun group(row: PlantRow) = if (sort == PlantSort.Room) row.room?.name else row.plant.genus
        val first = compareBy<PlantRow> {
            if (!byReason) 0 else when (it.data.text("leftBecause")) {
                "LostTrack" -> 1
                "Culled" -> 2
                "Pests" -> 3
                else -> 0
            }
        }
        val order = when (sort) {
            PlantSort.Room, PlantSort.Genus -> first.thenBy { group(it) == null }
                .thenBy { group(it)?.sortName(language) }.thenBy { !it.favourite }
                .thenBy { if (sort == PlantSort.Room) it.location?.sortName(language) else null }
            PlantSort.Name -> first
            else -> first.thenBy { !byReason && !it.favourite }.thenByDescending {
                if (sort == PlantSort.Newest) added(it)
                else listOfNotNull(added(it), activity[it.plant.id]?.last).maxOrNull()
            }
        }
        // The input is already favourites first, so restore name order for ties within a reason.
        return rows.sortedWith(if (byReason) order.thenBy { it.plant.sortName(language) } else order)
    }

    /** Raw values stay independent of the phone's language and date and decimal settings. */
    fun value(row: PlantRow, column: String, cultivar: Boolean): String? {
        val p = row.plant
        val care = activity[p.id]
        return when (column) {
            "Name" -> if (cultivar && p.nickname == null && (p.genus != null || p.species != null || p.nameNote != null))
                p.copy(cultivar = null).displayName(language) else p.displayName(language)
            "Cultivar" -> p.cultivar?.trim('\'', '"')
            "Watered" -> care?.watered?.toString()
            "Fed" -> care?.fed?.toString()
            "Repotted" -> care?.repotted?.toString()
            "Moisture" -> care?.moisture?.toString()
            "Genus" -> p.genus
            "Species" -> p.species?.takeUnless { p.nameQualifier == NameQualifier.Sp || p.nameQualifier == NameQualifier.Unknown }
            "EverydayName" -> everyday(row)
            "Room" -> row.location
            "Got" -> row.acquired
            "Origin" -> row.origin
            "Raised" -> row.raised
            "Source" -> row.source
            "Price" -> (row.data.webField("pricePaid") as? JsonPrimitive)?.contentOrNull
            "Medium" -> row.medium?.name
            "LikesLight" -> p.likesLight?.name
            "LikesWater" -> row.water
            "LikesHumidity" -> row.humidity
            "Season" -> row.season
            "Status" -> row.status?.name
            "Tags" -> p.tags.joinToString(", ").ifEmpty { null }
            "Added" -> added(row)?.toLocalDateTime(zone)?.date?.toString()
            "Number" -> row.number
            "Generation" -> generation(row)?.toString()
            else -> fields[column]?.let { row.fields[it.id] }
        }
    }

    fun table(rows: List<PlantRow>, settings: TableSettings, label: (PlantRow, String) -> String): List<PlantRow> {
        val column = settings.sort.substringBefore(' ')
        val field = fields[column]
        val direction = if (settings.sort.endsWith(" desc")) -1 else 1
        val ranks = when (column) {
            "LikesLight" -> listOf("Low", "Medium", "BrightIndirect", "DirectSun")
            "LikesWater" -> listOf("DryOut", "DryPartly", "EvenlyMoist")
            "LikesHumidity" -> listOf("Low", "Medium", "High")
            "Season" -> listOf("Summer", "Winter", "NoRest")
            else -> emptyList()
        }
        fun key(row: PlantRow): Pair<Double, String>? {
            val raw = value(row, column, "Cultivar" in settings.columns) ?: return null
            return when {
                field?.kind == FieldKind.Number || column in setOf("Moisture", "Price", "Generation") ->
                    raw.replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() }?.let { it to "" }
                field?.kind == FieldKind.Date -> try { 0.0 to LocalDate.parse(raw).toString() } catch (_: IllegalArgumentException) { null }
                field?.kind == FieldKind.Choice -> {
                    val picks = FieldValues.picks(raw)
                    field.choices.indexOfFirst { choice -> picks.any { it.sameValue(choice) } }
                        .takeIf { it >= 0 }?.toDouble().let { (it ?: Double.MAX_VALUE) to raw }
                }
                column in setOf("Origin", "Status", "Medium", "Raised") -> 0.0 to label(row, column)
                column == "Number" -> 0.0 to Regex("[0-9]+").replace(raw.removePrefix("#")) { it.value.padStart(24, '0') }
                column == "Added" -> added(row)?.let { it.toEpochMilliseconds().toDouble() to "" }
                ranks.isNotEmpty() -> ranks.indexOf(raw).toDouble() to ""
                else -> 0.0 to raw
            }
        }
        val keys = rows.associateWith(::key)
        return rows.sortedWith { a, b ->
            val x = keys[a]
            val y = keys[b]
            val order = when {
                x == null || y == null -> (x == null).compareTo(y == null)
                else -> direction * compareValuesBy(x, y, { it.first }, { it.second.sortName(language) })
            }
            if (order != 0) order else a.plant.sortName(language).compareTo(b.plant.sortName(language))
        }
    }
}

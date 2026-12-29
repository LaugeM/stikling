package app.stikling.core.today

import app.stikling.core.storage.webField
import app.stikling.core.sellers.sellerPlantEnumView
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonObject
import app.stikling.core.model.DotNetText
import app.stikling.core.model.displayNameOrder
import app.stikling.core.model.FloweringMark
import app.stikling.core.model.FloweringStage
import app.stikling.core.model.LooseDate
import app.stikling.core.model.Plant
import app.stikling.core.model.RecordReader
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.RecordKinds
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone

data class FloweringCurrentRow(val plant: Plant, val since: LooseDate)
data class FloweringMonthRow(val plant: Plant, val years: List<Int>)
data class FloweringMonthRows(val month: Int, val plants: List<FloweringMonthRow>)

data class FloweringCalendarRows(
    val inFlower: List<FloweringCurrentRow>,
    val buds: List<FloweringCurrentRow>,
    val nextMonth: Int,
    val usually: List<FloweringMonthRow>,
    val months: List<FloweringMonthRows>,
) {
    val showsYear get() = months.any { it.plants.isNotEmpty() }
    val showsCurrent get() = inFlower.isNotEmpty() || buds.isNotEmpty()
    val showsEmpty get() = !showsYear && !showsCurrent
}

/** Reads the two flowering stores independently of whether Today has pollen to show. */
class FloweringCalendarLoader(private val store: RecordStore, private val zone: TimeZone) {
    // These pages need only names, collection membership and the dates of marks. Resolve duplicate
    // case variants as the web does, without touching or normalising the stored JSON.
    private val plantFields = listOf("id", "nickname", "genus", "species", "cultivar", "nameQualifier",
        "nameNote", "status", "pottedWithPlantId", "livesElsewhere", "deletedAt")
    private val markFields = listOf("id", "plantId", "stage", "on", "createdAt", "deletedAt")
    private fun calendarFields(data: JsonObject, names: List<String>, plant: Boolean): JsonObject =
        JsonObject(buildMap {
            for (name in names) data.webField(name)?.let { value ->
                put(name, when {
                    plant -> sellerPlantEnumView(name, value)
                    // LooseDate.TryParse trims .NET whitespace, including U+0085, on import.
                    name == "on" && value is JsonPrimitive && value.isString -> JsonPrimitive(DotNetText.trim(value.content))
                    else -> value
                })
            }
        })

    suspend fun load(space: RecordSpace, today: LocalDate, language: String): FloweringCalendarRows {
        require(space.owner == RecordOwner.Collection)
        val reader = RecordReader(zone)
        return store.withPullLock {
            val plants = store.list(space, RecordKinds.plants.name).mapNotNull { reader.decode<Plant>(calendarFields(it.data, plantFields, plant = true)) }
            val marks = store.list(space, RecordKinds.floweringMarks.name).mapNotNull { reader.decode<FloweringMark>(calendarFields(it.data, markFields, plant = false)) }
            FloweringCalendarRules.build(plants, marks, today, language)
        }
    }
}

object FloweringCalendarRules {
    fun build(plants: List<Plant>, marks: List<FloweringMark>, today: LocalDate, language: String): FloweringCalendarRows {
        val inFlower = mutableListOf<FloweringCurrentRow>()
        val buds = mutableListOf<FloweringCurrentRow>()
        val usually = mutableListOf<FloweringMonthRow>()
        val months = (1..12).associateWith { mutableListOf<FloweringMonthRow>() }
        val nextMonth = (today.month.ordinal + 1) % 12 + 1
        val nextYear = today.year + if (nextMonth == 1) 1 else 0
        val byPlant = marks.filterNot { it.isDeleted }.groupBy { it.plantId }
        val order = displayNameOrder(language.substringBefore('-').equals("da", ignoreCase = true))
        val active = plants.filter { !it.isDeleted && it.inCollection }
            .sortedWith(compareBy(order) { it.displayName(language) })
        for (plant in active) {
            val periods = Flowerings.of(byPlant[plant.id].orEmpty(), plant.id, today)
            val showing = FloweringNow.of(periods, today)?.takeUnless { it.stale }
            if (showing != null) {
                if (showing.stage == FloweringStage.InFlower) {
                    inFlower.add(FloweringCurrentRow(plant, requireNotNull(showing.period.inFlower)))
                } else {
                    buds.add(FloweringCurrentRow(plant, requireNotNull(showing.period.buds)))
                }
            }

            val yearsByMonth = mutableMapOf<Int, MutableSet<Int>>()
            for (period in periods) {
                val start = listOfNotNull(period.inFlower, period.buds).firstOrNull { it.text.trim().length > 4 }?.start ?: continue
                val end = when {
                    period.done != null -> if (period.done.text.trim().length == 4) start else period.done.start
                    period.endUnknown || FloweringNow.of(listOf(period), today)?.stale == true -> period.lastMarked
                    else -> maxOf(period.lastMarked, today)
                }
                val last = maxOf(start, end)
                for (n in monthIndex(start)..monthIndex(last)) {
                    yearsByMonth.getOrPut(n % 12 + 1) { mutableSetOf() }.add(n / 12)
                }
            }
            for ((month, years) in yearsByMonth) {
                val sorted = years.sorted()
                months.getValue(month).add(FloweringMonthRow(plant, sorted))
                if (month == nextMonth && showing == null) {
                    val previous = sorted.filter { it < nextYear }
                    if (previous.isNotEmpty()) usually.add(FloweringMonthRow(plant, previous))
                }
            }
        }
        return FloweringCalendarRows(inFlower, buds, nextMonth, usually, months.map { FloweringMonthRows(it.key, it.value) })
    }

    private fun monthIndex(date: LocalDate) = date.year * 12 + date.month.ordinal
}

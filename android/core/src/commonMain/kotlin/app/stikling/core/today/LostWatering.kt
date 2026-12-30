package app.stikling.core.today

import app.stikling.core.care.WateringGuess
import app.stikling.core.edits.EditShape
import app.stikling.core.model.Plant
import app.stikling.core.model.RecordReader
import app.stikling.core.model.storedWateringGaps
import app.stikling.core.plantform.formStamp
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.setEdits
import app.stikling.core.storage.webField
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.nextUpdatedPast
import kotlinx.datetime.LocalDate
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

enum class LostMode { SinceLastWatering, FromDay, StartOver }

@Serializable
data class WateringBase(val id: String, val since: LocalDate?, val last: LocalDate?)

/** The welcome-back choice, including the plants in a room's spots. No history is deleted or invented. */
object LostWatering {
    fun selection(data: TodayData, place: String?): List<WateringBase> =
        data.activePlants.filter { place == null || data.places.isIn(it.placeId, place) }.map { plant ->
            WateringBase(plant.id, plant.wateringSince,
                WateringGuess.waterings(plant.care(), data.index.careLogsByPlant[plant.id].orEmpty()).lastOrNull())
        }.sortedBy { it.id }

    /** PlantService.LostTrackAsync / NotLoggedAsync, applied to each still-current raw record in one transaction. */
    fun plan(opened: WateringBase, current: WateringBase, row: RawRecord, mode: LostMode, from: LocalDate?,
             context: WriteContext): RecordWrite.Edit? {
        require(row.key.space == context.space && row.key.kind == RecordKinds.plants.name && row.key.id == opened.id && opened.id == current.id)
        val plant = requireNotNull(RecordReader(context.zone).decode<Plant>(row.data))
        require(plant.inCollection && !plant.isDeleted && plant.wateringSince == current.since)
        val today = context.now.toLocalDateTime(context.zone).date
        val field: String
        val value: JsonElement
        if (mode == LostMode.StartOver) {
            if (current.since == today) return null
            field = "wateringSince"
            fun date(d: LocalDate?) = buildJsonObject { put(field, JsonPrimitive(d?.toString())) }
            value = EditShape().merge(date(opened.since), date(today), date(current.since)).getValue(field)
        } else {
            // A new watering while the sheet was open changes what "since last watering" would mean.
            val start = if (mode == LostMode.FromDay) requireNotNull(from).also { require(it < today) }
                else current.last.also { check(it == opened.last) } ?: return null
            if (start >= today || plant.notLogged.any { it.from == start && it.to == today }) return null
            field = "notLogged"
            // Keep the original objects, including future nested fields and their timestamp-independent order.
            val existing = storedWateringGaps(row.data.webField(field))
            fun JsonElement.day(name: String) = jsonObject.webField(name)?.jsonPrimitive?.content.orEmpty()
            val add = buildJsonObject { put("from", start.toString()); put("to", today.toString()) }
            value = JsonArray((existing + add).sortedWith(compareBy({ it.day("from") }, { it.day("to") })))
        }
        val stamp = formStamp(nextUpdatedPast(row.data, context.now, context.zone))
        return RecordWrite.Edit(row.key, row.data.setEdits(field, value) + row.data.setEdits("updatedAt", JsonPrimitive(stamp)))
    }
}

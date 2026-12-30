package app.stikling.core.catalogueprint

import app.stikling.core.model.placeForList
import app.stikling.core.model.Plant
import app.stikling.core.model.RecordReader
import app.stikling.core.model.plantForList
import app.stikling.core.stock.storedDecimal
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.webField
import app.stikling.core.sync.guid
import app.stikling.core.today.Places
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** The room scope used by both the preview and the final check before printing. */
fun cataloguePlaces(records: List<RawRecord>, reader: RecordReader): Places = Places(records.mapNotNull { record ->
    reader.placeForList(record.data)
})

private fun JsonObject.textOrNull(name: String): String? =
    (webField(name) as? JsonPrimitive)?.contentOrNull?.trim()?.ifEmpty { null }

fun cataloguePlants(records: List<RawRecord>, reader: RecordReader): List<CataloguePlant> = records.mapNotNull { record ->
    reader.plantForList(record.data)?.let { readPlant(it, record.data) }
}

private fun readPlant(plant: Plant, data: JsonObject): CataloguePlant {
    return CataloguePlant(
        id = plant.id,
        nickname = plant.nickname,
        genus = plant.genus,
        species = plant.species,
        cultivar = plant.cultivar,
        nameQualifier = plant.nameQualifier,
        nameNote = plant.nameNote,
        placeId = plant.placeId,
        status = plant.status,
        statusSince = data.textOrNull("statusSince")?.let {
            try { LocalDate.parse(it) } catch (_: IllegalArgumentException) { null }
        },
        pottedWithPlantId = plant.pottedWithPlantId,
        livesElsewhere = plant.livesElsewhere,
        collectionNumber = data.textOrNull("collectionNumber"),
        acquiredOn = plant.acquiredOn?.text,
        pricePaid = storedDecimal(data.webField("pricePaid"))?.takeUnless { it.startsWith('-') },
        coverPhotoId = guid(data.textOrNull("coverPhotoId")),
        isDeleted = plant.isDeleted,
    )
}

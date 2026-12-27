package app.stikling.core.propagations

import app.stikling.core.model.*
import app.stikling.core.plantform.formText
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.webField
import app.stikling.core.sync.string
import app.stikling.core.sync.timestamp
import app.stikling.core.today.Places
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

/** What the Pot up sheet holds when it opens, as `PotUpForm` fills it in. */
data class PotUpStart(
    val nickname: String?,
    val medium: GrowingMedium,
    val soilMixId: String?,
    val soilBatchId: String?,
    /** The room and spot as typed or picked, "Kitchen / Window". */
    val place: String?,
    /** A batch already in a plant medium stays there whatever pot is picked. */
    val mediumChosen: Boolean,
)

/** A batch of soil the sheet can offer, with the litres in it. */
data class SoilBatchChoice(val id: String, val mixedOn: LocalDate?, val litres: Double, val usedUp: Boolean)

object PotUpSheetRules {
    /** Propagations already in soil, bark, LECA or PON are plants in all but name. */
    fun inPlantMedium(medium: GrowingMedium) =
        medium == GrowingMedium.Soil || medium == GrowingMedium.OrchidBark ||
            medium == GrowingMedium.Leca || medium == GrowingMedium.Pon

    fun start(batch: Propagation, fields: JsonObject, places: Places): PotUpStart {
        val inMedium = inPlantMedium(batch.medium)
        val soil = batch.medium == GrowingMedium.Soil
        return PotUpStart(
            // A propagation named only by nickname passes it on, since a plant needs a name
            nickname = batch.nickname.takeIf { formText(batch.genus) == null },
            // Soil is the usual place for a potted up plant. Only a default, it's a select.
            medium = if (inMedium) batch.medium else GrowingMedium.Soil,
            soilMixId = if (soil) fields.webField("soilMixId").string else null,
            soilBatchId = if (soil) fields.webField("soilBatchId").string else null,
            place = places.nameOf(batch.placeId),
            mediumChosen = inMedium,
        )
    }

    /** A self-watering pot suggests LECA, until the person has picked a medium in this sheet. */
    fun mediumAfterPicking(selfWatering: Boolean, current: GrowingMedium, chosen: Boolean): GrowingMedium =
        if (chosen || !selfWatering) current else GrowingMedium.Leca

    /** The batches open to pick for a mix, newest first: not used up, plus the one already picked. */
    fun soilBatches(
        mixId: String, current: String?, batches: List<RawRecord>, mixings: List<RawRecord>, zone: TimeZone,
    ): List<SoilBatchChoice> = ofMix(mixId, batches, mixings, zone).filter { !it.usedUp || it.id == current }

    /** The batch to fill in when a mix is picked: the newest one of that mix that isn't used up. */
    fun newestBatch(mixId: String, batches: List<RawRecord>, mixings: List<RawRecord>, zone: TimeZone): String? =
        ofMix(mixId, batches, mixings, zone).firstOrNull { !it.usedUp }?.id

    private fun ofMix(
        mixId: String, batches: List<RawRecord>, mixings: List<RawRecord>, zone: TimeZone,
    ): List<SoilBatchChoice> {
        val litres = mixings.map { it.data }.filterNot { it.batchPresent("deletedAt") }
            .groupBy { it.id("batchId") }
            .mapValues { (_, rows) -> rows.sumOf { (it.webField("litres") as? JsonPrimitive)?.doubleOrNull ?: 0.0 } }
        return batches.filter { !it.data.batchPresent("deletedAt") && it.data.id("soilMixId") == mixId }
            .sortedWith(
                compareByDescending<RawRecord> { it.data.day("mixedOn") ?: MIN_DAY }
                    .thenByDescending { timestamp(it.data.webField("createdAt").string, zone) }
                    .thenBy { it.key.id },
            )
            .map {
                SoilBatchChoice(it.key.id, it.data.day("mixedOn"), litres[it.key.id] ?: 0.0, it.data.batchPresent("usedUpOn"))
            }
    }
}
